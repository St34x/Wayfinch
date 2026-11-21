# SPDX-License-Identifier: Apache-2.0
"""``voice`` settings (T1.165a): bounds, env-name rules, defaults; no URL key; no secret value echoed."""

from __future__ import annotations

import pytest

from glasses import config as gcfg
from glasses.config_core import VoiceMintConfig

MINT = {
    "command": ["infisical", "secrets", "agent-proxy", "connect", "--silent", "--path=/Example_STT", "--"],
    "child_env": {"INFISICAL_ENVIRONMENT": "prod", "INFISICAL_AGENT_PROXY_ADDRESS": "127.0.0.1:8200"},
    "credentials_dir": "/run/credentials/example",
    "secret_env_files": {"INFISICAL_UNIVERSAL_AUTH_CLIENT_SECRET": "client-secret"},
    "home_dir": "/var/lib/example/mint-home",
    "key_env": "SONIOX_API_KEY",
    "timeout_s": 20,
}


def errors(voice: object) -> list[str]:
    return gcfg.check({"voice": voice}).errors


def test_defaults():
    cfg = gcfg.load({})
    assert (cfg.voice_token_ttl_s, cfg.voice_mint) == (60, VoiceMintConfig())
    assert VoiceMintConfig().command == () and VoiceMintConfig().timeout_s == 20
    assert gcfg.load({"voice": None}).voice_mint == VoiceMintConfig()


def test_full_settings_load():
    cfg = gcfg.load({"voice": {"token_ttl_s": 30, "mint": MINT}})
    m = cfg.voice_mint
    assert cfg.voice_token_ttl_s == 30
    assert m.command == tuple(MINT["command"])
    assert dict(m.child_env) == MINT["child_env"] and dict(m.secret_env_files) == MINT["secret_env_files"]
    assert (m.credentials_dir, m.home_dir, m.key_env, m.timeout_s) == (
        "/run/credentials/example",
        "/var/lib/example/mint-home",
        "SONIOX_API_KEY",
        20,
    )


@pytest.mark.parametrize("ttl", [0, 61, 3600, "60", True])
def test_token_ttl_out_of_bounds(ttl):
    [error] = errors({"token_ttl_s": ttl})
    assert error.startswith("voice.token_ttl_s: must be an integer 1-60")


@pytest.mark.parametrize("timeout", [4, 31, 600])
def test_timeout_out_of_bounds(timeout):
    [error] = errors({"mint": {"timeout_s": timeout}})
    assert error.startswith("voice.mint.timeout_s: must be an integer 5-30")


@pytest.mark.parametrize(
    "name", ["LD_PRELOAD", "LD_AUDIT", "PATH", "HOME", "PYTHONPATH", "PYTHONSTARTUP", "lower", "1X"]
)
@pytest.mark.parametrize("key", ["child_env", "secret_env_files"])
def test_reserved_or_bad_env_names_refused(key, name):
    value = "relative/evil-value.so" if key == "child_env" else "client-secret"
    [error] = errors({"mint": {key: {name: value}}})
    assert error.startswith(f"voice.mint.{key}: must be a mapping of env var names")
    assert "evil-value" not in error


@pytest.mark.parametrize("file_name", ["../client-secret", "Client", "a/b", "", "x" * 65])
def test_secret_file_names_refused(file_name):
    [error] = errors({"mint": {"secret_env_files": {"CLIENT_SECRET": file_name}}})
    assert error.startswith("voice.mint.secret_env_files")


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("credentials_dir", "relative/dir"),
        ("home_dir", "relative"),
        ("home_dir", " /lead-space"),
        ("command", ["has space"]),
        ("command", [""]),
        ("command", ["x"] * 17),
        ("key_env", "lower"),
        ("credentials_dir_env", "BAD-NAME"),
    ],
)
def test_other_values_refused(key, value):
    [error] = errors({"mint": {key: value}})
    assert error.startswith((f"voice.mint.{key}: ", f"voice.mint.{key}[0]: "))  # a bad list item names its index


def test_child_env_value_is_never_echoed():
    [error] = errors({"mint": {"child_env": {"TOKEN": "canary\u0007value"}}})
    assert "canary" not in error


def test_no_voice_key_takes_a_url_or_a_session_cap():
    props = gcfg.schema()["properties"]["voice"]["properties"]
    names = set(props) | set(props["mint"]["properties"])
    assert not any("url" in n or "endpoint" in n or "host" in n or "session" in n for n in names)


def test_streaming_is_off_by_default_with_no_daily_limit():
    cfg = gcfg.load({})
    assert (cfg.voice_stream_stt, cfg.voice_stream_minutes_per_day) == ("", 0)
    cfg = gcfg.load({"voice": {"stream_stt": "soniox", "stream_minutes_per_day": 1}})
    assert (cfg.voice_stream_stt, cfg.voice_stream_minutes_per_day) == ("soniox", 1)


@pytest.mark.parametrize("provider", ["deepgram", "Soniox", "soniox ", 1, None])
def test_stream_stt_names_a_known_provider_or_nothing(provider):
    [error] = errors({"stream_stt": provider})
    assert error.startswith("voice.stream_stt: must be")


@pytest.mark.parametrize("minutes", [-1, 1441, "60", True, 1.5])
def test_stream_minutes_per_day_out_of_bounds(minutes):
    [error] = errors({"stream_minutes_per_day": minutes})
    assert error.startswith("voice.stream_minutes_per_day: must be an integer 0-1440")
