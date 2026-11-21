# SPDX-License-Identifier: Apache-2.0
"""HTTP GET of one weather forecast URL (adapter): stdlib ``urllib``, the plugin's HTTP client (as the mint worker).

``get_json(url, timeout_s)`` blocks; ``fetcher(timeout_s)`` wraps it for the event loop (a worker thread, bounded by
``timeout_s`` plus one second of slack). It follows no redirect (a 3xx is an error: the host allowlist of
``glasses.weather`` holds for the request actually sent), reads at most ``MAX_RESPONSE_BYTES``, and parses strictly
(``NaN``/``Infinity`` refused). Every failure is ``UpstreamError(code, kind)``: ``code`` = the HTTP status, 0 when
there was none; ``kind`` one of ``status``, ``timeout``, ``network``, ``size``, ``body``. Its text holds only those
two values: never the URL (it carries the coordinates) and never a library message.
"""

from __future__ import annotations

import asyncio
import json
import urllib.error
import urllib.request
from collections.abc import Awaitable, Callable
from typing import Any

MAX_RESPONSE_BYTES = 65_536  # an Open-Meteo answer for one day is about 1 KB
USER_AGENT = "wayfinch-glasses-plugin"
THREAD_SLACK_S = 1.0

Opener = Callable[..., Any]
Fetch = Callable[[str], Awaitable[object]]  # parsed JSON of one GET, or UpstreamError


class UpstreamError(Exception):
    """The provider gave no usable answer; ``code`` (HTTP status or 0) and ``kind`` are safe to log."""

    def __init__(self, code: int, kind: str) -> None:
        super().__init__(f"weather upstream {kind} code={code}")
        self.code, self.kind = code, kind


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args: object, **kwargs: object) -> None:  # urllib calls it with its own arguments
        return None  # urllib then raises HTTPError with the 3xx status


_OPENER: Opener = urllib.request.build_opener(_NoRedirect()).open


def _reject_constant(name: str) -> object:
    raise ValueError("NaN and Infinity are not JSON")


def _read(url: str, timeout_s: float, opener: Opener) -> tuple[int, bytes]:
    headers = {"Accept": "application/json", "User-Agent": USER_AGENT}
    request = urllib.request.Request(url, headers=headers)  # noqa: S310 - https only, checked by weather.forecast_url
    try:
        with opener(request, timeout=timeout_s) as response:
            return int(response.status), response.read(MAX_RESPONSE_BYTES + 1)
    except urllib.error.HTTPError as exc:
        exc.close()
        raise UpstreamError(exc.code, "status") from None
    except urllib.error.URLError as exc:
        kind = "timeout" if isinstance(exc.reason, TimeoutError) else "network"
        raise UpstreamError(0, kind) from None
    except TimeoutError:
        raise UpstreamError(0, "timeout") from None
    except OSError:
        raise UpstreamError(0, "network") from None


def get_json(url: str, timeout_s: float, opener: Opener = _OPENER) -> object:
    """The parsed JSON body of a 200 answer to ``GET url``; raises ``UpstreamError`` for anything else."""
    status, raw = _read(url, timeout_s, opener)
    if status != 200:
        raise UpstreamError(status, "status")
    if len(raw) > MAX_RESPONSE_BYTES:
        raise UpstreamError(status, "size")
    try:
        return json.loads(raw, parse_constant=_reject_constant)
    except (ValueError, RecursionError):
        raise UpstreamError(status, "body") from None


def fetcher(timeout_s: float, opener: Opener = _OPENER) -> Fetch:
    """``get_json`` for the event loop: run in a worker thread, given up after ``timeout_s`` + 1 s."""

    async def fetch(url: str) -> object:
        try:
            return await asyncio.wait_for(
                asyncio.to_thread(get_json, url, timeout_s, opener), timeout_s + THREAD_SLACK_S
            )
        except TimeoutError:
            raise UpstreamError(0, "timeout") from None

    return fetch
