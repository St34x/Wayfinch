# SPDX-License-Identifier: Apache-2.0
"""The attachments deploy examples agree with the plugin: the config excerpt lists the defaults of
``AttachmentsConfig``, and the edge example's body cap equals the default ``max_upload_bytes`` (the smaller of the two
wins, so the phone's ``welcome.limits.maxUpload`` names the cap that really applies) and passes only the two methods
the routes serve."""

from __future__ import annotations

import re
from dataclasses import asdict
from pathlib import Path

import yaml

from glasses.config_core import AttachmentsConfig

EXAMPLES = Path(__file__).resolve().parents[2] / "deploy" / "examples" / "attachments"
_UNITS = {"": 1, "k": 1 << 10, "m": 1 << 20, "g": 1 << 30}


def _nginx() -> str:
    return (EXAMPLES / "nginx-files-location.conf.example").read_text(encoding="utf-8")


def test_the_config_excerpt_lists_exactly_the_defaults():
    loaded = yaml.safe_load((EXAMPLES / "plugin-config.example.yaml").read_text(encoding="utf-8"))
    assert loaded["gateway"]["platforms"]["glasses"]["extra"]["attachments"] == asdict(AttachmentsConfig())


def test_the_edge_body_cap_equals_the_default_upload_cap_of_500_mib():
    found = re.findall(r"^\s*client_max_body_size\s+(\d+)([kmg]?);", _nginx(), re.MULTILINE | re.IGNORECASE)
    assert len(found) == 1
    number, unit = found[0]
    assert int(number) * _UNITS[unit.lower()] == AttachmentsConfig().max_upload_bytes == 524_288_000
    assert AttachmentsConfig().max_download_bytes == 524_288_000


def test_the_edge_passes_only_get_and_post_and_streams_the_body():
    text = _nginx()
    assert "if ($request_method !~ ^(GET|POST)$) { return 444; }" in text
    assert "if ($ssl_client_verify != SUCCESS) { return 444; }" in text
    assert re.search(r"^\s*proxy_request_buffering off;", text, re.MULTILINE)
    assert "limit_req zone=glasses_files_fp burst=10 nodelay;" in text
