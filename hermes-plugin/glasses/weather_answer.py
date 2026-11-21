# SPDX-License-Identifier: Apache-2.0
"""``weather.request`` -> ``weather.current`` / ``weather.unavailable`` (protocol/README.md "Weather").

No I/O of its own: the HTTP fetch, the live send, the frame stamp, the clocks and the sleep are injected
(``WeatherPorts``); ``glasses.adapter_router`` wires them (``glasses.weather_fetch`` does the HTTP). Per request of an
authenticated device, in this order: ``weather.enabled`` (else ``disabled``), the device's rate limit
(``weather.per_minute`` / ``per_hour``, else ``rate``), the coordinates (``glasses.weather.cell``, else ``invalid``),
the cache of the rounded cell, then one fetch shared by every request of that cell in flight: a timeout, a network
error or a 5xx is retried once after ``RETRY_BACKOFF_S``; any failure or an unusable body is ``upstream``. Exactly one
answer frame per request, ``corr`` = the request's id, on the device's live connection only (no ``seq``).

Logs carry the device id, the outcome and ``cell_hash`` (a keyed 8-hex hash, ``glasses.weather.cell_hash``), never a
coordinate, the URL or an exception text: ``weather: fetch ok cell_hash=<8 hex> ms=N``, ``weather: upstream err
code=N kind=<kind> cell_hash=<8 hex>``.
"""

from __future__ import annotations

import asyncio
import logging
from collections import OrderedDict
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Final, Literal

from .config_core import WeatherConfig
from .generated.protocol_types import (
    WeatherCurrentBody,
    WeatherCurrentFrame,
    WeatherRequestFrame,
    WeatherUnavailableFrame,
)
from .stt.mint_limiter import MintLimiter
from .weather import DEFAULT_BASE_URL, Cell, WeatherCache, cell, cell_hash, forecast_url, parse
from .weather_fetch import Fetch, UpstreamError

logger = logging.getLogger(__name__)

RETRY_BACKOFF_S: Final = 0.5
MAX_LIMITED_DEVICES: Final = 1024  # rate-limit windows kept; the least recently seen device's window goes first

WeatherAnswer = WeatherCurrentFrame | WeatherUnavailableFrame
Reason = Literal["upstream", "invalid", "disabled", "rate"]  # = the schema's weather.unavailable.reason


@dataclass(frozen=True)
class WeatherPorts:
    """``fetch(url)`` returns parsed JSON or raises ``UpstreamError``; ``send(device_id, frame)`` encodes and queues on
    the live connection (False: none); ``stamp()`` gives a new frame id and the UTC time; ``monotonic()`` and
    ``sleep(s)`` are the event loop's."""

    fetch: Fetch
    send: Callable[[str, WeatherAnswer], bool]
    stamp: Callable[[], tuple[str, str]]
    monotonic: Callable[[], float]
    sleep: Callable[[float], Awaitable[None]]


class WeatherAnswers:
    def __init__(self, cfg: WeatherConfig, ports: WeatherPorts, log_key: bytes) -> None:
        self._cfg, self._ports, self._key = cfg, ports, log_key
        self._cache = WeatherCache(cfg.cache_minutes * 60.0)
        self._limits: OrderedDict[str, MintLimiter] = OrderedDict()
        self._inflight: dict[Cell, asyncio.Task[WeatherCurrentBody | None]] = {}

    async def request(self, device_id: str, frame: WeatherRequestFrame) -> str:
        """Answer one ``weather.request``; the outcome (``current``, ``disabled``, ``rate``, ``invalid``, ``upstream``,
        with `` not sent`` when the device has no live connection)."""
        if not self._cfg.enabled:
            return self._send(device_id, frame, "disabled")
        if not self._limiter(device_id).try_acquire():
            return self._send(device_id, frame, "rate")
        where = cell(frame["body"].get("lat"), frame["body"].get("lon"))
        if where is None:
            return self._send(device_id, frame, "invalid")
        body = await self._current(where)
        return self._send(device_id, frame, "upstream" if body is None else body)

    def _limiter(self, device_id: str) -> MintLimiter:
        limiter = self._limits.pop(device_id, None) or MintLimiter(
            self._ports.monotonic, self._cfg.per_minute, self._cfg.per_hour
        )
        self._limits[device_id] = limiter
        while len(self._limits) > MAX_LIMITED_DEVICES:
            self._limits.popitem(last=False)
        return limiter

    async def _current(self, where: Cell) -> WeatherCurrentBody | None:
        cached = self._cache.get(where, self._ports.monotonic())
        if cached is not None:
            logger.debug("weather: cache hit cell_hash=%s", cell_hash(self._key, where))
            return cached
        task = self._inflight.get(where)
        if task is None:
            task = asyncio.get_running_loop().create_task(self._fetch(where), name="glasses-weather-fetch")
            self._inflight[where] = task
            task.add_done_callback(lambda _done: self._inflight.pop(where, None))
        return await asyncio.shield(task)

    async def _fetch(self, where: Cell) -> WeatherCurrentBody | None:
        tag, started = cell_hash(self._key, where), self._ports.monotonic()
        try:
            payload = await self._fetch_with_retry(forecast_url(self._cfg.base_url or DEFAULT_BASE_URL, where))
        except UpstreamError as exc:
            logger.warning("weather: upstream err code=%d kind=%s cell_hash=%s", exc.code, exc.kind, tag)
            return None
        except Exception as exc:  # noqa: BLE001 - a broken port never answers; the type only, never its text
            logger.warning("weather: upstream err code=0 kind=%s cell_hash=%s", type(exc).__name__, tag)
            return None
        body = parse(payload, self._ports.stamp()[1])
        if body is None:
            logger.warning("weather: upstream err code=200 kind=shape cell_hash=%s", tag)
            return None
        self._cache.put(where, body, self._ports.monotonic())
        ms = int((self._ports.monotonic() - started) * 1000)
        logger.info("weather: fetch ok cell_hash=%s ms=%d", tag, ms)
        return body

    async def _fetch_with_retry(self, url: str) -> object:
        try:
            return await self._ports.fetch(url)
        except UpstreamError as exc:
            if exc.code != 0 and exc.code < 500:
                raise
            logger.info("weather: upstream retry code=%d kind=%s", exc.code, exc.kind)
        await self._ports.sleep(RETRY_BACKOFF_S)
        return await self._ports.fetch(url)

    def _send(self, device_id: str, request: WeatherRequestFrame, answer: WeatherCurrentBody | Reason) -> str:
        frame = _answer_frame(*self._ports.stamp(), answer)
        frame["corr"] = request["id"]
        outcome = answer if isinstance(answer, str) else "current"
        sent = self._ports.send(device_id, frame)
        logger.info("weather: answer deviceId=%s outcome=%s%s", device_id, outcome, "" if sent else " not sent")
        return outcome if sent else f"{outcome} not sent"


def _answer_frame(frame_id: str, ts: str, answer: WeatherCurrentBody | Reason) -> WeatherAnswer:
    if isinstance(answer, str):
        unavailable: WeatherUnavailableFrame = {
            "v": 1, "id": frame_id, "type": "weather.unavailable", "ts": ts, "body": {"reason": answer}
        }  # fmt: skip
        return unavailable
    current: WeatherCurrentFrame = {"v": 1, "id": frame_id, "type": "weather.current", "ts": ts, "body": answer}
    return current
