# SPDX-License-Identifier: Apache-2.0
"""Fabricated Open-Meteo ``/v1/forecast`` answers in the documented shape (no network; open-meteo.com/en/docs:
``current`` = temperature_2m, weather_code, is_day; ``daily`` = temperature_2m_max/min lists, one value per day), and
fakes of the weather ports for ``glasses.weather_answer``."""

from __future__ import annotations

import copy
from typing import Any

from glasses.weather_fetch import UpstreamError

PARIS = {"lat": 48.8566, "lon": 2.3522}  # rounds to the cell 48.86, 2.35
COORD_TEXTS = ("48.86", "2.35", "48.8566", "2.3522")  # no log line may hold any of these

NORMAL: dict[str, Any] = {
    "latitude": 48.86,
    "longitude": 2.3399997,
    "generationtime_ms": 0.0438690185546875,
    "utc_offset_seconds": 3600,
    "timezone": "Europe/Paris",
    "timezone_abbreviation": "GMT+1",
    "elevation": 43.0,
    "current_units": {"time": "iso8601", "interval": "seconds", "temperature_2m": "°C", "weather_code": "wmo code"},
    "current": {"time": "2026-11-16T18:00", "interval": 900, "temperature_2m": 7.43, "weather_code": 3, "is_day": 0},
    "daily_units": {"time": "iso8601", "temperature_2m_max": "°C", "temperature_2m_min": "°C"},
    "daily": {"time": ["2026-11-16"], "temperature_2m_max": [9.84], "temperature_2m_min": [2.06]},
}


def normal() -> dict[str, Any]:
    return copy.deepcopy(NORMAL)


def without_daily() -> dict[str, Any]:
    payload = normal()
    del payload["daily"]
    return payload


class FakeClock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


class FakeFetch:
    """Answers each call with the next item of ``script``: a JSON value, or an ``UpstreamError`` to raise."""

    def __init__(self, *script: object) -> None:
        self.script = list(script)
        self.urls: list[str] = []

    async def __call__(self, url: str) -> object:
        self.urls.append(url)
        item = self.script.pop(0) if len(self.script) > 1 else self.script[0]
        if isinstance(item, UpstreamError):
            raise item
        return copy.deepcopy(item)


class Sent:
    def __init__(self, live: bool = True) -> None:
        self.frames: list[tuple[str, Any]] = []
        self.live = live

    def __call__(self, device_id: str, frame: Any) -> bool:
        self.frames.append((device_id, frame))
        return self.live
