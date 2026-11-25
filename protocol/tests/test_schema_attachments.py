# SPDX-License-Identifier: Apache-2.0
"""The attachment fields of protocol level 4 and the HTTP `POST /files/` answer.

`welcome.limits.maxUpload` (bytes, 0 = no cap of the server's own), `msg.in.attachments[]` (1-32 unique `{fileId}`;
`text` may be empty only with them) and `msg.out.file{fileId, name, size, mime, kind, expiresAt}` (a server-written
display name without `/`, `\\`, control or bidi characters; a `type/subtype` MIME). The bytes travel over HTTP
`/files/`, never in a frame, so no field carries a URL. The valid base frames come from the golden fixtures.
"""

import copy
import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator
from referencing import Registry, Resource

PROTO = Path(__file__).resolve().parent.parent
SCHEMA = json.loads((PROTO / "envelope.schema.json").read_text(encoding="utf-8"))
V = Draft202012Validator(SCHEMA)
ANSWER_SCHEMA = json.loads((PROTO / "files-upload-answer.schema.json").read_text(encoding="utf-8"))
ANSWER = Draft202012Validator(
    ANSWER_SCHEMA, registry=Registry().with_resource(SCHEMA["$id"], Resource.from_contents(SCHEMA))
)
HTTP = PROTO / "http-fixtures"
ULID_A = "01JABCDEFGHJKMNPQRSTVWXYZ1"
ULID_B = "01JABCDEFGHJKMNPQRSTVWXYZ2"


def _fixture(name):
    return json.loads((PROTO / "fixtures" / "valid" / name).read_text(encoding="utf-8"))


def _file_frame(**file):
    frame = _fixture("msg.out-file.json")
    frame["body"]["file"].update(file)
    return frame


def _msg_in(text, attachments):
    frame = _fixture("msg.in-attachments.json")
    frame["body"]["text"] = text
    if attachments is None:
        del frame["body"]["attachments"]
    else:
        frame["body"]["attachments"] = attachments
    return frame


def _ids(count):
    return [{"fileId": f"01JABCDEFGHJKMNPQRSTV{n:05d}"} for n in range(count)]


def test_the_valid_attachment_fixtures_pass():
    for name in (
        "welcome-max-upload.json",
        "welcome-max-upload-zero.json",
        "msg.in-attachments.json",
        "msg.in-attachments-empty-text.json",
        "msg.in-attachments-32.json",
        "msg.out-file.json",
        "msg.out-file-image.json",
        "error-attachment-unknown.json",
    ):
        assert V.is_valid(_fixture(name)), name


def test_an_empty_text_needs_attachments():
    assert not V.is_valid(_msg_in("", None))
    assert V.is_valid(_msg_in("", [{"fileId": ULID_A}]))
    assert V.is_valid(_msg_in("look", None))


@pytest.mark.parametrize(
    "attachments",
    [
        [{"fileId": ULID_A}, {"fileId": "not-a-ulid"}],
        [{"fileId": ULID_A.lower()}],
        [{"fileId": ULID_A + "\n"}],
        [{"fileId": ULID_A, "name": "report.pdf"}],
        [{"fileId": ULID_A, "url": "https://example.com/x"}],
        [{}],
        [ULID_A],
        [{"fileId": ULID_A}, {"fileId": ULID_A}],
        [],
        {"fileId": ULID_A},
    ],
)
def test_attachments_off_the_shape_are_invalid(attachments):
    assert not V.is_valid(_msg_in("look", attachments))


def test_thirty_three_attachments_are_invalid_and_thirty_two_valid():
    assert V.is_valid(_msg_in("", _ids(32)))
    assert not V.is_valid(_msg_in("", _ids(33)))


@pytest.mark.parametrize(
    "name",
    [
        "a/b.pdf",
        "../../shared_prefs/x.xml",
        "/etc/passwd",
        "a\\b.pdf",
        "a\u0000b.pdf",
        "a\u0007b",
        "line\nbreak",
        "trail\n",
        "a\rb",
        "a\u0085b",
        "a\u2028b",
        "a\u2029b",
        "a\u009fb",
        "a\u007fb",
        "report\u202efdp.exe",
        "a\u202ab",
        "a\u2066b",
        "a\u2069b",
        "a\u061cb",
        "a\u200eb",
        "a\u200fb",
        "",
        "a" * 256,
    ],
)
def test_a_file_name_with_a_path_separator_control_or_bidi_character_or_over_255_is_invalid(name):
    assert not V.is_valid(_file_frame(name=name))


@pytest.mark.parametrize(
    "name", ["report.pdf", "a" * 255, "Фото 2026-10-03.jpg", "résumé (final).docx", ".hidden", "x\u200by", "😀.png"]
)
def test_a_one_line_file_name_of_up_to_255_characters_is_valid(name):
    assert V.is_valid(_file_frame(name=name))


@pytest.mark.parametrize(
    "mime",
    [
        "applicationpdf",
        "",
        "/pdf",
        "application/",
        "text/plain; charset=utf-8",
        "image/png\n",
        "image /png",
        "a" * 128 + "/" + "b" * 127,
        "*/*",
        "text/*",
        "application/pdf\u202e",
    ],
)
def test_a_mime_off_the_type_subtype_pattern_or_over_255_is_invalid(mime):
    assert not V.is_valid(_file_frame(mime=mime))


@pytest.mark.parametrize(
    "mime",
    [
        "application/pdf",
        "image/png",
        "application/vnd.android.package-archive",
        "application/octet-stream",
        "a" * 127 + "/" + "b" * 127,
    ],
)
def test_a_type_subtype_mime_is_valid(mime):
    assert V.is_valid(_file_frame(mime=mime))


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("kind", "executable"),
        ("kind", "IMAGE"),
        ("size", -1),
        ("size", 2**53),
        ("size", "3"),
        ("size", 1.5),
        ("fileId", "report.pdf"),
        ("expiresAt", "tomorrow"),
    ],
)
def test_a_file_field_off_its_bound_is_invalid(key, value):
    assert not V.is_valid(_file_frame(**{key: value}))


@pytest.mark.parametrize("extra", ["url", "path", "host", "sha256", "thumbnail"])
def test_a_file_object_with_any_other_key_is_invalid(extra):
    frame = _file_frame()
    frame["body"]["file"][extra] = "x"
    assert not V.is_valid(frame)


@pytest.mark.parametrize("missing", ["fileId", "name", "size", "mime", "kind", "expiresAt"])
def test_a_file_object_without_one_of_its_six_fields_is_invalid(missing):
    frame = _file_frame()
    del frame["body"]["file"][missing]
    assert not V.is_valid(frame)


def test_a_file_on_a_device_frame_is_invalid():
    frame = _msg_in("look", None)
    frame["body"]["file"] = copy.deepcopy(_fixture("msg.out-file.json")["body"]["file"])
    assert not V.is_valid(frame)


@pytest.mark.parametrize("value", [-1, 2**53, "1", 1.5, None])
def test_max_upload_off_its_bound_is_invalid(value):
    frame = _fixture("welcome-max-upload.json")
    frame["body"]["limits"]["maxUpload"] = value
    assert not V.is_valid(frame)


def test_max_upload_is_optional_and_any_safe_integer_from_zero():
    frame = _fixture("welcome-max-upload.json")
    for value in (0, 1, 2147483648, 2**53 - 1):
        frame["body"]["limits"]["maxUpload"] = value
        assert V.is_valid(frame), value
    del frame["body"]["limits"]["maxUpload"]
    assert V.is_valid(frame)


def test_the_level_text_names_level_4():
    text = SCHEMA["$defs"]["body.hello"]["properties"]["protocol"]["description"]
    assert "4 = level 3" in text and "msg.in.attachments" in text and "msg.out.file" in text


def test_the_file_name_and_mime_patterns_carry_the_line_terminator_guard():
    file_props = SCHEMA["$defs"]["body.msg.out"]["properties"]["file"]["properties"]
    for node in (file_props["name"], SCHEMA["$defs"]["mediaType"]):
        assert node["not"] == {"pattern": "[\\n\\r\\u0085\\u2028\\u2029]"}


@pytest.mark.parametrize("name", sorted(p.name for p in (HTTP / "valid").glob("*.json")))
def test_the_valid_upload_answers_pass(name):
    assert ANSWER.is_valid(json.loads((HTTP / "valid" / name).read_text(encoding="utf-8"))), name


@pytest.mark.parametrize("name", sorted(p.name for p in (HTTP / "invalid").glob("*.json")))
def test_the_invalid_upload_answers_fail(name):
    assert not ANSWER.is_valid(json.loads((HTTP / "invalid" / name).read_text(encoding="utf-8"))), name


def test_the_upload_answer_reuses_the_envelope_definitions():
    refs = {key: node.get("$ref") for key, node in ANSWER_SCHEMA["properties"].items()}
    prefix = SCHEMA["$id"] + "#/$defs/"
    assert refs == {
        "fileId": prefix + "ulid",
        "size": prefix + "fileSize",
        "sha256": None,
        "kind": prefix + "fileKind",
        "mime": prefix + "mediaType",
        "expiresAt": prefix + "timestamp",
    }
    assert ANSWER_SCHEMA["additionalProperties"] is False
