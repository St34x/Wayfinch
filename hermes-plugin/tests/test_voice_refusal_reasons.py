# SPDX-License-Identifier: Apache-2.0
"""Every closed ``voice.token`` refusal reason: the schema list and the README row agree, the valid fixtures for a
refusal carry a listed reason, and every reason encodes through the server codec as an unnumbered server frame."""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses.envelope_encode import encode

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
SCHEMA_JSON = json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8"))
SCHEMA = Draft202012Validator(SCHEMA_JSON)
REASONS: list[str] = SCHEMA_JSON["$defs"]["body.voice.token"]["properties"]["refused"]["properties"]["reason"]["enum"]
INDEX: list[dict[str, str]] = json.loads((PROTOCOL / "fixtures" / "index.json").read_text(encoding="utf-8"))["valid"]


def refusal_fixtures() -> dict[str, str]:
    """reason -> fixture file name, for every valid ``voice.token`` fixture that carries a ``refused`` object."""
    found: dict[str, str] = {}
    for item in INDEX:
        if item["type"] != "voice.token":
            continue
        frame = json.loads((PROTOCOL / "fixtures" / "valid" / item["file"]).read_text(encoding="utf-8"))
        if "refused" in frame["body"]:
            found[frame["body"]["refused"]["reason"]] = item["file"]
    return found


def test_the_schema_lists_five_reasons_and_a_replayed_session_has_its_own() -> None:
    expected = ["not_configured", "cap_reached", "rate_limited", "provider_error", "session_used"]
    assert sorted(REASONS) == sorted(expected)


def test_the_readme_row_lists_the_same_reasons_as_the_schema() -> None:
    lines = (PROTOCOL / "README.md").read_text(encoding="utf-8").splitlines()
    row = next(line for line in lines if line.startswith("| `voice.token`"))
    refused = row.split("`refused{reason}` (", 1)[1].split(")", 1)[0]
    assert re.findall(r"`([a-z_]+)`", refused) == REASONS


def test_the_rate_limited_and_session_used_reasons_have_a_valid_fixture() -> None:
    found = refusal_fixtures()
    assert {"rate_limited", "session_used"} <= set(found)
    assert set(found) <= set(REASONS)
    assert found["rate_limited"] != found["session_used"]


@pytest.mark.parametrize("reason", REASONS)
def test_every_reason_encodes_without_seq(reason: str) -> None:
    base = refusal_fixtures()["rate_limited"]
    frame: dict[str, Any] = json.loads((PROTOCOL / "fixtures" / "valid" / base).read_text(encoding="utf-8"))
    frame["body"]["refused"]["reason"] = reason
    sent = json.loads(encode(frame, SCHEMA))  # type: ignore[arg-type]
    assert sent["body"]["refused"] == {"reason": reason}
    assert "seq" not in sent
