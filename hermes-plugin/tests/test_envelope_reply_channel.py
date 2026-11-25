# SPDX-License-Identifier: Apache-2.0
"""The server codec on the reply-channel frames of protocol level 3 (protocol/README.md, "Reply channel").

`reply.channel` is S→D only and ephemeral: the server encodes it without `seq` and refuses it with one, and a
`reply.channel` arriving from the device is refused by the direction rule. `reply.channel.set` is D→S only: the server
decodes it and refuses to send one. A set carrying any field beside `platform` is `invalid_frame`.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses.envelope import InvalidFrame, InvalidSeq, decode
from glasses.envelope_encode import EncodeRefused, encode
from glasses.envelope_rules import D2S_ONLY, S2D_ONLY, UNNUMBERED_S2D, Violation, violation

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
VALIDATOR = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))


def _fixture(name: str) -> dict[str, Any]:
    frame: dict[str, Any] = json.loads((PROTOCOL / "fixtures/valid" / name).read_text(encoding="utf-8"))
    return frame


def test_reply_channel_is_server_only_and_unnumbered_and_the_set_is_device_only() -> None:
    assert "reply.channel" in S2D_ONLY and "reply.channel" in UNNUMBERED_S2D
    assert "reply.channel" not in S2D_ONLY - UNNUMBERED_S2D  # never a numbered (outboxed) type
    assert "reply.channel.set" in D2S_ONLY and "reply.channel.set" not in S2D_ONLY


def test_the_server_encodes_a_reply_channel_without_seq_and_refuses_one_with_seq() -> None:
    frame = _fixture("reply.channel.json")
    assert json.loads(encode(frame, VALIDATOR)) == frame
    frame["seq"] = 3
    assert violation(frame, from_device=False) is Violation.SEQ
    with pytest.raises(EncodeRefused):
        encode(frame, VALIDATOR)


@pytest.mark.parametrize("with_seq", [False, True])
def test_a_reply_channel_from_the_device_is_refused_with_or_without_seq(with_seq: bool) -> None:
    frame = _fixture("reply.channel.json")
    if with_seq:
        frame["seq"] = 1
    expected = InvalidFrame if with_seq else InvalidSeq  # with seq: the schema; without: the direction rule
    with pytest.raises(expected):
        decode(json.dumps(frame), VALIDATOR)


@pytest.mark.parametrize("name", ["reply.channel.set.json", "reply.channel.set-glasses.json"])
def test_the_server_decodes_a_set_and_refuses_to_send_one(name: str) -> None:
    frame = _fixture(name)
    assert decode(json.dumps(frame), VALIDATOR) == frame
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, VALIDATOR)
    assert caught.value.reason == "direction"


@pytest.mark.parametrize("extra", ["chatId", "chat_id", "profile", "userId", "homeChannel", "channel"])
def test_a_set_with_a_field_beside_platform_is_an_invalid_frame(extra: str) -> None:
    frame = _fixture("reply.channel.set.json")
    frame["body"][extra] = "990011223344"
    with pytest.raises(InvalidFrame):
        decode(json.dumps(frame), VALIDATOR)


def test_a_set_with_seq_is_refused() -> None:
    frame = _fixture("reply.channel.set.json")
    frame["seq"] = 1
    with pytest.raises((InvalidFrame, InvalidSeq)):
        decode(json.dumps(frame), VALIDATOR)


def test_the_refusal_error_encodes_connection_scoped_with_corr() -> None:
    frame = _fixture("error-reply-channel-unavailable.json")
    assert "seq" not in frame and frame["corr"] and frame["body"]["code"] == "reply_channel_unavailable"
    assert json.loads(encode(frame, VALIDATOR)) == frame


def test_a_reply_channel_with_a_bidi_label_is_not_encoded() -> None:
    frame = _fixture("reply.channel.json")
    frame["body"]["channels"][0]["label"] = "Tele\u200fgram"
    with pytest.raises(EncodeRefused):
        encode(frame, VALIDATOR)
