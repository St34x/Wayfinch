# SPDX-License-Identifier: Apache-2.0
"""``voice.session`` / ``voice.token`` and the ``msg.in.stt`` block (T1.164) through the server codec: shapes and
bounds, the grant-or-refused rule, no ``seq`` and never an outbox row for the token, and the secret rule - a token
that fails any check is not echoed by the exception, its chain, the ``error`` frame or a log record.

Token values are joined at run time from low-entropy parts: no key-shaped literal sits in this file.
"""

from __future__ import annotations

import copy
import json
import logging
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator
from outbox_helpers import A, rows, store

from glasses.envelope import FrameRejected, InvalidFrame, InvalidSeq, decode, error_frame
from glasses.envelope_encode import EncodeRefused, encode
from glasses.envelope_rules import D2S_ONLY, S2D_ONLY, UNNUMBERED_S2D

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
SCHEMA = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))
MARKER = "TOKEN" + "-MARKER-" + "4f27" + "-"  # 17 characters, inside the token alphabet
ULID = "01JXYZ0123456789ABCDEFGHJK"


def fixture(name: str) -> dict[str, Any]:
    loaded: dict[str, Any] = json.loads((PROTOCOL / "fixtures" / name).read_text(encoding="utf-8"))
    return loaded


def token_frame(**grant: Any) -> dict[str, Any]:
    frame = fixture("valid/voice.token.json")
    frame["body"]["grant"].update(grant)
    return frame


def refused(frame: dict[str, Any]) -> EncodeRefused:
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, SCHEMA)  # type: ignore[arg-type]
    return caught.value


def encodes(frame: dict[str, Any]) -> bool:
    try:
        encode(frame, SCHEMA)  # type: ignore[arg-type]
    except EncodeRefused:
        return False
    return True


# ------------------------------------------------------------------------------------------------ the frame types
def test_the_two_types_are_in_the_direction_tables() -> None:
    assert "voice.token" in S2D_ONLY and "voice.token" in UNNUMBERED_S2D
    assert "voice.session" in D2S_ONLY and "voice.session" not in S2D_ONLY


@pytest.mark.parametrize("name", ["voice.session", "voice.session-follow-up", "msg.in-stt"])
def test_a_device_frame_of_the_voice_path_decodes(name: str) -> None:
    frame = fixture(f"valid/{name}.json")
    assert decode(json.dumps(frame), SCHEMA) == frame


@pytest.mark.parametrize(
    "name",
    [
        "voice.token",
        "voice.token-minimal",
        "voice.token-refused",
        "voice.token-refused-rate-limited",
        "voice.token-refused-session-used",
    ],
)
def test_the_server_encodes_each_valid_token_frame_without_seq(name: str) -> None:
    frame = fixture(f"valid/{name}.json")
    assert json.loads(encode(frame, SCHEMA)) == frame  # type: ignore[arg-type]


@pytest.mark.parametrize("name", ["voice.token", "voice.token-refused"])
def test_a_voice_token_arriving_from_the_device_is_refused_without_an_error_frame_echo(name: str) -> None:
    frame = fixture(f"valid/{name}.json")
    with pytest.raises(InvalidSeq) as caught:
        decode(json.dumps(frame), SCHEMA)
    body = error_frame(caught.value, ULID, "2026-10-03T18:00:00Z")["body"]
    assert MARKER not in json.dumps(body) and "fake" not in json.dumps(body)


def test_the_server_never_sends_a_voice_session() -> None:
    assert refused(fixture("valid/voice.session.json")).reason == "direction"


def test_a_voice_token_with_seq_cannot_be_encoded_so_no_outbox_row_can_hold_one(tmp_path: Path) -> None:
    sequenced = token_frame() | {"seq": 3}
    assert refused(sequenced).reason == "schema"
    db = store(tmp_path)
    with pytest.raises(EncodeRefused):
        db.add(A, lambda seq: encode(token_frame() | {"seq": seq}, SCHEMA))  # type: ignore[arg-type]
    assert rows(tmp_path) == []


# ------------------------------------------------------------------------------------------------ grant or refused
def test_exactly_one_of_grant_and_refused() -> None:
    both = token_frame()
    both["body"]["refused"] = {"reason": "cap_reached"}
    neither = token_frame()
    del neither["body"]["grant"]
    assert not encodes(both) and not encodes(neither)
    for reason in ("not_configured", "cap_reached", "rate_limited", "provider_error", "session_used"):
        frame = fixture("valid/voice.token-refused.json")
        frame["body"]["refused"]["reason"] = reason
        assert encodes(frame), reason


@pytest.mark.parametrize("reason", ["overloaded", "revoked", "", None, 3, ["cap_reached"], "CAP_REACHED"])
def test_a_refused_reason_outside_the_closed_list_is_refused(reason: object) -> None:
    frame = fixture("valid/voice.token-refused.json")
    frame["body"]["refused"]["reason"] = reason
    assert not encodes(frame)


@pytest.mark.parametrize("extra", [{"message": "no"}, {"retryAfterS": 5}])
def test_a_refused_object_carries_no_free_text_or_other_key(extra: dict[str, Any]) -> None:
    frame = fixture("valid/voice.token-refused.json")
    frame["body"]["refused"].update(extra)
    assert not encodes(frame)


# ------------------------------------------------------------------------------------------------ the secret
def test_the_token_bounds_are_16_to_512_characters_of_the_alphabet() -> None:
    for text in ("a" * 16, "a" * 512, "A-z_0.9~+/=:" + "b" * 8):
        assert encodes(token_frame(token=text)), text
    hostile = ["a" * 15, "a" * 513, "", "a" * 15 + " ", " " + "a" * 16, "a" * 16 + "\n", "a" * 8 + "\r\n" + "a" * 8]
    hostile += ["a" * 16 + "é", "a" * 16 + "\u2028", "a" * 16 + '"', "a" * 16 + "\\", "a" * 16 + "<", "a" * 16 + "\x00"]
    hostile += [None, 12345678901234567, ["a" * 16], {"v": "a" * 16}, True]
    for text in hostile:
        assert not encodes(token_frame(token=text)), repr(text)[:30]


@pytest.mark.parametrize("tail", ["é", " ", "\u2029", "\x85", "\n", '"', "!" * 520])
def test_a_refused_token_is_in_no_exception_text_chain_error_frame_or_log(
    tail: str, caplog: pytest.LogCaptureFixture
) -> None:
    frame = token_frame(token=MARKER + tail)
    caplog.set_level(logging.DEBUG)
    error = refused(frame)
    chain = [error, error.__cause__, error.__context__]
    shown = [repr(e) + str(e) + str(e.args) for e in chain if e is not None]
    assert error.reason == "schema" and all(MARKER not in text for text in shown)
    assert all(MARKER not in record.getMessage() for record in caplog.records)
    with pytest.raises(FrameRejected) as device_side:  # the same body from the device side: refused, still no echo
        decode(json.dumps(frame), SCHEMA)
    body = error_frame(device_side.value, ULID, "2026-10-03T18:00:00Z")["body"]
    assert MARKER not in json.dumps(body) and isinstance(device_side.value, InvalidFrame)


def test_encoding_a_good_grant_logs_nothing_with_the_token(caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.DEBUG)
    text = MARKER + "ok" * 4
    encode(token_frame(token=text), SCHEMA)  # type: ignore[arg-type]
    assert all(text not in record.getMessage() for record in caplog.records)


# ------------------------------------------------------------------------------------------------ the grant fields
@pytest.mark.parametrize(
    ("endpoint", "ok"),
    [
        ("wss://stt.example.com", True),
        ("wss://a.b/x/y_z-1.2~3", True),
        ("wss://" + "a" * 100 + "/" + "b" * 100, True),
        ("wss://" + "a" * 100 + "/" + "b" * 101, False),
        ("wss://ab", False),
        ("ws://stt.example.com", False),
        ("https://stt.example.com", False),
        ("WSS://stt.example.com", False),
        ("wss://STT.example.com", False),
        ("wss://stt.example.com:443", False),
        ("wss://user@stt.example.com", False),
        ("wss://stt.example.com@evil.example.net", False),
        ("wss://stt.example.com/a?x=1", False),
        ("wss://stt.example.com/a#f", False),
        ("wss://stt.example.com/a b", False),
        ("wss://stt.example.com\n", False),
        ("wss://stt.example.com/\n", False),
        ("wss://stt.exämple.com", False),
        ("wss://-", False),
        (" wss://stt.example.com", False),
        ("", False),
    ],
)
def test_the_endpoint_shape(endpoint: str, ok: bool) -> None:
    assert encodes(token_frame(endpoint=endpoint)) is ok


@pytest.mark.parametrize(
    ("field", "good", "bad"),
    [
        ("sessionCapS", [1, 35, 60, 18000], [0, 18001, -1, "35", 35.5, None, True]),
        ("provider", ["soniox"], ["Soniox", "other", "", None, ["soniox"]]),
        ("expiresAt", ["2026-10-03T18:01:00Z", "2028-02-29T00:00:00+01:00"], ["2027-02-29T00:00:00Z", "tomorrow", 5]),
    ],
)
def test_grant_scalars(field: str, good: list[object], bad: list[object]) -> None:
    assert all(encodes(token_frame(**{field: value})) for value in good)
    assert not any(encodes(token_frame(**{field: value})) for value in bad)


def test_a_float_spelling_of_the_cap_is_refused_by_the_codec_rule() -> None:
    assert refused(token_frame(sessionCapS=35.0)).reason == "not_integer"


def config(**changes: Any) -> dict[str, Any]:
    return token_frame()["body"]["grant"]["config"] | changes


@pytest.mark.parametrize(
    ("changes", "ok"),
    [
        ({"languageHints": []}, True),
        ({"languageHints": ["en"] * 1}, True),
        ({"languageHints": [f"a{c}" for c in "abcdefgh"]}, True),
        ({"languageHints": [f"a{c}" for c in "abcdefghi"]}, False),
        ({"languageHints": ["en", "en"]}, False),
        ({"languageHints": ["english"]}, False),
        ({"languageHints": ["en\n"]}, False),
        ({"languageHints": "en"}, False),
        ({"maxEndpointDelayMs": 500}, True),
        ({"maxEndpointDelayMs": 3000}, True),
        ({"maxEndpointDelayMs": 499}, False),
        ({"maxEndpointDelayMs": 3001}, False),
        ({"maxEndpointDelayMs": 5000}, False),
        ({"model": "m" * 64}, True),
        ({"model": "m" * 65}, False),
        ({"model": ""}, False),
        ({"model": "a b"}, False),
        ({"model": "a\n"}, False),
        ({"endpointDetection": "true"}, False),
        ({"endpointDetection": 1}, False),
        ({"languageIdentification": None}, False),
        ({"apiKey": "x"}, False),
    ],
)
def test_start_config(changes: dict[str, Any], ok: bool) -> None:
    frame = token_frame()
    frame["body"]["grant"]["config"] = config(**changes)
    assert encodes(frame) is ok


@pytest.mark.parametrize("key", ["provider", "endpoint", "token", "expiresAt", "sessionCapS", "config"])
def test_each_required_grant_key_is_required(key: str) -> None:
    frame = token_frame()
    del frame["body"]["grant"][key]
    assert not encodes(frame)


def test_a_grant_or_body_with_another_key_is_refused() -> None:
    for place in ("body", "grant"):
        frame = token_frame()
        (frame["body"] if place == "body" else frame["body"]["grant"])["refreshToken"] = "x" * 20
        assert not encodes(frame), place


# ------------------------------------------------------------------------------------------------ the request
@pytest.mark.parametrize(
    "body",
    [
        {"sessionId": ULID, "origin": "ptt", "followUp": False},
        {"sessionId": ULID, "origin": "wake"},
    ],
)
def test_a_valid_voice_session_decodes(body: dict[str, Any]) -> None:
    frame = fixture("valid/voice.session.json") | {"body": body}
    assert decode(json.dumps(frame), SCHEMA) == frame


@pytest.mark.parametrize(
    "body",
    [
        {"origin": "ptt"},
        {"sessionId": ULID},
        {"sessionId": ULID, "origin": "typed"},
        {"sessionId": ULID, "origin": "tap"},
        {"sessionId": ULID, "origin": "ptt", "followUp": "true"},
        {"sessionId": ULID, "origin": "ptt", "followUp": 1},
        {"sessionId": ULID, "origin": "ptt", "lane": "work"},
        {"sessionId": ULID.lower(), "origin": "ptt"},
        {"sessionId": ULID + "0", "origin": "ptt"},
        {"sessionId": ULID[:-1], "origin": "ptt"},
        {"sessionId": ULID + "\n", "origin": "ptt"},
        {"sessionId": "8" + ULID[1:], "origin": "ptt"},
        {"sessionId": None, "origin": "ptt"},
    ],
)
def test_a_malformed_voice_session_is_refused(body: dict[str, Any]) -> None:
    frame = fixture("valid/voice.session.json") | {"body": body}
    with pytest.raises(FrameRejected):
        decode(json.dumps(frame), SCHEMA)


def test_a_voice_session_with_seq_is_refused() -> None:
    with pytest.raises(InvalidFrame):
        decode(json.dumps(fixture("valid/voice.session.json") | {"seq": 1}), SCHEMA)


# ------------------------------------------------------------------------------------------------ msg.in.stt
def msg_in_with(stt: Any) -> str:
    frame = fixture("valid/msg.in-stt.json")
    frame["body"]["stt"] = stt
    return json.dumps(frame)


def test_msg_in_without_stt_stays_valid_and_stt_is_optional() -> None:
    assert decode(json.dumps(fixture("valid/msg.in.json")), SCHEMA)["type"] == "msg.in"


@pytest.mark.parametrize("audio_ms", [0, 1, 60000])
def test_stt_audio_ms_inside_its_bounds(audio_ms: int) -> None:
    stt = copy.deepcopy(fixture("valid/msg.in-stt.json")["body"]["stt"]) | {"audioMs": audio_ms}
    assert decode(msg_in_with(stt), SCHEMA)["type"] == "msg.in"


@pytest.mark.parametrize(
    "change",
    [
        {"audioMs": -1},
        {"audioMs": 60001},
        {"audioMs": 4.5},
        {"audioMs": "4200"},
        {"audioMs": None},
        {"audioMs": 1e3},
        {"provider": "other"},
        {"provider": "SONIOX"},
        {"provider": None},
        {"sessionId": "short"},
        {"sessionId": ULID.lower()},
        {"transcript": "x"},
        {"endpoint": "wss://stt.example.com"},
    ],
)
def test_a_malformed_stt_block_is_refused(change: dict[str, Any]) -> None:
    stt = fixture("valid/msg.in-stt.json")["body"]["stt"] | change
    with pytest.raises(FrameRejected):
        decode(msg_in_with(stt), SCHEMA)


@pytest.mark.parametrize("stt", [None, [], "soniox", 5, True, {}])
def test_a_stt_that_is_not_a_complete_object_is_refused(stt: object) -> None:
    with pytest.raises(FrameRejected):
        decode(msg_in_with(stt), SCHEMA)


@pytest.mark.parametrize("missing", ["sessionId", "provider", "audioMs"])
def test_each_stt_key_is_required(missing: str) -> None:
    stt = copy.deepcopy(fixture("valid/msg.in-stt.json")["body"]["stt"])
    del stt[missing]
    with pytest.raises(FrameRejected):
        decode(msg_in_with(stt), SCHEMA)
