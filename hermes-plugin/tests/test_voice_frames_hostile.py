# SPDX-License-Identifier: Apache-2.0
"""Hostile inputs for the voice-token frames (T1.164) through the server codec: wrong directions, a token that is
oversize or malformed, wrong types in the ``stt`` block, an unknown provider, an out-of-range ``audioMs``, duplicate
keys, replay. Every refusal must be a fixed reason; the token value appears in no exception text, traceback, error
frame, log record or captured output.

Token values are joined at run time from low-entropy parts: no key-shaped literal sits in this file.
"""

from __future__ import annotations

import copy
import json
import logging
import traceback
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses.envelope import FrameRejected, InvalidFrame, InvalidSeq, decode, error_frame
from glasses.envelope_encode import EncodeRefused, encode

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
SCHEMA = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))
CANARY = "QA" + "PROBE-" + "7c1e" + "-"  # 11 characters, inside the token alphabet
ULID = "01JXYZ0123456789ABCDEFGHJK"


def fixture(name: str) -> dict[str, Any]:
    loaded: dict[str, Any] = json.loads((PROTOCOL / "fixtures" / name).read_text(encoding="utf-8"))
    return loaded


def grant_frame(**changes: Any) -> dict[str, Any]:
    frame = fixture("valid/voice.token.json")
    frame["body"]["grant"]["token"] = CANARY + "abcde"
    frame["body"]["grant"].update(changes)
    return frame


def msg_in(stt: Any = ..., **body: Any) -> dict[str, Any]:
    frame = fixture("valid/msg.in-stt.json")
    if stt is not ...:
        frame["body"]["stt"] = stt
    frame["body"].update(body)
    return frame


def everything_shown(error: BaseException) -> str:
    """Every text an operator could see for ``error``: str, repr, args, traceback, attributes, the whole chain."""
    seen: list[str] = []
    todo: list[BaseException | None] = [error]
    while todo:
        item = todo.pop()
        if item is None:
            continue
        seen += [str(item), repr(item), str(item.args), "".join(traceback.format_exception(item)), str(vars(item))]
        todo += [item.__cause__, item.__context__]
    return "\n".join(seen)


def device_refusal(raw: str) -> FrameRejected:
    with pytest.raises(FrameRejected) as caught:
        decode(raw, SCHEMA)
    return caught.value


def server_refusal(frame: dict[str, Any]) -> EncodeRefused:
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, SCHEMA)  # type: ignore[arg-type]
    return caught.value


def clean(error: BaseException) -> None:
    assert CANARY not in everything_shown(error)
    assert error.__cause__ is None


# ------------------------------------------------------------------------------------------------ directions
def test_a_voice_token_sent_by_the_device_is_refused_for_every_shape_and_names_no_value(
    caplog: pytest.LogCaptureFixture, capfd: pytest.CaptureFixture[str]
) -> None:
    caplog.set_level(logging.DEBUG)
    sequenced = grant_frame() | {"seq": 4}
    refused_only = fixture("valid/voice.token-refused.json")
    for frame, kind in ((grant_frame(), InvalidSeq), (sequenced, InvalidFrame), (refused_only, InvalidSeq)):
        error = device_refusal(json.dumps(frame))
        assert isinstance(error, kind), (kind, type(error))
        clean(error)
        body = error_frame(error, ULID, "2026-10-03T18:00:00Z")["body"]
        assert CANARY not in json.dumps(body)
    assert all(CANARY not in record.getMessage() for record in caplog.records)
    out, err = capfd.readouterr()
    assert CANARY not in out + err


def test_a_voice_session_is_never_encodable_by_the_server() -> None:
    for name in ("valid/voice.session.json", "valid/voice.session-follow-up.json"):
        assert server_refusal(fixture(name)).reason == "direction"


def test_a_voice_session_decodes_only_without_seq_and_only_from_a_complete_body() -> None:
    assert decode(json.dumps(fixture("valid/voice.session.json")), SCHEMA)["type"] == "voice.session"
    for extra in ({"seq": 1}, {"corr": "not-a-ulid"}):
        assert isinstance(device_refusal(json.dumps(fixture("valid/voice.session.json") | extra)), FrameRejected)


# ------------------------------------------------------------------------------------------------ the token
@pytest.mark.parametrize("size", [0, 1, 15, 513, 600, 40_000, 70_000])
def test_a_wrong_sized_token_is_refused_from_both_sides_without_a_trace(size: int) -> None:
    value = (CANARY * 8000)[:size]
    frame = grant_frame(token=value)
    clean(server_refusal(frame))
    clean(device_refusal(json.dumps(frame)))
    clean(device_refusal(json.dumps(frame | {"type": "msg.in"})))  # the grant under another type: still no echo


@pytest.mark.parametrize(
    "value",
    [
        None,
        True,
        0,
        1.5,
        [CANARY],
        {"v": CANARY},
        CANARY + "\u0000abcd",
        CANARY + "\u00e9abcd",
        CANARY + "\uff21abcd",  # full-width letter
        CANARY + "\u202eabcd",  # bidi override
        CANARY + "\ud83d\ude00",
        " " + CANARY + "abcde",
        CANARY + "ab cd",
        CANARY + "ab\tcd",
        CANARY + "ab\x7fcd",
    ],
)
def test_a_token_with_foreign_characters_or_types_leaves_no_trace(value: Any) -> None:
    frame = grant_frame(token=value)
    clean(server_refusal(frame))
    raw = json.dumps(frame)
    clean(device_refusal(raw))
    clean(device_refusal(json.dumps(frame, ensure_ascii=False)))


def test_duplicate_token_keys_and_broken_json_around_a_token_leave_no_trace() -> None:
    good = json.dumps(grant_frame())
    dup = good.replace('"token": ', '"token": "dupdupdupdupdupdup", "token": ', 1)
    broken = [dup, good[:-1], good + "x", good.replace('"sessionCapS": 35', '"sessionCapS": 35,'), "\ufeff" + good]
    broken += [good.replace("}", "}}", 1), good.replace('"grant"', "\x00"), good.replace(CANARY, "\\ud800" + CANARY)]
    for raw in broken:
        clean(device_refusal(raw))


def test_a_token_in_an_unrelated_field_is_not_echoed_either() -> None:
    frame = grant_frame()
    frame["body"]["grant"]["config"]["model"] = CANARY + " bad model"
    frame["body"]["sessionId"] = CANARY
    frame["body"]["grant"]["endpoint"] = "wss://" + CANARY
    clean(server_refusal(frame))
    clean(device_refusal(json.dumps(frame)))


def test_a_replayed_token_frame_encodes_identically_and_carries_no_seq() -> None:
    frame = grant_frame()
    first, second = encode(frame, SCHEMA), encode(copy.deepcopy(frame), SCHEMA)  # type: ignore[arg-type]
    assert first == second and '"seq"' not in first  # the codec holds no state: single use is the minter's rule


@pytest.mark.parametrize("expires_at", ["9999-12-31T23:59:59Z", "1970-01-01T00:00:00Z", "2026-10-03T17:00:00Z"])
def test_the_codec_checks_the_shape_of_expires_at_not_its_lifetime(expires_at: str) -> None:
    # documented gap: a far-future or past expiry passes the codec; the TTL is the minter's and the phone client's rule
    assert encode(grant_frame(expiresAt=expires_at), SCHEMA)  # type: ignore[arg-type]


@pytest.mark.parametrize("host", ["wss://localhost/x", "wss://127.0.0.1", "wss://169.254.169.254/latest", "wss://a..b"])
def test_the_codec_checks_the_shape_of_the_endpoint_not_the_host_allowlist(host: str) -> None:
    # documented in the schema: only a shape bound; the phone connects only to a host its module declares
    assert encode(grant_frame(endpoint=host), SCHEMA)  # type: ignore[arg-type]


# ------------------------------------------------------------------------------------------------ provider, caps
@pytest.mark.parametrize(
    "provider", ["Soniox", "SONIOX", "soniox ", " soniox", "soniox\n", "soniox\u200b", "", "x", None]
)
def test_an_unknown_provider_string_is_refused_in_the_grant_and_the_stt_block(provider: Any) -> None:
    clean(server_refusal(grant_frame(provider=provider)))
    clean(device_refusal(json.dumps(msg_in({"sessionId": ULID, "provider": provider, "audioMs": 5}))))
    stt = {"sessionId": ULID, "provider": provider, "audioMs": 5}
    assert isinstance(device_refusal(json.dumps(msg_in(stt))), InvalidFrame)


@pytest.mark.parametrize("cap", [0, -1, 18001, 35.5, "35", True, None, 10**30])
def test_a_session_cap_outside_1_to_18000_is_refused(cap: Any) -> None:
    assert server_refusal(grant_frame(sessionCapS=cap)).reason in {"schema", "not_json"}


@pytest.mark.parametrize("literal", ["35.0", "3.5e1"])
def test_a_float_spelling_of_an_integer_cap_is_refused_from_the_device_side_text(literal: str) -> None:
    raw = json.dumps(grant_frame()).replace('"sessionCapS": 35', '"sessionCapS": ' + literal)
    assert isinstance(device_refusal(raw), FrameRejected)


# ------------------------------------------------------------------------------------------------ the stt block
@pytest.mark.parametrize(
    "audio_ms", [-1, -(10**18), 60_001, 10**9, 2**63, 10**30, 1.5, "4200", True, None, [1], {"a": 1}]
)
def test_audio_ms_outside_0_to_60000_or_not_an_integer_is_refused(audio_ms: Any) -> None:
    stt = {"sessionId": ULID, "provider": "soniox", "audioMs": audio_ms}
    assert isinstance(device_refusal(json.dumps(msg_in(stt))), InvalidFrame)


@pytest.mark.parametrize("literal", ["4200.0", "4.2e3", "1e0", "-0.0", "1E3"])
def test_audio_ms_with_a_float_literal_is_refused_after_the_schema(literal: str) -> None:
    raw = json.dumps(msg_in()).replace('"audioMs": 4200', '"audioMs": ' + literal)
    assert '"audioMs": ' + literal in raw
    assert isinstance(device_refusal(raw), FrameRejected)


@pytest.mark.parametrize("literal", ["1e999", "-1e999", "NaN", "Infinity", "-Infinity", "99999999999999999999999999"])
def test_audio_ms_with_an_unrepresentable_literal_is_refused(literal: str) -> None:
    raw = json.dumps(msg_in()).replace('"audioMs": 4200', '"audioMs": ' + literal)
    assert isinstance(device_refusal(raw), FrameRejected)


@pytest.mark.parametrize(
    "stt",
    [
        None,
        [],
        "soniox",
        0,
        True,
        {},
        {"sessionId": ULID, "provider": "soniox"},
        {"sessionId": ULID, "provider": "soniox", "audioMs": 1, "partials": ["hi"]},
        {"sessionId": ULID, "provider": "soniox", "audioMs": 1, "audio": "AAAA"},
        {"sessionId": ULID, "provider": "soniox", "audioMs": 1, "stt": {}},
        {"sessionId": ULID.lower(), "provider": "soniox", "audioMs": 1},
        {"sessionId": ULID + "0", "provider": "soniox", "audioMs": 1},
        {"sessionId": 123, "provider": "soniox", "audioMs": 1},
        {"sessionId": None, "provider": "soniox", "audioMs": 1},
        {"SessionId": ULID, "provider": "soniox", "audioMs": 1},
        {"sessionId": ULID, "provider": "soniox", "audioMs": 1, "token": CANARY + "abcde"},
    ],
)
def test_a_malformed_or_extended_stt_block_is_refused(stt: Any) -> None:
    error = device_refusal(json.dumps(msg_in(stt)))
    assert isinstance(error, InvalidFrame)
    clean(error)


def test_an_stt_block_without_text_or_with_empty_text_is_refused() -> None:
    no_text = msg_in()
    del no_text["body"]["text"]
    assert isinstance(device_refusal(json.dumps(no_text)), InvalidFrame)
    assert isinstance(device_refusal(json.dumps(msg_in(text=""))), InvalidFrame)
    only_stt = msg_in()
    only_stt["body"] = {"stt": only_stt["body"]["stt"]}
    assert isinstance(device_refusal(json.dumps(only_stt)), InvalidFrame)


def test_an_stt_block_cannot_ride_on_another_frame_type() -> None:
    for name in ("valid/voice.session.json", "valid/ping.json", "valid/hello.json"):
        frame = fixture(name)
        frame["body"]["stt"] = msg_in()["body"]["stt"]
        assert isinstance(device_refusal(json.dumps(frame)), InvalidFrame), name


@pytest.mark.parametrize("follow_up", ["true", 1, 0, None, [], {}])
def test_a_follow_up_flag_that_is_not_a_boolean_is_refused(follow_up: Any) -> None:
    frame = fixture("valid/voice.session-follow-up.json")
    frame["body"]["followUp"] = follow_up
    assert isinstance(device_refusal(json.dumps(frame)), InvalidFrame)
