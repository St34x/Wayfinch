# SPDX-License-Identifier: Apache-2.0
"""T1.354a: the wire contract of ``approval.request`` (protocol/README.md, Message types; SEC delta F1, F3).

``choices`` always holds ``deny`` and only ``once``/``deny``; ``source`` is ``hermes`` and nothing else; ``profile``
follows ``^[a-z][a-z0-9_-]{0,31}$``; no field outside the allowlist. The server's encoder refuses such a frame and its
decoder refuses it at the schema step (``InvalidFrame``, before the direction rule). SAT-GS-354-01, -02, -04, -08
(codec halves); the Kotlin halves are in ``android/protocol`` (``CodecApprovalRequestTest``).
"""

from __future__ import annotations

import copy
import json
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses.envelope import InvalidFrame, InvalidSeq, decode
from glasses.envelope_encode import EncodeRefused, encode
from glasses.envelope_rules import BYTE_LIMITS, TIMESTAMP_FIELDS

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
SCHEMA = json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8"))
VALIDATOR = Draft202012Validator(SCHEMA)
FULL = json.loads((PROTOCOL / "fixtures" / "valid" / "approval.request-full.json").read_text(encoding="utf-8"))
ALLOWLIST = ("approvalId", "source", "profile", "tool", "summary", "forText", "requestedAt", "cwd", "detail")


def frame(**changes: Any) -> dict[str, Any]:
    out = copy.deepcopy(FULL)
    for key, value in changes.items():
        if value is None:
            out["body"].pop(key)
        else:
            out["body"][key] = value
    return out


def refused_both_ways(bad: dict[str, Any]) -> None:
    with pytest.raises(EncodeRefused) as caught:
        encode(bad, VALIDATOR)
    assert caught.value.reason == "schema"
    with pytest.raises(InvalidFrame):
        decode(json.dumps(bad), VALIDATOR)


def test_the_full_fixture_carries_every_allowlisted_field_and_encodes() -> None:
    assert set(FULL["body"]) == {*ALLOWLIST, "choices", "expiresAt"}
    assert json.loads(encode(FULL, VALIDATOR))["body"] == FULL["body"]


def test_the_body_properties_are_exactly_the_allowlist() -> None:
    body = SCHEMA["$defs"]["body.approval.request"]
    assert body["additionalProperties"] is False
    assert set(body["properties"]) == {*ALLOWLIST, "choices", "expiresAt"}
    assert set(body["required"]) == {"approvalId", "source", "summary", "choices", "expiresAt"}


@pytest.mark.parametrize("choices", [["deny"], ["deny", "once"], ["once", "deny"]])
def test_choices_with_deny_encode(choices: list[str]) -> None:
    assert json.loads(encode(frame(choices=choices), VALIDATOR))["body"]["choices"] == choices


@pytest.mark.parametrize("choices", [["once"], []])
def test_choices_without_deny_are_refused(choices: list[str]) -> None:
    """AC-01 / SAT-GS-354-04; planted: drop ``contains`` from the schema -> ``["once"]`` passes -> red."""
    refused_both_ways(frame(choices=choices))


@pytest.mark.parametrize(
    "choices", [["deny", "always"], ["deny", "session"], ["always"], ["session"], ["deny", "once", "always"]]
)
def test_always_and_session_are_refused(choices: list[str]) -> None:
    """AC-03 / SAT-GS-354-02 (codec half)."""
    refused_both_ways(frame(choices=choices))


@pytest.mark.parametrize("source", ["phone_skill", "root_side", "rule_of_two", "notify", "", "Hermes", "hermes "])
def test_a_source_other_than_hermes_is_refused(source: str) -> None:
    """AC-02 / SAT-GS-354-01 (codec half); planted: add ``phone_skill`` to the enum -> red."""
    refused_both_ways(frame(source=source))


def test_the_source_enum_is_hermes_only_and_required() -> None:
    assert SCHEMA["$defs"]["body.approval.request"]["properties"]["source"]["enum"] == ["hermes"]
    refused_both_ways(frame(source=None))


@pytest.mark.parametrize(
    "profile", ["RootSide", "1dev", "-work", "work\n", "d" * 33, "", "work asks", "dév", "◆root_side"]
)
def test_a_profile_outside_the_pattern_is_refused(profile: str) -> None:
    """AC-04 / SAT-GS-354-08 (codec half)."""
    refused_both_ways(frame(profile=profile))


@pytest.mark.parametrize("profile", ["work", "a", "work_2-b", "w" * 32])
def test_a_profile_inside_the_pattern_encodes(profile: str) -> None:
    assert json.loads(encode(frame(profile=profile), VALIDATOR))["body"]["profile"] == profile


@pytest.mark.parametrize("extra", ["reason", "env", "argv_full", "preview", "agent", "always"])
def test_a_field_outside_the_allowlist_is_refused(extra: str) -> None:
    """AC-04: ``additionalProperties: false`` kept."""
    refused_both_ways(frame(**{extra: "x"}))


@pytest.mark.parametrize(
    ("field", "value"),
    [
        ("tool", "shell; rm"),
        ("tool", "t" * 65),
        ("tool", "terminal\n"),
        ("forText", ""),
        ("forText", "x" * 201),
        ("forText", "run \u202etests"),
        ("cwd", ""),
        ("cwd", "/" * 513),
        ("cwd", "/srv/\u2066x"),
        ("requestedAt", "2026-10-03 17:58:00"),
    ],
)
def test_the_metadata_fields_hold_their_limits(field: str, value: str) -> None:
    refused_both_ways(frame(**{field: value}))


def test_the_utf8_limits_and_the_timestamp_rule_cover_the_new_fields() -> None:
    limits = {(t, p): n for t, p, n in BYTE_LIMITS}
    assert limits[("approval.request", "forText")] == 200
    assert limits[("approval.request", "cwd")] == 512
    assert ("approval.request", "requestedAt") in TIMESTAMP_FIELDS
    with pytest.raises(EncodeRefused) as caught:
        encode(frame(forText="ж" * 101), VALIDATOR)  # 101 code points (schema ok), 202 bytes
    assert caught.value.reason == "too_many_bytes"
    with pytest.raises(EncodeRefused) as caught:
        encode(frame(requestedAt="2027-02-29T10:00:00Z"), VALIDATOR)
    assert caught.value.reason == "feb_29"


def test_a_valid_request_from_the_device_fails_only_on_direction() -> None:
    """The decoder reaches the direction rule only after the schema step: every refusal above is the schema's."""
    with pytest.raises(InvalidSeq):
        decode(json.dumps(FULL), VALIDATOR)
