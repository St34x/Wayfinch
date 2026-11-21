# SPDX-License-Identifier: Apache-2.0
"""Provider failures that are odd or hostile: any of them gets a closed code, the generic one when unknown, and the
provider's text never reaches a frame, a repr, an exception message or a chained exception.
"""

from __future__ import annotations

import itertools
import json
from decimal import Decimal
from http import HTTPStatus
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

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

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
VALIDATOR = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))
HEADER = ("01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-10-03T18:00:00Z")
# A fake credential-shaped text, joined at run time so the secret scanner does not read it as a key.
SECRET = " ".join(("sk-" + "live-0123456789abcdef", "/home/user/.ssh/private_key", "Bearer " + "eyJhbGciOi"))


class Weird:
    def __repr__(self) -> str:  # pragma: no cover - must never be called by the mapping
        raise AssertionError("repr called")

    __hash__ = None  # type: ignore[assignment]


class LooksLikeRateLimit(str):
    """A str subclass with the text of a mapped reason: still a plain mapped reason, never an unknown code."""


STATUSES: list[Any] = [
    None,
    "",
    "429",
    "503",
    b"429",
    429.0,
    503.5,
    float("nan"),
    float("inf"),
    -float("inf"),
    Decimal(429),
    [429],
    {429: 1},
    (429,),
    object(),
    Weird(),
    10**400,
    -(10**400),
    2**63,
    -429,
    0,
    1,
    99,
    100,
    199,
    399,
    499,
    600,
    999,
    True,
    False,
]
REASONS: list[Any] = [
    None,
    "",
    " ",
    "rate_limit ",
    " rate_limit",
    "RATE_LIMIT",
    "Rate_Limit",
    "rate-limit",
    "rate_limit\x00",
    "rate_limit\n",
    "rate_limіt",  # Cyrillic i
    "billing\u200b",
    "unknown",
    "auth",
    "x" * 10_000,
    0,
    1,
    True,
    42,
    4.2,
    b"rate_limit",
    bytearray(b"billing"),
    ["billing"],
    {"billing"},
    {"reason": "billing"},
    ("timeout",),
    object(),
    Weird(),
]


@pytest.mark.parametrize(
    "status", STATUSES, ids=lambda s: type(s).__name__ + ":" + repr(s)[:12] if not isinstance(s, Weird) else "Weird"
)
def test_no_odd_status_gets_a_code_outside_the_closed_list(status: Any) -> None:
    code = code_for(ProviderFailure(status=status))
    assert code in PROVIDER_ERROR_CODES
    if not (type(status) is int and (status in (429, 402) or 500 <= status <= 599)):
        assert code == GENERIC


@pytest.mark.parametrize(
    "reason", REASONS, ids=lambda r: type(r).__name__ + ":" + repr(r)[:12] if not isinstance(r, Weird) else "Weird"
)
def test_no_odd_reason_gets_a_code_outside_the_closed_list(reason: Any) -> None:
    assert code_for(ProviderFailure(reason=reason)) == GENERIC


def test_every_odd_reason_and_status_pair_falls_back_to_a_closed_code_without_raising() -> None:
    for reason, status in itertools.product(REASONS, STATUSES):
        assert code_for(ProviderFailure(reason=reason, status=status)) in PROVIDER_ERROR_CODES


@pytest.mark.parametrize(
    "status,code",
    [
        (HTTPStatus.TOO_MANY_REQUESTS, "rate_limited"),
        (HTTPStatus.PAYMENT_REQUIRED, "out_of_credits"),
        (HTTPStatus.BAD_GATEWAY, "provider_down"),
        (HTTPStatus.NOT_FOUND, GENERIC),
    ],
)
def test_an_int_enum_status_counts_as_its_number(status: Any, code: str) -> None:
    assert code_for(ProviderFailure(status=status)) == code


def test_a_str_subclass_reason_is_mapped_like_its_text() -> None:
    assert code_for(ProviderFailure(reason=LooksLikeRateLimit("rate_limit"))) == "rate_limited"
    assert code_for(ProviderFailure(reason=LooksLikeRateLimit("nonsense"))) == GENERIC


@pytest.mark.parametrize(
    "boundary,code",
    [
        (428, GENERIC),
        (429, "rate_limited"),
        (430, GENERIC),
        (401, GENERIC),
        (402, "out_of_credits"),
        (403, GENERIC),
        (499, GENERIC),
        (500, "provider_down"),
        (599, "provider_down"),
        (600, GENERIC),
    ],
)
def test_the_status_boundaries_are_exact(boundary: int, code: str) -> None:
    assert code_for(ProviderFailure(status=boundary)) == code


@pytest.mark.parametrize(
    "text",
    [
        SECRET,
        SECRET * 100_000,
        b"\x00\xff" + SECRET.encode(),
        "\ud800" + SECRET,
        "\x00" * 10,
        "\n" * 600,
        "é" * 5_000,
        "",
        None,
        7,
        [SECRET],
        {"text": SECRET},
    ],
    ids=["plain", "huge", "bytes", "surrogate", "nul", "newlines", "multibyte", "empty", "none", "int", "list", "dict"],
)
def test_the_provider_text_never_enters_the_frame_whatever_its_size_or_type(text: Any) -> None:
    failure = ProviderFailure(reason="rate_limit", status=429, text=text)
    wire = encode_provider_error(failure, HEADER, VALIDATOR)  # type: ignore[arg-type]
    body = json.loads(wire)["body"]
    assert body == {"code": "rate_limited", "message": MESSAGES["rate_limited"]}
    assert len(wire.encode()) < 300
    assert "sk-live" not in wire and "ssh" not in wire and "Bearer" not in wire


@pytest.mark.parametrize(
    "text",
    [SECRET, SECRET * 1000, b"Bearer " + SECRET.encode(), ["Bearer", SECRET]],
    ids=["plain", "huge", "bytes", "list"],
)
def test_the_provider_text_is_not_in_the_repr_the_str_or_the_format_of_the_failure(text: Any) -> None:
    failure = ProviderFailure(reason="server_error", status=500, text=text)
    for shown in (repr(failure), str(failure), f"{failure}", format(failure, "")):
        assert "sk-live" not in shown and "Bearer" not in shown and "ssh" not in shown
    assert "server_error" in repr(failure)


def test_the_frame_has_only_a_code_and_a_fixed_message_and_no_corr_or_seq() -> None:
    for code in sorted(PROVIDER_ERROR_CODES):
        built = provider_error_frame(code, HEADER)
        assert set(built) == {"v", "id", "type", "ts", "body"}
        assert built["body"] == {"code": code, "message": MESSAGES[code]}
        assert len(MESSAGES[code].encode()) <= 500
        wire = json.loads(encode(built, VALIDATOR))  # type: ignore[arg-type]
        assert "seq" not in wire and "corr" not in wire["body"] and "corr" not in wire


@pytest.mark.parametrize(
    "code",
    [
        "",
        "rate_limit",
        "RATE_LIMITED",
        "rate_limited ",
        " rate_limited",
        "rate_limited\n",
        "rate_limіted",
        "ok",
        "provider_error\x00",
        SECRET,
    ],
)
def test_a_code_outside_the_list_is_refused_and_never_quoted(code: str) -> None:
    with pytest.raises(EncodeRefused) as caught:
        provider_error_frame(code, HEADER)
    assert caught.value.reason == "error_code"
    assert SECRET not in str(caught.value) and SECRET not in repr(caught.value)
    assert caught.value.__cause__ is None and caught.value.__context__ is None


@pytest.mark.parametrize("code", sorted(PROVIDER_ERROR_CODES))
@pytest.mark.parametrize("seq", [1, 2, 2**53 - 1])
def test_a_numbered_provider_error_is_refused_whatever_the_seq(code: str, seq: int) -> None:
    frame = {**provider_error_frame(code, HEADER), "seq": seq}
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, VALIDATOR)  # type: ignore[arg-type]
    assert caught.value.reason == "seq"


@pytest.mark.parametrize("code", sorted(PROVIDER_ERROR_CODES))
@pytest.mark.parametrize("seq", [0, -1, 2**53, None, "1", 1.5])
def test_a_provider_error_with_an_invalid_seq_is_refused_too(code: str, seq: Any) -> None:
    frame = {**provider_error_frame(code, HEADER), "seq": seq}
    with pytest.raises(EncodeRefused):
        encode(frame, VALIDATOR)  # type: ignore[arg-type]


def test_a_failure_with_nothing_set_is_the_generic_error_frame() -> None:
    body = json.loads(encode_provider_error(ProviderFailure(), HEADER, VALIDATOR))["body"]  # type: ignore[arg-type]
    assert body == {"code": GENERIC, "message": MESSAGES[GENERIC]}
