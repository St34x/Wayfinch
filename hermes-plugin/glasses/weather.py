# SPDX-License-Identifier: Apache-2.0
"""Weather core (pure, no I/O): the rounded cell, its log hash, the forecast URL, the upstream parser and the cache.

The phone sends ``weather.request{lat, lon}``; the answer is built from Open-Meteo's ``/v1/forecast`` JSON
(``glasses.weather_answer`` drives it, ``glasses.weather_fetch`` does the HTTP). Everything that decides what is
asked and what is answered lives here, so it is tested without a network:

* ``cell``: a coordinate pair is accepted only as two finite real numbers in range (never a bool, NaN or infinity)
  and rounded to 2 decimals (about 1 km); the cell is the cache key and the only place coordinates go upstream.
* ``cell_hash``: 8 hex of an HMAC-SHA256 of the cell under a per-process key, the only trace of a cell in a log line:
  stable inside one process (cache hits correlate), useless for recovering the place (a plain hash of ~6.5e8 cells
  is brute-forced in seconds).
* ``forecast_url``: the base URL is checked again here (https, host exactly in ``ALLOWED_HOSTS``, no userinfo, port,
  query or fragment) whatever the config layer did, so a bad value never reaches the HTTP adapter.
* ``parse``: the upstream JSON is untrusted. ``current.temperature_2m`` must be a finite number, ``weather_code`` an
  integer 0-99 (``3.0`` counts as 3), ``is_day`` 0/1 or a boolean, else the answer is ``None`` (= ``upstream``).
  Temperatures are rounded to 1 decimal and clamped to -100..100 (the schema's range). The day's min/max are optional:
  a missing, empty or non-number ``daily`` value leaves the field out; a min above the max drops both.
* ``WeatherCache``: answers per cell for ``ttl_s`` seconds of an injected monotonic clock, at most ``max_entries``
  cells (the oldest goes first); ``ttl_s`` 0 = no cache.
"""

from __future__ import annotations

import hashlib
import hmac
import math
from collections import OrderedDict
from collections.abc import Mapping
from dataclasses import dataclass
from typing import Final
from urllib.parse import urlencode, urlsplit

from .generated.protocol_types import WeatherCurrentBody

DEFAULT_BASE_URL: Final = "https://api.open-meteo.com"
# Exact host names a base URL may name (the free API and the paid customer API of the same provider).
ALLOWED_HOSTS: Final = frozenset({"api.open-meteo.com", "customer-api.open-meteo.com"})
FORECAST_PATH: Final = "/v1/forecast"
CELSIUS_MIN, CELSIUS_MAX = -100.0, 100.0  # = the schema's bounds of temp_c / min_c / max_c
WMO_MAX: Final = 99
CACHE_MAX_ENTRIES: Final = 1024
_QUERY: Final = (
    ("current", "temperature_2m,weather_code,is_day"),
    ("daily", "temperature_2m_max,temperature_2m_min"),
    ("timezone", "auto"),
    ("forecast_days", "1"),
)

Cell = tuple[float, float]


def _real(value: object) -> float | None:
    """A finite int/float as float; None for a bool, a string, NaN, infinity or anything else."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    number = float(value)
    return number if math.isfinite(number) else None


def cell(lat: object, lon: object) -> Cell | None:
    """The rounded cell of a ``weather.request``, or None when either coordinate is not a usable number in range."""
    lat_f, lon_f = _real(lat), _real(lon)
    if lat_f is None or lon_f is None or not (-90 <= lat_f <= 90 and -180 <= lon_f <= 180):
        return None
    return round(lat_f, 2) + 0.0, round(lon_f, 2) + 0.0  # + 0.0: -0.0 and 0.0 are one cell and one hash


def cell_hash(key: bytes, where: Cell) -> str:
    """8 hex characters naming ``where`` in a log line (keyed: not reversible without the process's key)."""
    return hmac.new(key, f"{where[0]:.2f},{where[1]:.2f}".encode(), hashlib.sha256).hexdigest()[:8]


def base_url_ok(base_url: object) -> bool:
    """``https://<allowed host>`` with an optional ``/``: no userinfo, port, path, query or fragment."""
    if not isinstance(base_url, str) or not base_url.isascii() or not base_url.isprintable() or " " in base_url:
        return False
    try:
        parts = urlsplit(base_url)
        port = parts.port
    except ValueError:
        return False
    plain = not (parts.username or parts.password or port or parts.query or parts.fragment)
    return parts.scheme == "https" and parts.netloc in ALLOWED_HOSTS and plain and parts.path in ("", "/")


def forecast_url(base_url: str, where: Cell) -> str:
    """The forecast GET URL for ``where``; raises ValueError for a base URL ``base_url_ok`` refuses."""
    if not base_url_ok(base_url):
        raise ValueError("weather base URL refused")
    query = urlencode((("latitude", f"{where[0]:.2f}"), ("longitude", f"{where[1]:.2f}"), *_QUERY))
    return f"{base_url.rstrip('/')}{FORECAST_PATH}?{query}"


def _celsius(value: object) -> float | None:
    number = _real(value)
    return None if number is None else min(CELSIUS_MAX, max(CELSIUS_MIN, round(number, 1))) + 0.0


def _wmo(value: object) -> int | None:
    number = _real(value)
    if number is None or not number.is_integer() or not 0 <= number <= WMO_MAX:
        return None
    return int(number)


def _is_day(value: object) -> bool | None:
    if isinstance(value, bool):
        return value
    number = _real(value)
    return None if number not in (0.0, 1.0) else number == 1.0


def _first(daily: object, key: str) -> float | None:
    values = daily.get(key) if isinstance(daily, Mapping) else None
    return _celsius(values[0]) if isinstance(values, list) and values else None


def parse(payload: object, fetched_at: str) -> WeatherCurrentBody | None:
    """The ``weather.current`` body of an upstream JSON value, or None when it is not usable."""
    current = payload.get("current") if isinstance(payload, Mapping) else None
    if not isinstance(current, Mapping):
        return None
    temp, code = _celsius(current.get("temperature_2m")), _wmo(current.get("weather_code"))
    day = _is_day(current.get("is_day"))
    if temp is None or code is None or day is None:
        return None
    body: WeatherCurrentBody = {"temp_c": temp, "wmo_code": code, "is_day": day, "fetched_at": fetched_at}
    payload_daily = payload.get("daily") if isinstance(payload, Mapping) else None
    low, high = _first(payload_daily, "temperature_2m_min"), _first(payload_daily, "temperature_2m_max")
    if low is not None and high is not None and low > high:
        low = high = None
    if low is not None:
        body["min_c"] = low
    if high is not None:
        body["max_c"] = high
    return body


@dataclass(frozen=True)
class _Entry:
    body: WeatherCurrentBody
    stored_at: float


class WeatherCache:
    """Answers per cell, kept ``ttl_s`` seconds of the caller's monotonic time; bounded to ``max_entries`` cells."""

    def __init__(self, ttl_s: float, max_entries: int = CACHE_MAX_ENTRIES) -> None:
        self._ttl_s, self._max = ttl_s, max_entries
        self._entries: OrderedDict[Cell, _Entry] = OrderedDict()

    def get(self, where: Cell, now: float) -> WeatherCurrentBody | None:
        entry = self._entries.get(where)
        if entry is None:
            return None
        if now - entry.stored_at >= self._ttl_s:
            del self._entries[where]
            return None
        return entry.body

    def put(self, where: Cell, body: WeatherCurrentBody, now: float) -> None:
        if self._ttl_s <= 0:
            return
        self._entries.pop(where, None)
        self._entries[where] = _Entry(body, now)
        while len(self._entries) > self._max:
            self._entries.popitem(last=False)

    def __len__(self) -> int:
        return len(self._entries)
