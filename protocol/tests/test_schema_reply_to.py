# SPDX-License-Identifier: Apache-2.0
"""The reply fields of protocol level 5: `msg.in.replyTo{id, author, kind, text?, file?{name, size}}` and
`welcome.limits.maxQuoteChars` (0-2048, 0 = no cut of the server's own).

`kind` `text` carries `text` and no `file`, `kind` `file` carries `file` and no `text`; no other key on either object;
`replyTo` rides only on the frame that completes the text (never on a part with `final` false). The quoted text is
plain text: Markdown, HTML and control characters are schema-valid (the server removes control characters and never
renders the text). The valid base frames come from the golden fixtures.
"""

import copy
import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

PROTO = Path(__file__).resolve().parent.parent
SCHEMA = json.loads((PROTO / "envelope.schema.json").read_text(encoding="utf-8"))
V = Draft202012Validator(SCHEMA)
ULID_Q = "01JABCDEFGHJKMNPQRSTVWXYZ1"


def _fixture(name):
    return json.loads((PROTO / "fixtures" / "valid" / name).read_text(encoding="utf-8"))


def _reply(**reply):
    frame = _fixture("msg.in-reply-to-text.json")
    frame["body"]["replyTo"] = reply
    return frame


def test_the_valid_reply_fixtures_pass():
    for name in (
        "msg.in-reply-to-text.json",
        "msg.in-reply-to-file.json",
        "msg.in-reply-to-last-part.json",
        "msg.in-reply-to-markup.json",
        "msg.in-reply-to-text-2048.json",
        "welcome-max-quote-chars.json",
        "welcome-max-quote-chars-zero.json",
    ):
        assert V.is_valid(_fixture(name)), name


def test_the_level_text_names_level_5():
    text = SCHEMA["$defs"]["body.hello"]["properties"]["protocol"]["description"]
    assert "5 = level 4" in text and "msg.in.replyTo" in text and "maxQuoteChars" in text


def test_reply_to_is_optional_so_a_level_4_frame_stays_valid():
    frame = _fixture("msg.in-reply-to-text.json")
    del frame["body"]["replyTo"]
    assert V.is_valid(frame)


@pytest.mark.parametrize("author", ["user", "agent"])
@pytest.mark.parametrize("text", ["x", "q" * 2048, "\u0434" * 2048, "\x00\x1b[31m\u202e", "<b>x</b> **y** `z`"])
def test_a_text_quote_of_either_author_is_valid(author, text):
    assert V.is_valid(_reply(id=ULID_Q, author=author, kind="text", text=text))


@pytest.mark.parametrize(
    "reply",
    [
        {"author": "agent", "kind": "text", "text": "x"},
        {"id": ULID_Q, "kind": "text", "text": "x"},
        {"id": ULID_Q, "author": "agent", "text": "x"},
        {"id": ULID_Q, "author": "agent", "kind": "text"},
        {"id": ULID_Q, "author": "agent", "kind": "text", "text": ""},
        {"id": ULID_Q, "author": "agent", "kind": "text", "text": "q" * 2049},
        {"id": ULID_Q, "author": "agent", "kind": "text", "text": "x", "file": {"name": "a", "size": 1}},
        {"id": ULID_Q, "author": "agent", "kind": "file"},
        {"id": ULID_Q, "author": "agent", "kind": "file", "file": {"name": "a", "size": 1}, "text": "x"},
        {"id": ULID_Q, "author": "system", "kind": "text", "text": "x"},
        {"id": ULID_Q, "author": "agent", "kind": "image", "text": "x"},
        {"id": "msg-42", "author": "agent", "kind": "text", "text": "x"},
        {"id": ULID_Q + "\n", "author": "agent", "kind": "text", "text": "x"},
        {"id": ULID_Q, "author": "agent", "kind": "text", "text": "x", "from": "agent"},
        {"id": ULID_Q, "author": "agent", "kind": "text", "text": "x", "html": "<b>x</b>"},
        {"id": ULID_Q, "author": "agent", "kind": "file", "file": {"name": "a", "size": 1, "mime": "text/plain"}},
        {"id": ULID_Q, "author": "agent", "kind": "file", "file": {"name": "a"}},
        {"id": ULID_Q, "author": "agent", "kind": "file", "file": {"name": "a", "size": -1}},
    ],
)
def test_a_reply_off_its_shape_is_invalid(reply):
    assert not V.is_valid(_reply(**reply))


@pytest.mark.parametrize(
    "name", ["a/b.pdf", "a\\b.pdf", "a\x00.pdf", "a\nb.pdf", "a\u202eb.pdf", "a\u200fb", "", "n" * 256]
)
def test_a_quoted_file_name_off_the_file_name_rule_is_invalid(name):
    assert not V.is_valid(_reply(id=ULID_Q, author="user", kind="file", file={"name": name, "size": 1}))


@pytest.mark.parametrize("name", ["report-test.pdf", "\u0434" * 255, "n" * 255, "a b (1).tar.gz"])
def test_a_quoted_one_line_file_name_of_up_to_255_characters_is_valid(name):
    assert V.is_valid(_reply(id=ULID_Q, author="user", kind="file", file={"name": name, "size": 0}))


def test_reply_to_is_refused_on_an_open_part_and_allowed_on_the_last_one():
    last = _fixture("msg.in-reply-to-last-part.json")
    assert V.is_valid(last)
    opening = copy.deepcopy(last)
    opening["body"].update(part=0, final=False)
    del opening["body"]["partOf"]
    assert not V.is_valid(opening)
    middle = copy.deepcopy(last)
    middle["body"]["final"] = False
    assert not V.is_valid(middle)
    del middle["body"]["replyTo"]
    assert V.is_valid(middle)


def test_reply_to_goes_with_attachments():
    frame = _fixture("msg.in-reply-to-text.json")
    frame["body"]["attachments"] = [{"fileId": "01JABCDEFGHJKMNPQRSTVWXYZ5"}]
    frame["body"]["text"] = ""
    assert V.is_valid(frame)


@pytest.mark.parametrize(("chars", "valid"), [(0, True), (500, True), (2048, True), (2049, False), (-1, False)])
def test_max_quote_chars_bounds(chars, valid):
    frame = _fixture("welcome-max-quote-chars.json")
    frame["body"]["limits"]["maxQuoteChars"] = chars
    assert V.is_valid(frame) is valid


def test_max_quote_chars_is_optional():
    frame = _fixture("welcome-max-quote-chars.json")
    del frame["body"]["limits"]["maxQuoteChars"]
    assert V.is_valid(frame)
