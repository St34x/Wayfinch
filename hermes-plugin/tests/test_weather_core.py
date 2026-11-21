# SPDX-License-Identifier: Apache-2.0
"""The weather core (``glasses.weather``): the rounded cell, its keyed log hash, the base URL allowlist, the forecast
URL, the parser of the upstream JSON (normal, missing daily, bad types, huge values) and the cache on a fake clock."""

from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator
from weather_helpers import normal, without_daily

from glasses.weather import (
    DEFAULT_BASE_URL,
    WeatherCache,
    base_url_ok,
    cell,
    cell_hash,
    forecast_url,
    parse,
)

SCHEMA = json.loads((Path(__file__).resolve().parents[2] / "protocol" / "envelope.schema.json").read_text("utf-8"))
VALIDATOR = Draft202012Validator(SCHEMA)
AT = "2026-11-16T17:55:12Z"


def frame_of(body: Any) -> dict[str, Any]:
    return {"v": 1, "id": "01JABCDEFGHJKMNPQRSTVWXYZ0", "type": "weather.current", "ts": AT, "body": body}


# --- cell ---------------------------------------------------------------------------------------------------------


def test_cell_rounds_to_two_decimals_and_folds_negative_zero() -> None:
    assert cell(48.8566, 2.3522) == (48.86, 2.35)
    assert cell(-0.001, -0.004) == (0.0, 0.0)
    assert math.copysign(1, cell(-0.001, 0)[0]) == 1  # type: ignore[index]
    assert cell(90, -180) == (90.0, -180.0)


@pytest.mark.parametrize(
    ("lat", "lon"),
    [
        (90.01, 0),
        (-90.5, 0),
        (0, 180.5),
        (0, -181),
        (math.nan, 0),
        (0, math.inf),
        (True, 0),
        ("48.86", 2.35),
        (None, 2.35),
        ([48.86], 2.35),
    ],
)
def test_cell_refuses_what_is_not_a_finite_number_in_range(lat: object, lon: object) -> None:
    assert cell(lat, lon) is None


def test_cell_hash_is_eight_hex_keyed_and_holds_no_coordinate() -> None:
    where = (48.86, 2.35)
    one, two = cell_hash(b"k" * 32, where), cell_hash(b"j" * 32, where)
    assert len(one) == 8 and int(one, 16) >= 0 and one != two
    assert cell_hash(b"k" * 32, where) == one  # stable inside one process
    assert cell_hash(b"k" * 32, (48.87, 2.35)) != one


# --- base URL and forecast URL --------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "url", ["https://api.open-meteo.com", "https://api.open-meteo.com/", "https://customer-api.open-meteo.com"]
)
def test_allowed_base_urls(url: str) -> None:
    assert base_url_ok(url)


@pytest.mark.parametrize(
    "url",
    [
        "http://api.open-meteo.com",
        "https://api.open-meteo.com.example.com",
        "https://example.com",
        "https://API.open-meteo.com",
        "https://user@api.open-meteo.com",
        "https://api.open-meteo.com:8443",
        "https://api.open-meteo.com:443",
        "https://api.open-meteo.com/v1",
        "https://api.open-meteo.com/?x=1",
        "https://api.open-meteo.com/#f",
        "https://api.open-meteo.com\n",
        " https://api.open-meteo.com",
        "",
        None,
        42,
    ],
)
def test_refused_base_urls(url: object) -> None:
    assert not base_url_ok(url)


def test_forecast_url_has_the_documented_query() -> None:
    url = forecast_url(DEFAULT_BASE_URL + "/", (48.86, 2.35))
    assert url == (
        "https://api.open-meteo.com/v1/forecast?latitude=48.86&longitude=2.35"
        "&current=temperature_2m%2Cweather_code%2Cis_day&daily=temperature_2m_max%2Ctemperature_2m_min"
        "&timezone=auto&forecast_days=1"
    )


def test_forecast_url_refuses_a_base_url_outside_the_allowlist() -> None:
    with pytest.raises(ValueError, match="refused") as caught:
        forecast_url("https://example.com", (48.86, 2.35))
    assert "48.86" not in str(caught.value)


# --- parse ---------------------------------------------------------------------------------------------------------


def test_parse_normal_answer() -> None:
    body = parse(normal(), AT)
    assert body == {"temp_c": 7.4, "wmo_code": 3, "is_day": False, "min_c": 2.1, "max_c": 9.8, "fetched_at": AT}
    assert VALIDATOR.is_valid(frame_of(body))


def test_parse_without_daily_leaves_min_and_max_out() -> None:
    body = parse(without_daily(), AT)
    assert body == {"temp_c": 7.4, "wmo_code": 3, "is_day": False, "fetched_at": AT}
    assert VALIDATOR.is_valid(frame_of(body))


@pytest.mark.parametrize(
    "daily",
    [
        {},
        {"temperature_2m_max": [], "temperature_2m_min": []},
        {"temperature_2m_max": [None], "temperature_2m_min": [None]},
        {"temperature_2m_max": "9.8", "temperature_2m_min": "2.1"},
        {"temperature_2m_max": [2.0], "temperature_2m_min": [9.0]},  # min above max: both dropped
        [],
        None,
    ],
)
def test_parse_drops_an_unusable_daily_range(daily: object) -> None:
    payload = normal()
    payload["daily"] = daily
    body = parse(payload, AT)
    assert body is not None and "min_c" not in body and "max_c" not in body


def test_parse_keeps_one_good_daily_value() -> None:
    payload = normal()
    payload["daily"]["temperature_2m_min"] = [None]
    assert parse(payload, AT) == {"temp_c": 7.4, "wmo_code": 3, "is_day": False, "max_c": 9.8, "fetched_at": AT}


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("temperature_2m", "7.4"),
        ("temperature_2m", None),
        ("temperature_2m", True),
        ("temperature_2m", math.nan),
        ("temperature_2m", math.inf),
        ("weather_code", 3.5),
        ("weather_code", "3"),
        ("weather_code", -1),
        ("weather_code", 100),
        ("weather_code", 1e300),
        ("is_day", 2),
        ("is_day", "1"),
        ("is_day", None),
    ],
)
def test_parse_refuses_bad_types_in_current(key: str, value: object) -> None:
    payload = normal()
    payload["current"][key] = value
    assert parse(payload, AT) is None


@pytest.mark.parametrize("payload", [None, [], "x", {}, {"current": None}, {"current": []}, {"daily": {}}])
def test_parse_refuses_a_payload_without_current(payload: object) -> None:
    assert parse(payload, AT) is None


@pytest.mark.parametrize(
    ("raw", "expected"),
    [(1e308, 100.0), (-1e308, -100.0), (100.04, 100.0), (-273.15, -100.0), (99.96, 100.0), (-0.04, 0.0), (12, 12.0)],
)
def test_parse_clamps_huge_values_and_rounds_to_one_decimal(raw: float, expected: float) -> None:
    payload = normal()
    payload["current"]["temperature_2m"] = raw
    payload["daily"] = {"temperature_2m_max": [raw], "temperature_2m_min": [raw]}
    body = parse(payload, AT)
    assert body is not None and body["temp_c"] == expected and body["min_c"] == body["max_c"] == expected
    assert json.dumps(body["temp_c"]) != "-0.0"  # no negative zero on the wire
    assert VALIDATOR.is_valid(frame_of(body))


def test_parse_accepts_wmo_code_as_an_integral_float_and_is_day_as_bool() -> None:
    payload = normal()
    payload["current"] |= {"weather_code": 95.0, "is_day": True}
    body = parse(payload, AT)
    assert body is not None and body["wmo_code"] == 95 and isinstance(body["wmo_code"], int) and body["is_day"]


# --- cache ---------------------------------------------------------------------------------------------------------

BODY: Any = {"temp_c": 1.0, "wmo_code": 0, "is_day": True, "fetched_at": AT}
HERE, THERE = (48.86, 2.35), (52.52, 13.41)


def test_cache_hit_miss_and_expiry() -> None:
    cache = WeatherCache(ttl_s=1800)
    assert cache.get(HERE, 0.0) is None  # miss
    cache.put(HERE, BODY, 0.0)
    assert cache.get(HERE, 1799.9) is BODY  # hit
    assert cache.get(THERE, 1.0) is None  # another cell
    assert cache.get(HERE, 1800.0) is None and len(cache) == 0  # expired and dropped


def test_cache_ttl_zero_keeps_nothing() -> None:
    cache = WeatherCache(ttl_s=0)
    cache.put(HERE, BODY, 0.0)
    assert cache.get(HERE, 0.0) is None and len(cache) == 0


def test_cache_is_bounded_oldest_first() -> None:
    cache = WeatherCache(ttl_s=60, max_entries=2)
    cache.put((1.0, 1.0), BODY, 0.0)
    cache.put((2.0, 2.0), BODY, 0.0)
    cache.put((3.0, 3.0), BODY, 0.0)
    assert len(cache) == 2 and cache.get((1.0, 1.0), 0.0) is None and cache.get((3.0, 3.0), 0.0) is BODY
