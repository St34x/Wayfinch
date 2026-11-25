# SPDX-License-Identifier: Apache-2.0
"""The server codec on the attachment fields of protocol level 4 (protocol/README.md, "Attachments").

`msg.in.attachments` (D→S) carries 1-32 unique `{fileId}`; a `msg.in` with an empty text and no attachments stays
refused. `msg.out.file` (S→D) carries a server-sanitised name the codec refuses with a path separator, a control or
bidi character or over 255 UTF-8 bytes, and a `type/subtype` MIME. `file` on a device frame and an S→D `msg.in` are
refused by the schema and the direction rule. `welcome.limits.maxUpload` is a non-negative integer.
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


def _fixture(name: str, kind: str = "valid") -> dict[str, Any]:
    frame: dict[str, Any] = json.loads((PROTOCOL / "fixtures" / kind / name).read_text(encoding="utf-8"))
    return frame


@pytest.mark.parametrize(
    "name", ["msg.in-attachments.json", "msg.in-attachments-empty-text.json", "msg.in-attachments-32.json"]
)
def test_the_server_decodes_a_msg_in_with_attachments(name: str) -> None:
    frame = _fixture(name)
    assert decode(json.dumps(frame), VALIDATOR) == frame


def test_an_empty_text_without_attachments_is_still_refused() -> None:
    frame = _fixture("msg.in-empty-text-no-attachments.json", "invalid")
    with pytest.raises(InvalidFrame):
        decode(json.dumps(frame), VALIDATOR)


@pytest.mark.parametrize(
    "name",
    [
        "msg.in-attachments-bad-id.json",
        "msg.in-attachments-extra-key.json",
        "msg.in-attachments-33.json",
        "msg.in-attachments-empty-list.json",
        "msg.in-attachments-duplicate.json",
        "msg.in-with-file.json",
    ],
)
def test_attachments_off_the_shape_and_a_file_on_a_device_frame_are_invalid_frames(name: str) -> None:
    with pytest.raises(InvalidFrame):
        decode(json.dumps(_fixture(name, "invalid")), VALIDATOR)


@pytest.mark.parametrize("name", ["msg.out-file.json", "msg.out-file-image.json"])
def test_the_server_encodes_a_file_answer_with_seq(name: str) -> None:
    frame = _fixture(name)
    assert "msg.out" in S2D_ONLY and "msg.out" not in UNNUMBERED_S2D and "seq" in frame
    assert json.loads(encode(frame, VALIDATOR)) == frame


@pytest.mark.parametrize(
    "name",
    [
        "../../shared_prefs/x.xml",
        "a\\b.pdf",
        "a\u0000b.pdf",
        "report\n.pdf",
        "report\u202efdp.exe",
        "a\u200fb",
        "",
        "a" * 256,
    ],
)
def test_a_file_name_off_the_pattern_is_not_encoded(name: str) -> None:
    frame = _fixture("msg.out-file.json")
    frame["body"]["file"]["name"] = name
    with pytest.raises(EncodeRefused):
        encode(frame, VALIDATOR)


def test_a_file_name_over_255_utf8_bytes_is_not_encoded_and_255_bytes_is() -> None:
    over = _fixture("s2d-msg-out-file-name-256b-cyrillic.json", "codec-invalid")
    assert violation(over, from_device=False) is Violation.TOO_MANY_BYTES
    with pytest.raises(EncodeRefused):
        encode(over, VALIDATOR)
    at = _fixture("s2d-msg-out-file-name-255b-cyrillic.json", "codec-valid")
    assert json.loads(encode(at, VALIDATOR)) == at


def test_a_file_expiry_on_feb_29_of_a_common_year_is_not_encoded() -> None:
    frame = _fixture("s2d-msg-out-file-expires-2027-02-29.json", "codec-invalid")
    assert violation(frame, from_device=False) is Violation.FEB_29


@pytest.mark.parametrize("mime", ["applicationpdf", "text/plain; charset=utf-8", "*/*", "image/png\n"])
def test_a_mime_off_the_type_subtype_pattern_is_not_encoded(mime: str) -> None:
    frame = _fixture("msg.out-file.json")
    frame["body"]["file"]["mime"] = mime
    with pytest.raises(EncodeRefused):
        encode(frame, VALIDATOR)


@pytest.mark.parametrize("with_seq", [False, True])
def test_a_file_answer_from_the_device_is_refused(with_seq: bool) -> None:
    frame = _fixture("msg.out-file.json")
    if not with_seq:
        del frame["seq"]
    with pytest.raises((InvalidFrame, InvalidSeq)):
        decode(json.dumps(frame), VALIDATOR)


def test_the_server_never_sends_a_msg_in() -> None:
    frame = _fixture("msg.in-attachments.json")
    assert "msg.in" in D2S_ONLY
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, VALIDATOR)
    assert caught.value.reason == "direction"


def test_a_canary_file_name_is_not_echoed_in_the_refusal() -> None:
    frame = _fixture("msg.out-file.json")
    frame["body"]["file"]["name"] = "secret-plan-7f3/" + "x.pdf"
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, VALIDATOR)
    assert "secret-plan-7f3" not in str(caught.value) and "secret-plan-7f3" not in repr(caught.value)


@pytest.mark.parametrize("name", ["welcome-max-upload.json", "welcome-max-upload-zero.json"])
def test_the_server_encodes_a_welcome_with_max_upload(name: str) -> None:
    frame = _fixture(name)
    assert json.loads(encode(frame, VALIDATOR)) == frame


def test_a_negative_max_upload_is_not_encoded() -> None:
    with pytest.raises(EncodeRefused):
        encode(_fixture("welcome-max-upload-negative.json", "invalid"), VALIDATOR)


def test_the_attachment_unknown_error_encodes_connection_scoped_with_corr() -> None:
    frame = _fixture("error-attachment-unknown.json")
    assert "seq" not in frame and frame["corr"] and frame["body"]["code"] == "attachment_unknown"
    assert json.loads(encode(frame, VALIDATOR)) == frame
