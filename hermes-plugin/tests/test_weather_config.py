# SPDX-License-Identifier: Apache-2.0
"""``weather`` settings: defaults, bounds, 0 kept as 0, and the exact https host allowlist of ``base_url``."""

from __future__ import annotations

import pytest

from glasses import config as gcfg
from glasses.config_core import WeatherConfig
from glasses.weather import DEFAULT_BASE_URL


def errors(weather: object) -> list[str]:
    return gcfg.check({"weather": weather}).errors


def test_defaults() -> None:
    assert gcfg.load({}).weather == WeatherConfig() == gcfg.load({"weather": None}).weather
    assert WeatherConfig() == WeatherConfig(True, "", 30, 5, 10, 120)  # "" = the built-in host
    assert DEFAULT_BASE_URL == "https://api.open-meteo.com"
    assert gcfg.load({"weather": {"base_url": DEFAULT_BASE_URL}}).weather.base_url == DEFAULT_BASE_URL


def test_full_settings_load_and_zero_stays_zero() -> None:
    raw = {"enabled": False, "base_url": "https://customer-api.open-meteo.com", "cache_minutes": 0, "timeout_s": 2}
    cfg = gcfg.load({"weather": {**raw, "per_minute": 0, "per_hour": 0}}).weather
    assert cfg == WeatherConfig(False, "https://customer-api.open-meteo.com", 0, 2, 0, 0)


@pytest.mark.parametrize(
    "url",
    [
        "http://api.open-meteo.com",
        "https://example.com",
        "https://api.open-meteo.com.example.com",
        "https://api.open-meteo.com:8443",
        "https://user@api.open-meteo.com",
        "https://api.open-meteo.com/v1",
        "https://api.open-meteo.com/?a=b",
        "ftp://api.open-meteo.com",
    ],
)
def test_base_url_outside_the_allowlist_is_an_error(url: str) -> None:
    [error] = errors({"base_url": url})
    assert error.startswith("weather.base_url: must be empty, or https:// with the host api.open-meteo.com")
    assert url == "" or url not in error  # a refused value is never echoed


@pytest.mark.parametrize(
    ("key", "value", "text"),
    [
        ("cache_minutes", -1, "must be an integer 0-1440"),
        ("cache_minutes", 1441, "must be an integer 0-1440"),
        ("timeout_s", 0, "must be an integer 1-30"),
        ("timeout_s", 31, "must be an integer 1-30"),
        ("per_minute", -1, "must be an integer 0-10000"),
        ("per_hour", "120", "must be an integer 0-100000"),
        ("enabled", "yes", "must be true or false"),
    ],
)
def test_bounds(key: str, value: object, text: str) -> None:
    [error] = errors({key: value})
    assert error.startswith(f"weather.{key}: {text}")


def test_unknown_key_is_warned_and_dropped() -> None:
    result = gcfg.check({"weather": {"cache_minuts": 5}})
    assert result.errors == [] and any("did you mean weather.cache_minutes" in w for w in result.warnings)
