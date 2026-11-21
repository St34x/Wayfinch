# SPDX-License-Identifier: Apache-2.0
"""A provider key pasted into a ``voice`` setting by mistake is never printed: not by ``config check``, not by the
gateway's validation log line. The settings that carry the streaming provider and the mint env names have no echo."""

from __future__ import annotations

import io
import logging
from typing import Any

import pytest
import yaml

from glasses import admin
from glasses import config as gcfg

from test_config_check import EXAMPLE

PASTED = "AbCd1234EfGh5678IjKl9012"  # key-shaped: fails every voice name / enum pattern
URL_WITH_KEY = f"https://user:{PASTED}@api.example.com"
FIELDS = [
    ("stream_stt",),
    ("mint", "key_env"),
    ("mint", "credentials_dir_env"),
]
VALUES = [PASTED, URL_WITH_KEY, f"{PASTED}\nglasses config invalid: forged"]


def voice_with(path: tuple[str, ...], value: Any) -> dict[str, Any]:
    node: Any = value
    for key in reversed(path):
        node = {key: node}
    return {"voice": node}


@pytest.mark.parametrize("value", VALUES, ids=["bare", "url", "newline"])
@pytest.mark.parametrize("path", FIELDS, ids=[".".join(p) for p in FIELDS])
def test_check_never_prints_a_pasted_value(path, value):
    errors = gcfg.check(voice_with(path, value)).errors
    assert errors and all(PASTED not in e and PASTED[:8] not in e and "forged" not in e for e in errors), errors
    assert all("\n" not in e for e in errors)


@pytest.mark.parametrize("value", VALUES, ids=["bare", "url", "newline"])
@pytest.mark.parametrize("path", FIELDS, ids=[".".join(p) for p in FIELDS])
def test_the_gateway_validation_log_never_carries_a_pasted_value(path, value, caplog):
    caplog.set_level(logging.DEBUG)
    ok = gcfg.validate_config({"extra": voice_with(path, value)})
    assert ok is False and PASTED not in caplog.text and PASTED[:8] not in caplog.text
    assert [r.getMessage() for r in caplog.records if "forged" in r.getMessage()] == []


@pytest.mark.parametrize("path", FIELDS, ids=[".".join(p) for p in FIELDS])
def test_the_config_check_command_never_prints_a_pasted_value(path, tmp_path):
    data = yaml.safe_load(EXAMPLE.read_text(encoding="utf-8"))
    voice = data["gateway"]["platforms"]["glasses"]["extra"]["voice"]
    (voice if len(path) == 1 else voice["mint"])[path[-1]] = URL_WITH_KEY
    file = tmp_path / "config.yaml"
    file.write_text(yaml.safe_dump(data), encoding="utf-8")
    out = io.StringIO()
    assert admin.main(["config", "check", "--config", str(file)], {}, out) == admin.EXIT_ERRORS
    assert PASTED not in out.getvalue() and "api.example.com" not in out.getvalue()


def test_a_value_the_streaming_provider_enum_refuses_is_named_by_its_length_only():
    [error] = gcfg.check({"voice": {"stream_stt": "deepgram"}}).errors
    assert "deepgram" not in error and error.startswith("voice.stream_stt: must be empty or soniox")


def test_the_example_config_with_streaming_on_passes_the_check():
    out = io.StringIO()
    assert admin.main(["config", "check", "--config", str(EXAMPLE)], {}, out) == admin.EXIT_OK, out.getvalue()
