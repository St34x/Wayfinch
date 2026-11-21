# SPDX-License-Identifier: Apache-2.0
"""``glasses.weather_answer``: one answer per ``weather.request`` (current, disabled, rate, invalid, upstream), the
cache on a fake clock, one retry on a timeout / 5xx, one shared fetch per cell, and no coordinate in any log line."""

from __future__ import annotations

import asyncio
import copy
import json
import logging
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator
from weather_helpers import COORD_TEXTS, PARIS, FakeClock, FakeFetch, Sent, normal, without_daily

from glasses.config_core import WeatherConfig
from glasses.envelope_encode import encode
from glasses.weather_answer import RETRY_BACKOFF_S, WeatherAnswers, WeatherPorts
from glasses.weather_fetch import UpstreamError

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
VALIDATOR = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text("utf-8")))
REQUEST = json.loads((PROTOCOL / "fixtures" / "valid" / "weather.request.json").read_text("utf-8"))
DEV = "0123456789abcdef"
NOW = "2026-11-16T18:00:00Z"


class Rig:
    def __init__(self, fetch: FakeFetch, cfg: WeatherConfig | None = None, live: bool = True) -> None:
        self.clock, self.sent, self.fetch, self.sleeps = FakeClock(), Sent(live), fetch, []
        ports = WeatherPorts(fetch, self.sent, lambda: ("01JXYZ0123456789ABCDEFGHJK", NOW), self.clock, self.sleep)
        self.answers = WeatherAnswers(cfg or WeatherConfig(), ports, b"k" * 32)

    async def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)

    def ask(self, lat: object = PARIS["lat"], lon: object = PARIS["lon"], device: str = DEV) -> str:
        frame = copy.deepcopy(REQUEST)
        frame["body"] = {"lat": lat, "lon": lon}
        return asyncio.run(self.answers.request(device, frame))

    def last(self) -> dict[str, Any]:
        device, frame = self.sent.frames[-1]
        assert device == DEV and frame["corr"] == REQUEST["id"] and "seq" not in frame
        assert json.loads(encode(frame, VALIDATOR)) == frame  # the real server encoder accepts it
        return dict(frame)


def no_coordinates(caplog: pytest.LogCaptureFixture) -> None:
    lines = [record.getMessage() for record in caplog.records]
    assert lines, "no log line captured"
    for line in lines:
        assert not any(text in line for text in COORD_TEXTS), line
        assert "latitude" not in line and "open-meteo" not in line, line


@pytest.fixture(autouse=True)
def _all_logs(caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.DEBUG)


def test_a_request_is_answered_with_the_current_weather(caplog: pytest.LogCaptureFixture) -> None:
    rig = Rig(FakeFetch(normal()))
    assert rig.ask() == "current"
    frame = rig.last()
    assert frame["type"] == "weather.current"
    assert frame["body"] == {
        "temp_c": 7.4, "wmo_code": 3, "is_day": False, "min_c": 2.1, "max_c": 9.8, "fetched_at": NOW
    }  # fmt: skip
    [url] = rig.fetch.urls
    assert "latitude=48.86&longitude=2.35" in url and url.startswith("https://api.open-meteo.com/v1/forecast?")
    ok = [r.getMessage() for r in caplog.records if r.getMessage().startswith("weather: fetch ok")]
    assert len(ok) == 1 and ok[0].split()[3].startswith("cell_hash=") and len(ok[0].split()[3]) == len("cell_hash=") + 8
    no_coordinates(caplog)


def test_missing_daily_gives_a_current_answer_without_range(caplog: pytest.LogCaptureFixture) -> None:
    rig = Rig(FakeFetch(without_daily()))
    assert rig.ask() == "current"
    assert set(rig.last()["body"]) == {"temp_c", "wmo_code", "is_day", "fetched_at"}
    no_coordinates(caplog)


def test_cache_hit_within_ttl_and_refetch_after_expiry(caplog: pytest.LogCaptureFixture) -> None:
    rig = Rig(FakeFetch(normal()), WeatherConfig(cache_minutes=30, per_minute=0, per_hour=0))
    assert rig.ask() == "current"
    rig.clock.now += 29 * 60
    assert rig.ask(48.8601, 2.3549) == "current"  # same cell
    assert len(rig.fetch.urls) == 1  # hit
    assert rig.ask(48.87, 2.35) == "current" and len(rig.fetch.urls) == 2  # another cell: miss
    rig.clock.now += 60
    assert rig.ask() == "current" and len(rig.fetch.urls) == 3  # 30 min passed: expired, fetched again
    no_coordinates(caplog)


def test_cache_minutes_zero_fetches_every_time() -> None:
    rig = Rig(FakeFetch(normal()), WeatherConfig(cache_minutes=0))
    rig.ask()
    rig.ask()
    assert len(rig.fetch.urls) == 2


def test_disabled_answers_disabled_and_sends_nothing_out(caplog: pytest.LogCaptureFixture) -> None:
    rig = Rig(FakeFetch(normal()), WeatherConfig(enabled=False))
    assert rig.ask() == "disabled"
    assert rig.last()["body"] == {"reason": "disabled"} and rig.fetch.urls == []
    no_coordinates(caplog)


def test_rate_limit_per_device(caplog: pytest.LogCaptureFixture) -> None:
    rig = Rig(FakeFetch(normal()), WeatherConfig(per_minute=3, per_hour=0))
    assert [rig.ask() for _ in range(4)] == ["current", "current", "current", "rate"]
    assert rig.last()["body"] == {"reason": "rate"}
    assert asyncio.run(rig.answers.request("fedcba9876543210", copy.deepcopy(REQUEST))) == "current"  # other device
    rig.clock.now += 60
    assert rig.ask() == "current"  # the window moved on
    no_coordinates(caplog)


def test_rate_limit_per_hour() -> None:
    rig = Rig(FakeFetch(normal()), WeatherConfig(per_minute=0, per_hour=2))
    assert [rig.ask() for _ in range(3)] == ["current", "current", "rate"]


def test_rate_limit_zero_is_off() -> None:
    rig = Rig(FakeFetch(normal()), WeatherConfig(per_minute=0, per_hour=0))
    assert {rig.ask() for _ in range(50)} == {"current"}


@pytest.mark.parametrize(("lat", "lon"), [(91, 0), (0, -181), (float("nan"), 0), (True, 1), ("48.86", 2.35), (None, 1)])
def test_invalid_coordinates_answer_invalid_without_a_fetch(caplog: pytest.LogCaptureFixture, lat: Any, lon: Any):
    rig = Rig(FakeFetch(normal()))
    assert rig.ask(lat, lon) == "invalid"
    assert rig.last()["body"] == {"reason": "invalid"} and rig.fetch.urls == []
    no_coordinates(caplog)


@pytest.mark.parametrize(
    "first", [UpstreamError(503, "status"), UpstreamError(0, "timeout"), UpstreamError(0, "network")]
)
def test_one_retry_after_backoff_then_success(caplog: pytest.LogCaptureFixture, first: UpstreamError) -> None:
    rig = Rig(FakeFetch(first, normal()))
    assert rig.ask() == "current"
    assert len(rig.fetch.urls) == 2 and rig.sleeps == [RETRY_BACKOFF_S]
    no_coordinates(caplog)


@pytest.mark.parametrize(
    ("error", "fetches"),
    [
        (UpstreamError(500, "status"), 2),
        (UpstreamError(502, "status"), 2),
        (UpstreamError(0, "timeout"), 2),
        (UpstreamError(404, "status"), 1),  # a 4xx is not retried
        (UpstreamError(429, "status"), 1),
        (UpstreamError(200, "body"), 1),
    ],
)
def test_upstream_failure_answers_upstream(caplog: pytest.LogCaptureFixture, error: UpstreamError, fetches: int):
    rig = Rig(FakeFetch(error))
    assert rig.ask() == "upstream"
    assert rig.last()["body"] == {"reason": "upstream"} and len(rig.fetch.urls) == fetches
    lines = [r.getMessage() for r in caplog.records if r.getMessage().startswith("weather: upstream err")]
    assert lines == [f"weather: upstream err code={error.code} kind={error.kind} cell_hash={lines[0][-8:]}"]
    no_coordinates(caplog)


def test_a_failure_is_not_cached() -> None:
    rig = Rig(FakeFetch(UpstreamError(503, "status"), UpstreamError(503, "status"), normal()))
    assert rig.ask() == "upstream"
    assert rig.ask() == "current"


@pytest.mark.parametrize("payload", [{"current": {"temperature_2m": "warm"}}, [], None, {"error": True}])
def test_an_unusable_body_answers_upstream(caplog: pytest.LogCaptureFixture, payload: object) -> None:
    rig = Rig(FakeFetch(payload))
    assert rig.ask() == "upstream"
    assert any(r.getMessage().startswith("weather: upstream err code=200 kind=shape") for r in caplog.records)
    no_coordinates(caplog)


def test_a_broken_fetch_port_answers_upstream_and_logs_the_type_only(caplog: pytest.LogCaptureFixture) -> None:
    class Broken(FakeFetch):
        async def __call__(self, url: str) -> object:
            raise RuntimeError(url)  # the text holds the URL, so the coordinates

    rig = Rig(Broken(normal()))
    assert rig.ask() == "upstream"
    assert "kind=RuntimeError" in caplog.text
    no_coordinates(caplog)


def test_requests_of_one_cell_in_flight_share_one_fetch() -> None:
    release = asyncio.Event()

    class Slow(FakeFetch):
        async def __call__(self, url: str) -> object:
            self.urls.append(url)
            await release.wait()
            return normal()

    rig = Rig(Slow(normal()), WeatherConfig(per_minute=0, per_hour=0))

    async def both() -> list[str]:
        asks = [asyncio.ensure_future(rig.answers.request(DEV, copy.deepcopy(REQUEST))) for _ in range(3)]
        await asyncio.sleep(0)
        await asyncio.sleep(0)
        release.set()
        return list(await asyncio.gather(*asks))

    assert asyncio.run(both()) == ["current"] * 3
    assert len(rig.fetch.urls) == 1 and len(rig.sent.frames) == 3


def test_no_live_connection_is_reported_not_sent() -> None:
    rig = Rig(FakeFetch(normal()), live=False)
    assert rig.ask() == "current not sent"


def test_rate_windows_are_bounded(monkeypatch: pytest.MonkeyPatch) -> None:
    import glasses.weather_answer as module

    monkeypatch.setattr(module, "MAX_LIMITED_DEVICES", 2)
    rig = Rig(FakeFetch(normal()), WeatherConfig(per_minute=1))
    for device in ("a" * 16, "b" * 16, "c" * 16):
        assert asyncio.run(rig.answers.request(device, copy.deepcopy(REQUEST))) == "current"
    assert len(rig.answers._limits) == 2
