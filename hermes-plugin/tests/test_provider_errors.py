# SPDX-License-Identifier: Apache-2.0
"""T1.351b: typed provider error codes (protocol/README.md, *Error codes used so far*).

A provider failure maps to one code of the closed list (``rate_limited``, ``out_of_credits``, ``provider_down``,
``provider_error``), an unmapped one to ``provider_error``; the frame is a connection-scoped ``error`` without ``seq``,
with the fixed message of its code and never the provider's text; an unknown code and a ``seq`` are refused at encode.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses.envelope import decode
from glasses.envelope_encode import EncodeRefused, encode
from glasses.envelope_rules import PROVIDER_ERROR_CODES
from glasses.provider_errors import (
    GENERIC,
    MESSAGES,
    ProviderFailure,
    code_for,
    encode_provider_error,
    provider_error_frame,
)

SCHEMA = json.loads((Path(__file__).resolve().parents[2] / "protocol" / "envelope.schema.json").read_text("utf-8"))
VALIDATOR = Draft202012Validator(SCHEMA)
HEADER = ("01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-10-03T18:00:00Z")
CODES = ("rate_limited", "out_of_credits", "provider_down", "provider_error")

# (reason, status) -> code. Reasons: FailoverReason values of the pinned Hermes clone (agent/error_classifier.py).
TABLE = (
    ("rate_limit", None, "rate_limited"),
    ("upstream_rate_limit", None, "rate_limited"),
    ("billing", None, "out_of_credits"),
    ("overloaded", None, "provider_down"),
    ("server_error", None, "provider_down"),
    ("timeout", None, "provider_down"),
    ("auth", None, "provider_error"),
    ("auth_permanent", None, "provider_error"),
    ("context_overflow", None, "provider_error"),
    ("content_policy_blocked", None, "provider_error"),
    ("model_not_found", None, "provider_error"),
    ("format_error", None, "provider_error"),
    ("unknown", None, "provider_error"),
    (None, 429, "rate_limited"),
    (None, 402, "out_of_credits"),
    (None, 500, "provider_down"),
    (None, 503, "provider_down"),
    (None, 529, "provider_down"),
    (None, 599, "provider_down"),
    (None, 600, "provider_error"),
    (None, 499, "provider_error"),
    (None, 400, "provider_error"),
    (None, 401, "provider_error"),
    (None, 404, "provider_error"),
    (None, None, "provider_error"),
    ("billing", 429, "out_of_credits"),  # the classified reason wins over the raw status
    ("auth", 503, "provider_down"),  # an unmapped reason falls through to the status
    ("RATE_LIMIT", None, "provider_error"),  # exact values only
    ("", None, "provider_error"),
)


@pytest.mark.parametrize(("reason", "status", "code"), TABLE)
def test_failure_maps_to_its_code(reason: str | None, status: int | None, code: str) -> None:
    assert code_for(ProviderFailure(reason=reason, status=status)) == code


@pytest.mark.parametrize("status", [True, False, 429.0, "429", "503", -1, 10**9])
def test_odd_status_is_the_generic_code(status: Any) -> None:
    assert code_for(ProviderFailure(status=status)) == GENERIC == "provider_error"


@pytest.mark.parametrize("reason", [42, b"rate_limit", ["billing"]])
def test_odd_reason_is_the_generic_code(reason: Any) -> None:
    assert code_for(ProviderFailure(reason=reason)) == "provider_error"


def test_closed_list_is_the_schema_enum_and_every_code_has_a_message() -> None:
    assert tuple(SCHEMA["$defs"]["providerErrorCode"]["enum"]) == CODES
    assert PROVIDER_ERROR_CODES == frozenset(CODES) == frozenset(MESSAGES)
    assert {code for _, _, code in TABLE} == frozenset(CODES)


@pytest.mark.parametrize("code", CODES)
def test_each_code_is_a_connection_scoped_error_without_seq(code: str) -> None:
    sent = json.loads(encode(provider_error_frame(code, HEADER), VALIDATOR))  # type: ignore[arg-type]
    body = {"code": code, "message": MESSAGES[code]}
    assert sent == {"v": 1, "id": HEADER[0], "type": "error", "ts": HEADER[1], "body": body}
    assert "seq" not in sent and "corr" not in sent


def test_unmapped_failure_is_sent_as_provider_error() -> None:
    failure = ProviderFailure(reason="thinking_signature", status=400)
    sent = json.loads(encode_provider_error(failure, HEADER, VALIDATOR))
    assert sent["body"] == {"code": "provider_error", "message": MESSAGES["provider_error"]}


UNKNOWN_CODES = ("quota_exceeded", "provider_errors", "rate_limit", "outbox_overflow", "", "Rate_Limited")


@pytest.mark.parametrize("code", UNKNOWN_CODES)
def test_unknown_code_is_refused_at_encode(code: str) -> None:
    with pytest.raises(EncodeRefused) as refused:
        provider_error_frame(code, HEADER)
    assert refused.value.reason == "error_code"


@pytest.mark.parametrize("code", CODES)
def test_seq_on_a_provider_code_is_refused_at_encode(code: str) -> None:
    frame = {**provider_error_frame(code, HEADER), "seq": 7}
    with pytest.raises(EncodeRefused) as refused:
        encode(frame, VALIDATOR)  # type: ignore[arg-type]
    assert refused.value.reason == "seq"


def test_seq_stays_optional_on_other_server_errors() -> None:
    frame = {
        "v": 1,
        "id": HEADER[0],
        "type": "error",
        "ts": HEADER[1],
        "seq": 7,
        "body": {"code": "outbox_overflow", "message": "outbox full"},
    }
    assert json.loads(encode(frame, VALIDATOR))["seq"] == 7  # type: ignore[arg-type]


def _planted_failure_text() -> tuple[str, str, str]:
    """A provider text holding a key-shaped token and a prompt fragment, built at run time (never committed)."""
    token = "-".join(["sk", "live", "".join(chr(ord("a") + (i * 7) % 26) for i in range(32))])
    fragment = " ".join(["please", "summarise", "my", "medical", "notes", str(len(token))])
    return token, fragment, f"429 Too Many Requests for key {token}: prompt '{fragment}' exceeded the quota"


@pytest.mark.parametrize(("reason", "status", "_code"), TABLE)
def test_provider_text_never_enters_the_frame(reason: str | None, status: int | None, _code: str) -> None:
    token, fragment, text = _planted_failure_text()
    failure = ProviderFailure(reason=reason, status=status, text=text)
    sent = encode_provider_error(failure, HEADER, VALIDATOR)
    for planted in (token, fragment, text, "Too Many Requests", "quota"):
        assert planted not in sent
    assert token not in repr(failure)  # a failure logged by repr does not carry the provider text either
    assert decode(sent, VALIDATOR)["body"]["message"] in MESSAGES.values()  # type: ignore[typeddict-item]


def test_fixed_messages_name_no_provider_and_are_short() -> None:
    for message in MESSAGES.values():
        assert message.isascii() and len(message) <= 64 and message == message.lower()
