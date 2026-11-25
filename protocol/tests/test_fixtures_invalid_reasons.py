# SPDX-License-Identifier: Apache-2.0
"""Protocol fixtures: every invalid fixture fails ONLY for its stated reason.

Each invalid fixture's schema errors must all sit at the expected JSON path, and a minimally corrected copy must
validate (so the fixture is not invalid for a second, hidden reason). Byte counts in codec file names are recomputed
independently of index.json.
"""

import copy
import json
import re
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

PROTO = Path(__file__).resolve().parent.parent
FIX = PROTO / "fixtures"
INDEX = json.loads((FIX / "index.json").read_text(encoding="utf-8"))
V = Draft202012Validator(json.loads((PROTO / "envelope.schema.json").read_text(encoding="utf-8")))


def _drop_extra(node_getter):
    def fix(f):
        node = node_getter(f)
        for err in V.iter_errors(f):
            if err.validator == "additionalProperties":
                for key in re.findall(r"'([^']+)'", err.message):
                    node.pop(key, None)

    return fix


def _set(path, value):
    def fix(f):
        node = f
        for part in path[:-1]:
            node = node[part]
        node[path[-1]] = value

    return fix


def _del(key):
    return lambda f: f.pop(key)


# file -> (error path every schema error must be at, minimal correction or None when no single-field fix exists)
CASES = {
    "ack-up-to-seq-negative.json": ("body/upToSeq", _set(["body", "upToSeq"], 0)),
    "ack-up-to-seq-string.json": ("body/upToSeq", _set(["body", "upToSeq"], 42)),
    "ack-up-to-seq-too-large.json": ("body/upToSeq", _set(["body", "upToSeq"], 9007199254740991)),
    "body-array.json": ("body", _set(["body"], {})),
    "body-null.json": ("body", _set(["body"], {})),
    "body-optional-null.json": ("body/langHint", lambda f: f["body"].pop("langHint")),
    "clarify-dismiss-string.json": ("body/dismiss", _set(["body", "dismiss"], True)),
    "corr-null.json": ("corr", _del("corr")),
    "ping-body-extra-key.json": ("body", _drop_extra(lambda f: f["body"])),
    "seq-string.json": ("seq", _set(["seq"], 7)),
    "type-number.json": ("type", _set(["type"], "ping")),
    "approval-summary-bidi.json": ("body/summary", _set(["body", "summary"], "ok")),
    "approval-choices-once.json": ("body/choices", _set(["body", "choices"], ["deny", "once"])),
    "approval-choices-always.json": ("body/choices/1", _set(["body", "choices"], ["deny"])),
    "approval-choices-session.json": ("body/choices/1", _set(["body", "choices"], ["deny"])),
    "approval-source-missing.json": ("body", _set(["body", "source"], "hermes")),
    "approval-source-phone-skill.json": ("body/source", _set(["body", "source"], "hermes")),
    "approval-source-root-side.json": ("body/source", _set(["body", "source"], "hermes")),
    "approval-source-rule-of-two.json": ("body/source", _set(["body", "source"], "hermes")),
    "approval-source-notify.json": ("body/source", _set(["body", "source"], "hermes")),
    "approval-source-empty.json": ("body/source", _set(["body", "source"], "hermes")),
    "approval-profile-pattern.json": ("body/profile", _set(["body", "profile"], "work")),
    "approval-reason-field.json": ("body", _drop_extra(lambda f: f["body"])),
    "bad-base64-alphabet.json": ("body/chunk", _set(["body", "chunk"], "AAAA")),
    "bad-base64-length.json": ("body/chunk", _set(["body", "chunk"], "AAAA")),
    "bad-base64-padding.json": ("body/chunk", _set(["body", "chunk"], "AAAA")),
    "bad-ts-month.json": ("ts", _set(["ts"], "2026-10-03T18:00:00Z")),
    "bad-ts-no-offset.json": ("ts", _set(["ts"], "2026-10-03T18:00:00Z")),
    "bad-ulid.json": ("id", _set(["id"], "01JABCDEFGHJKMNPQRSTVWXYZ0")),
    "clarify-card-expired.json": ("body", None),
    "clarify-request-expires-at.json": ("body", _drop_extra(lambda f: f["body"])),
    "extra-body-field.json": ("body", _drop_extra(lambda f: f["body"])),
    "extra-envelope-field.json": ("", _drop_extra(lambda f: f)),
    "lane-too-long.json": ("lane", _set(["lane"], "work")),
    "lane-trailing-cr.json": ("lane", _set(["lane"], "work")),
    "lane-trailing-lf.json": ("lane", _set(["lane"], "work")),
    "lane-uppercase.json": ("lane", _set(["lane"], "work")),
    "long-ref-truncated-string.json": ("body/longRef/truncated", _set(["body", "longRef", "truncated"], True)),
    "long-ref-truncated-without-full-text.json": ("body/longRef", _set(["body", "longRef", "fullText"], "x")),
    "missing-body.json": ("", None),
    "missing-seq-on-msg-out.json": ("", _set(["seq"], 1)),
    "oversize-long-ref-text.json": ("body/text", _set(["body", "text"], "x")),
    "oversize-msg-in-text.json": ("body/text", _set(["body", "text"], "x")),
    "oversize-msg-out-text.json": ("body/text", _set(["body", "text"], "x")),
    "seq-on-msg-in.json": ("", _del("seq")),
    "seq-on-ping.json": ("", _del("seq")),
    "seq-on-welcome.json": ("", _del("seq")),
    "unknown-type.json": ("type", None),
    "wrong-version-2.json": ("v", _set(["v"], 1)),
    "wrong-version-string.json": ("v", _set(["v"], 1)),
    "agent.status-with-seq.json": ("", _del("seq")),
    "agent.status-label.json": ("body", _drop_extra(lambda f: f["body"])),
    "agent.status-state-unknown.json": ("body/state", _set(["body", "state"], "thinking")),
    "agent.status-step-zero.json": ("body/step/n", _set(["body", "step", "n"], 1)),
    "agent.status-step-label.json": ("body/step", _drop_extra(lambda f: f["body"]["step"])),
    "voice.session-bad-session-id.json": ("body/sessionId", _set(["body", "sessionId"], "01JXYZ0123456789ABCDEFGHJK")),
    "voice.session-origin-typed.json": ("body/origin", _set(["body", "origin"], "ptt")),
    "voice.token-grant-and-refused.json": ("body", lambda f: f["body"].pop("refused")),
    "voice.token-neither.json": ("body", _set(["body", "refused"], {"reason": "cap_reached"})),
    "voice.token-refused-reason-unknown.json": (
        "body/refused/reason",
        _set(["body", "refused", "reason"], "cap_reached"),
    ),
    "voice.token-token-too-long.json": (
        "body/grant/token",
        _set(["body", "grant", "token"], "fake-fake-fake-fake-fake-fake"),
    ),
    "voice.token-endpoint-not-wss.json": (
        "body/grant/endpoint",
        _set(["body", "grant", "endpoint"], "wss://stt.example.com"),
    ),
    "voice.token-endpoint-userinfo.json": (
        "body/grant/endpoint",
        _set(["body", "grant", "endpoint"], "wss://stt.example.com"),
    ),
    "voice.token-with-seq.json": ("", _del("seq")),
    "voice.token-session-cap-zero.json": (
        "body/grant/sessionCapS",
        _set(["body", "grant", "sessionCapS"], 35),
    ),
    "voice.token-expires-at-no-offset.json": (
        "body/grant/expiresAt",
        _set(["body", "grant", "expiresAt"], "2026-10-03T18:01:00Z"),
    ),
    "voice.token-grant-extra-key.json": ("body/grant", _drop_extra(lambda f: f["body"]["grant"])),
    "msg.in-stt-extra-key.json": ("body/stt", _drop_extra(lambda f: f["body"]["stt"])),
    "msg.in-stt-audio-ms-negative.json": ("body/stt/audioMs", _set(["body", "stt", "audioMs"], 0)),
    "weather.request-lat-out-of-range.json": ("body/lat", _set(["body", "lat"], 90)),
    "weather.request-lon-string.json": ("body/lon", _set(["body", "lon"], 2.35)),
    "weather.request-extra-key.json": ("body", _drop_extra(lambda f: f["body"])),
    "weather.request-lat-bool.json": ("body/lat", _set(["body", "lat"], 48.86)),
    "weather.current-with-seq.json": ("", _del("seq")),
    "weather.current-wmo-code-100.json": ("body/wmo_code", _set(["body", "wmo_code"], 99)),
    "weather.current-min-null.json": ("body/min_c", lambda f: f["body"].pop("min_c")),
    "weather.current-temp-huge.json": ("body/temp_c", _set(["body", "temp_c"], 100)),
    "weather.unavailable-reason-unknown.json": ("body/reason", _set(["body", "reason"], "rate")),
    "msg.out-agent-pattern.json": ("body/agent", _set(["body", "agent"], "helper")),
    "welcome-agents-extra-key.json": ("body/agents/0", _drop_extra(lambda f: f["body"]["agents"][0])),
    "welcome-agents-missing-profile.json": ("body/agents/0", _set(["body", "agents", 0, "profile"], "helper")),
    "welcome-agents-name-too-long.json": ("body/agents/0/name", _set(["body", "agents", 0, "name"], "n" * 64)),
    "welcome-agents-name-empty.json": ("body/agents/0/name", _set(["body", "agents", 0, "name"], "Helper")),
    "welcome-agents-name-control.json": ("body/agents/0/name", _set(["body", "agents", 0, "name"], "Helper")),
    "welcome-agents-name-trailing-lf.json": ("body/agents/0/name", _set(["body", "agents", 0, "name"], "Helper")),
    "welcome-agents-about-too-long.json": ("body/agents/0/about", _set(["body", "agents", 0, "about"], "a" * 120)),
    "welcome-agents-about-bidi.json": ("body/agents/0/about", _set(["body", "agents", 0, "about"], "Builds code")),
    "reply.channel-with-seq.json": ("", _del("seq")),
    "reply.channel-extra-field.json": ("body", _drop_extra(lambda f: f["body"])),
    "reply.channel-item-chat-id.json": ("body/channels/0", _drop_extra(lambda f: f["body"]["channels"][0])),
    "reply.channel-17-channels.json": ("body/channels", lambda f: f["body"]["channels"].pop()),
    "reply.channel-label-65.json": ("body/channels/0/label", _set(["body", "channels", 0, "label"], "T" * 64)),
    "reply.channel-label-empty.json": ("body/channels/0/label", _set(["body", "channels", 0, "label"], "Telegram")),
    "reply.channel-label-bidi.json": ("body/channels/0/label", _set(["body", "channels", 0, "label"], "Telegram")),
    "reply.channel-label-rlm.json": ("body/channels/0/label", _set(["body", "channels", 0, "label"], "Telegram")),
    "reply.channel-label-newline.json": ("body/channels/0/label", _set(["body", "channels", 0, "label"], "Telegram")),
    "reply.channel.set-chat-id.json": ("body", _drop_extra(lambda f: f["body"])),
    "reply.channel.set-platform-capital.json": ("body/platform", _set(["body", "platform"], "telegram")),
    "reply.channel.set-no-platform.json": ("body", _set(["body", "platform"], "glasses")),
    "msg.in-empty-text-no-attachments.json": ("body/text", _set(["body", "text"], "look")),
    "msg.in-attachments-bad-id.json": (
        "body/attachments/1/fileId",
        _set(["body", "attachments", 1, "fileId"], "01JABCDEFGHJKMNPQRSTVWXYZ2"),
    ),
    "msg.in-attachments-extra-key.json": ("body/attachments/0", _drop_extra(lambda f: f["body"]["attachments"][0])),
    "msg.in-attachments-33.json": ("body/attachments", lambda f: f["body"]["attachments"].pop()),
    "msg.in-attachments-empty-list.json": (
        "body/attachments",
        _set(["body", "attachments"], [{"fileId": "01JABCDEFGHJKMNPQRSTVWXYZ1"}]),
    ),
    "msg.in-attachments-duplicate.json": (
        "body/attachments",
        _set(["body", "attachments", 1, "fileId"], "01JABCDEFGHJKMNPQRSTVWXYZ2"),
    ),
    "msg.in-with-file.json": ("body", _drop_extra(lambda f: f["body"])),
    "msg.out-file-name-slash.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-name-backslash.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-name-nul.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-name-newline.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-name-bidi.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-name-rlm.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-name-256.json": ("body/file/name", _set(["body", "file", "name"], "a" * 251 + ".pdf")),
    "msg.out-file-name-empty.json": ("body/file/name", _set(["body", "file", "name"], "report.pdf")),
    "msg.out-file-mime-no-slash.json": ("body/file/mime", _set(["body", "file", "mime"], "application/pdf")),
    "msg.out-file-mime-params.json": ("body/file/mime", _set(["body", "file", "mime"], "text/plain")),
    "msg.out-file-kind-unknown.json": ("body/file/kind", _set(["body", "file", "kind"], "document")),
    "msg.out-file-url.json": ("body/file", _drop_extra(lambda f: f["body"]["file"])),
    "msg.out-file-size-negative.json": ("body/file/size", _set(["body", "file", "size"], 0)),
    "msg.out-file-no-expiry.json": ("body/file", _set(["body", "file", "expiresAt"], "2026-10-04T18:00:00Z")),
    "welcome-max-upload-negative.json": ("body/limits/maxUpload", _set(["body", "limits", "maxUpload"], 0)),
    "msg.in-reply-to-extra-key.json": ("body/replyTo", _drop_extra(lambda f: f["body"]["replyTo"])),
    "msg.in-reply-to-file-extra-key.json": ("body/replyTo/file", _drop_extra(lambda f: f["body"]["replyTo"]["file"])),
    "msg.in-reply-to-author-unknown.json": ("body/replyTo/author", _set(["body", "replyTo", "author"], "agent")),
    "msg.in-reply-to-kind-unknown.json": ("body/replyTo/kind", _set(["body", "replyTo", "kind"], "text")),
    "msg.in-reply-to-bad-id.json": ("body/replyTo/id", _set(["body", "replyTo", "id"], "01JABCDEFGHJKMNPQRSTVWXYZ1")),
    "msg.in-reply-to-no-id.json": ("body/replyTo", _set(["body", "replyTo", "id"], "01JABCDEFGHJKMNPQRSTVWXYZ1")),
    "msg.in-reply-to-text-without-text.json": ("body/replyTo", _set(["body", "replyTo", "text"], "quoted")),
    "msg.in-reply-to-text-with-file.json": ("body/replyTo", lambda f: f["body"]["replyTo"].pop("file")),
    "msg.in-reply-to-file-without-file.json": (
        "body/replyTo",
        _set(["body", "replyTo", "file"], {"name": "a.pdf", "size": 1}),
    ),
    "msg.in-reply-to-file-with-text.json": ("body/replyTo", lambda f: f["body"]["replyTo"].pop("text")),
    "msg.in-reply-to-empty-text.json": ("body/replyTo/text", _set(["body", "replyTo", "text"], "quoted")),
    "msg.in-reply-to-text-2049.json": ("body/replyTo/text", _set(["body", "replyTo", "text"], "q" * 2048)),
    "msg.in-reply-to-on-open-part.json": ("body", lambda f: f["body"].pop("replyTo")),
    "msg.in-reply-to-file-name-slash.json": (
        "body/replyTo/file/name",
        _set(["body", "replyTo", "file", "name"], "a.pdf"),
    ),
    "msg.in-reply-to-file-name-newline.json": (
        "body/replyTo/file/name",
        _set(["body", "replyTo", "file", "name"], "a.pdf"),
    ),
    "msg.in-reply-to-file-size-negative.json": ("body/replyTo/file/size", _set(["body", "replyTo", "file", "size"], 0)),
    "msg.in-reply-to-null.json": ("body/replyTo", lambda f: f["body"].pop("replyTo")),
    "welcome-max-quote-chars-over.json": ("body/limits/maxQuoteChars", _set(["body", "limits", "maxQuoteChars"], 500)),
    "welcome-max-quote-chars-negative.json": (
        "body/limits/maxQuoteChars",
        _set(["body", "limits", "maxQuoteChars"], 0),
    ),
}


def _load(kind, name):
    return json.loads((FIX / kind / name).read_text(encoding="utf-8"))


def test_every_invalid_fixture_has_a_case_here():
    assert sorted(e["file"] for e in INDEX["invalid"]) == sorted(CASES)


@pytest.mark.parametrize("name", sorted(CASES))
def test_invalid_fixture_errors_only_at_stated_path(name):
    errs = list(V.iter_errors(_load("invalid", name)))
    assert errs
    paths = {"/".join(map(str, e.absolute_path)) for e in errs}
    assert paths == {CASES[name][0]}, (name, paths)


@pytest.mark.parametrize("name", sorted(n for n, (_, fix) in CASES.items() if fix))
def test_corrected_copy_validates(name):
    frame = copy.deepcopy(_load("invalid", name))
    CASES[name][1](frame)
    errs = [e.message for e in V.iter_errors(frame)]
    assert not errs, (name, errs)


def test_truncated_true_without_full_text_rejected_and_false_alone_accepted():
    frame = _load("invalid", "long-ref-truncated-without-full-text.json")
    assert frame["body"]["longRef"].get("truncated") is True
    assert "fullText" not in frame["body"]["longRef"]
    frame["body"]["longRef"]["truncated"] = False
    # dependentRequired fires on presence of the key, not its value: false without fullText is still rejected
    assert not V.is_valid(frame)
    del frame["body"]["longRef"]["truncated"]
    assert V.is_valid(frame)


@pytest.mark.parametrize("kind", ["codec-valid", "codec-invalid"])
def test_byte_counts_in_file_names_recomputed(kind):
    for e in INDEX[kind]:
        m = re.search(r"-(\d+)b-", e["file"])
        if not m:
            continue
        frame = _load(kind, e["file"])
        node = frame["body"]
        for part in e["field"].split(".")[len(frame["type"].split(".")) :]:
            node = node[part]
        assert len(node.encode("utf-8")) == int(m.group(1)) == e["bytes"], e["file"]


def test_index_files_unique_and_no_stray_files():
    names = [e["file"] for k in ("valid", "invalid", "codec-valid", "codec-invalid", "raw-invalid") for e in INDEX[k]]
    assert len(names) == len(set(names))
    for sub in FIX.iterdir():
        if sub.is_dir():
            assert sub.name in INDEX, sub.name
            assert all(p.suffix == ".json" for p in sub.iterdir()), sub.name
