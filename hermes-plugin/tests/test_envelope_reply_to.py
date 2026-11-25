# SPDX-License-Identifier: Apache-2.0
"""The server codec on the reply fields of protocol level 5 (protocol/README.md, "Reply to a message"):
`msg.in.replyTo` within its shape and byte limits decodes; a quote over 2048 UTF-8 bytes or a file name over 255 is
`field_too_long`; a shape fault is `invalid_frame`; `welcome.limits.maxQuoteChars` 0-2048 encodes."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses.envelope import FieldTooLong, InvalidFrame, decode
from glasses.envelope_encode import EncodeRefused, encode

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
VALIDATOR = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))


def _fixture(name: str, kind: str = "valid") -> dict[str, Any]:
    frame: dict[str, Any] = json.loads((PROTOCOL / "fixtures" / kind / name).read_text(encoding="utf-8"))
    return frame


@pytest.mark.parametrize(
    ("name", "kind"),
    [
        ("msg.in-reply-to-text.json", "valid"),
        ("msg.in-reply-to-file.json", "valid"),
        ("msg.in-reply-to-last-part.json", "valid"),
        ("msg.in-reply-to-markup.json", "valid"),
        ("d2s-msg-in-reply-text-2048b-cyrillic.json", "codec-valid"),
        ("d2s-msg-in-reply-file-name-255b-cyrillic.json", "codec-valid"),
    ],
)
def test_the_server_decodes_a_msg_in_with_a_reply(name: str, kind: str) -> None:
    frame = _fixture(name, kind)
    assert decode(json.dumps(frame, ensure_ascii=False), VALIDATOR) == frame


@pytest.mark.parametrize(
    "name", ["d2s-msg-in-reply-text-2050b-cyrillic.json", "d2s-msg-in-reply-file-name-256b-cyrillic.json"]
)
def test_a_quote_or_quoted_file_name_over_its_byte_limit_is_field_too_long(name: str) -> None:
    with pytest.raises(FieldTooLong):
        decode(json.dumps(_fixture(name, "codec-invalid"), ensure_ascii=False), VALIDATOR)


@pytest.mark.parametrize(
    "name",
    [
        "msg.in-reply-to-extra-key.json",
        "msg.in-reply-to-text-with-file.json",
        "msg.in-reply-to-file-without-file.json",
        "msg.in-reply-to-on-open-part.json",
        "msg.in-reply-to-author-unknown.json",
        "msg.in-reply-to-bad-id.json",
        "msg.in-reply-to-file-name-slash.json",
    ],
)
def test_a_reply_off_its_shape_is_an_invalid_frame(name: str) -> None:
    with pytest.raises(InvalidFrame):
        decode(json.dumps(_fixture(name, "invalid")), VALIDATOR)


@pytest.mark.parametrize("name", ["welcome-max-quote-chars.json", "welcome-max-quote-chars-zero.json"])
def test_the_server_encodes_a_welcome_with_max_quote_chars(name: str) -> None:
    frame = _fixture(name)
    assert json.loads(encode(frame, VALIDATOR)) == frame


def test_a_max_quote_chars_over_its_bound_is_not_encoded() -> None:
    with pytest.raises(EncodeRefused):
        encode(_fixture("welcome-max-quote-chars-over.json", "invalid"), VALIDATOR)
