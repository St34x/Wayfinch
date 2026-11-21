# SPDX-License-Identifier: Apache-2.0
"""Corpus group for the schema keyword boundaries: array and property counts, string lengths and patterns, integer
bounds and the conditional keywords."""

from __future__ import annotations

import copy

from corpus_core import MSG_IN, PING, add, dump, fixture, raw, render, set_at, with_body


# ------------------------------------------------------------------------------------- 14 schema keyword boundaries
def keywords_group() -> None:
    keyword_arrays()
    keyword_properties()
    keyword_id_lengths()
    keyword_langhint_lengths()
    keyword_field_lengths()
    keyword_patterns()
    keyword_chunk_patterns()
    keyword_id_patterns()
    keyword_int_bounds()
    keyword_card_and_long_ref()
    keyword_body_variants()
    keyword_clarify_response()


def keyword_arrays() -> None:
    welcome = fixture("valid", "welcome")
    approval = fixture("valid", "approval.request")
    clarify = fixture("valid", "clarify.request")
    meeting_start = fixture("valid", "meeting.start")
    manifest = fixture("valid", "skill.manifest")

    # arrays: maxItems, minItems, uniqueItems
    lane = lambda n: f"l{n}"  # noqa: E731
    for count in (0, 1, 31, 32, 33, 64):
        add("keyword", f"welcome.lanes-{count}", dump(with_body(welcome, lanes=[lane(n) for n in range(count)])))
    add("keyword", "welcome.lanes-duplicate", dump(with_body(welcome, lanes=["a", "a"])))
    add("keyword", "welcome.lanes-duplicate-far", dump(with_body(welcome, lanes=["a", "b", "c", "a"])))
    for count in (0, 1, 2, 3):
        add("keyword", f"approval.choices-{count}", dump(with_body(approval, choices=[f"c{n}" for n in range(count)])))
    add("keyword", "approval.choices-duplicate", dump(with_body(approval, choices=["x", "x"])))
    # T1.354a: deny is always offered, source is hermes only, profile keeps its pattern
    for offer in (["once"], ["deny"], ["deny", "once"], ["once", "deny"], ["deny", "always"], ["deny", "session"]):
        add("keyword", f"approval.choices-{'-'.join(offer)}", dump(with_body(approval, choices=offer)))
    for source in ("hermes", "phone_skill", "root_side", "rule_of_two", "notify", "", "Hermes"):
        add("keyword", f"approval.source-{source or 'empty'}", dump(with_body(approval, source=source)))
    for profile in ("dev", "RootSide", "1dev", "d" * 32, "d" * 33, "dev\n"):
        name = f"approval.profile-{profile.strip()[:8]}-{len(profile)}"
        add("keyword", name, dump(with_body(approval, profile=profile)))
    for count in (0, 1, 4, 5, 6):
        add("keyword", f"clarify.choices-{count}", dump(with_body(clarify, choices=[f"c{n}" for n in range(count)])))
    add("keyword", "clarify.choices-duplicate", dump(with_body(clarify, choices=["x", "x"])))
    add("keyword", "clarify.choices-empty-string", dump(with_body(clarify, choices=[""])))
    add("keyword", "clarify.choices-empty-string-second", dump(with_body(clarify, choices=["a", ""])))
    hints = ["aa", "ab", "ac", "ad", "ae", "af", "ag", "ah", "ai"]
    for count in (0, 1, 8, 9):
        add("keyword", f"meeting.langHints-{count}", dump(with_body(meeting_start, langHints=hints[:count])))
    add("keyword", "meeting.langHints-duplicate", dump(with_body(meeting_start, langHints=["en", "en"])))
    grant = copy.deepcopy(fixture("valid", "voice.token"))
    set_at(grant, ["body", "grant", "config", "languageHints"], ["en", "en"])
    add("keyword", "voice.token.languageHints-duplicate", dump(grant))
    for count in (0, 1, 50, 51):
        add(
            "keyword",
            f"meeting.prepTerms-{count}",
            dump(with_body(meeting_start, prepTerms=[f"t{n}" for n in range(count)])),
        )
    add("keyword", "meeting.prepTerms-empty-string", dump(with_body(meeting_start, prepTerms=[""])))
    for count in (0, 1, 256, 257):
        add("keyword", f"manifest.skills-{count}", dump(with_body(manifest, skills=[{"name": "a.b"}] * count)))


def keyword_properties() -> None:
    manifest = fixture("valid", "skill.manifest")
    call = fixture("valid", "skill.call")
    result = fixture("valid", "skill.result")

    # maxProperties of the open objects and of the body
    for count in (0, 1, 63, 64, 65):
        add("keyword", f"call.args-{count}-props", dump(with_body(call, args={f"k{n}": n for n in range(count)})))
        add(
            "keyword",
            f"manifest.item-{count}-props",
            dump(with_body(manifest, skills=[{f"k{n}": n for n in range(count)}])),
        )
    for count in (255, 256, 257):
        add(
            "keyword",
            f"result.output-{count}-props",
            dump(with_body(result, output={f"k{n}": n for n in range(count)})),
        )
    body = {f"k{n}": n for n in range(65)}
    add("keyword", "body-65-keys", dump({**PING, "body": body}))


def keyword_id_lengths() -> None:
    welcome = fixture("valid", "welcome")
    approval = fixture("valid", "approval.request")
    hello = fixture("valid", "hello")
    call = fixture("valid", "skill.call")

    # string length: pattern-bounded and not bounded by the byte table
    ident = lambda n: "a" * n  # noqa: E731
    for n in (1, 127, 128, 129, 200, 1000):
        add("keyword", f"welcome.deviceId-{n}", dump(with_body(welcome, deviceId=ident(n))))
        add("keyword", f"audio.start.clipId-{n}", dump(with_body(fixture("valid", "audio.start"), clipId=ident(n))))
        add("keyword", f"approval.approvalId-{n}", dump(with_body(approval, approvalId=ident(n))))
        add("keyword", f"hello.manifestHash-{n}", dump(with_body(hello, manifestHash=ident(n))))
        add("keyword", f"skill.call.callId-{n}", dump(with_body(call, callId=ident(n))))
    for n in (1, 127, 128, 129, 130, 1000, 4000):
        name = "a" + ".a" * (n // 2)
        add("keyword", f"skill.call.skill-{len(name)}", dump(with_body(call, skill=name)))
        add("keyword", f"skill.call.skill-flat-{n}", dump(with_body(call, skill="a" * (n - 1) + ".b")))


def keyword_langhint_lengths() -> None:
    call = fixture("valid", "skill.call")
    meeting_start = fixture("valid", "meeting.start")
    msg_in = MSG_IN

    for n in (2, 34, 35, 36, 40, 100, 2000):
        tag = "en" + "-ab" * ((n - 2) // 3)
        add("keyword", f"msg.in.langHint-{len(tag)}", dump(with_body(msg_in, langHint=tag)))
        add("keyword", f"meeting.langHints-tag-{len(tag)}", dump(with_body(meeting_start, langHints=[tag])))
    # review B1 (exact cases): a 60 KB skill name and a 20000-segment language tag, in every place a tag or name sits
    add("keyword", "B1-skill.call.skill-a+.b*30000", dump(with_body(call, skill="a" + ".b" * 30000)))
    add("keyword", "B1-skill.call.skill-a+.b*6000", dump(with_body(call, skill="a" + ".b" * 6000)))
    add("keyword", "B1-msg.in.langHint-en+-ab*20000", dump(with_body(msg_in, langHint="en" + "-ab" * 20000)))
    add("keyword", "B1-msg.in.langHint-en+-ab*6000", dump(with_body(msg_in, langHint="en" + "-ab" * 6000)))
    add(
        "keyword", "B1-meeting.langHints-en+-ab*20000", dump(with_body(meeting_start, langHints=["en" + "-ab" * 20000]))
    )
    add("keyword", "langHint-8-letter-subtag-ok", dump(with_body(msg_in, langHint="en-abcdefgh")))
    add("keyword", "langHint-9-letter-subtag", dump(with_body(msg_in, langHint="en-abcdefghi")))
    add("keyword", "langHint-4-letter-primary", dump(with_body(msg_in, langHint="engl")))
    add("keyword", "langHint-digits-primary", dump(with_body(msg_in, langHint="e1")))


def _long_ref_with(**changes: str) -> str:
    base = fixture("valid", "msg.out-long-ref")
    return dump(with_body(base, longRef={**base["body"]["longRef"], **changes}))


def keyword_field_lengths() -> None:
    msg_in = MSG_IN
    for n in (31, 32, 33):
        add("keyword", f"lane-{n}", dump({**msg_in, "lane": "a" * n}))
    for n in (63, 64, 65):
        add("keyword", f"longRef.profile-{n}", _long_ref_with(profile="a" * n))
    for n in (31, 32, 33):
        add("keyword", f"longRef.channel-{n}", _long_ref_with(channel="a" * n))
    for n in (31, 32, 33):
        add("keyword", f"msg.out.chatId-{n}", dump(with_body(fixture("valid", "msg.out"), chatId="glasses:" + "a" * n)))
    for n in (63, 64, 65):
        add("keyword", f"error.code-{n}", dump(with_body(fixture("valid", "error"), code="a" * n)))
    for n in (127, 128, 129):
        notice = fixture("valid", "msg.out-notice")
        add(
            "keyword",
            f"msg.out.notice.ref-{n}",
            dump(with_body(notice, notice={**notice["body"]["notice"], "ref": "a" * n})),
        )


def keyword_patterns() -> None:
    call = fixture("valid", "skill.call")
    msg_in = MSG_IN
    for value in (
        "",
        "A",
        "1abc",
        "a b",
        "a\nb",
        "ab.cd",
        "a.b",
        "a.b.",
        ".a.b",
        "a..b",
        "a.B",
        "a-b.c",
        "a.b-c",
        "A.b",
    ):
        add("keyword", f"skill-name-{value!r}", dump(with_body(call, skill=value), ascii_only=True))
        add("keyword", f"lane-pattern-{value!r}", dump({**msg_in, "lane": value}, ascii_only=True))


def keyword_chunk_patterns() -> None:
    for value in (
        "",
        "AAAA",
        "AAA",
        "AAA=",
        "AA==",
        "A===",
        "AA=A",
        "=AAA",
        "AAAA ",
        " AAAA",
        "AAAA\n",
        "AAAA\r\n",
        "AA\nAA",
        "AAAA=",
        "AAAAAAA=",
        "AA==AAAA",
        "AA-_",
        "AA+/",
        "AAA=\u2028",
        "ÄÄÄÄ",
    ):
        add(
            "keyword",
            f"chunk-{value!r}",
            dump(with_body(fixture("valid", "audio.chunk"), chunk=value), ascii_only=True),
        )


def keyword_id_patterns() -> None:
    msg_in = MSG_IN
    for value in (
        "",
        "x" * 1,
        "0" * 25 + "A",
        "01JABCDEFGHJKMNPQRSTVWXYZ",
        "01JABCDEFGHJKMNPQRSTVWXYZ00",
        "81JABCDEFGHJKMNPQRSTVWXYZ0",
        "01JABCDEFGHIKMNPQRSTVWXYZ0",
        "01JABCDEFGHJKMNPQRSTVWXYZU",
        "01jabcdefghjkmnpqrstvwxyz0",
        "01JABCDEFGHJKMNPQRSTVWXYZ0\n",
        "01JABCDEFGHJKMNPQRSTVWXYZ0\u2028",
        "７1JABCDEFGHJKMNPQRSTVWXYZ0",
    ):
        add("keyword", f"id-{value!r}", dump({**msg_in, "id": value}, ascii_only=True))
        add("keyword", f"corr-{value!r}", dump({**msg_in, "corr": value}, ascii_only=True))


def keyword_int_bounds() -> None:
    welcome = fixture("valid", "welcome")
    hello = fixture("valid", "hello")
    ack = fixture("valid", "ack")
    manifest = fixture("valid", "skill.manifest")
    call = fixture("valid", "skill.call")

    # integers at their bounds: [(type, setter, min, max)]
    def with_int(frame: dict, path: tuple, value: str) -> str:
        mutated = copy.deepcopy(frame)
        set_at(mutated, path, raw(value))
        return render(mutated)

    sites = [
        (hello, ("body", "protocol"), 1, 255),
        (hello, ("body", "lastAckedSeq"), 0, 2**53 - 1),
        (welcome, ("body", "limits", "maxFrame"), 1, 1048576),
        (welcome, ("body", "limits", "maxAudioSec"), 1, 30),
        (welcome, ("body", "resumeFrom"), 0, 2**53 - 1),
        (ack, ("body", "upToSeq"), 0, 2**53 - 1),
        (fixture("valid", "audio.end"), ("body", "durationMs"), 0, 30000),
        (fixture("valid", "hud.state"), ("body", "pendingApprovals"), 0, 65535),
        (fixture("valid", "hud.state"), ("body", "unreadPushes"), 0, 65535),
        (manifest, ("body", "manifestVersion"), 0, 2**53 - 1),
        (call, ("body", "deadlineMs"), 1, 600000),
        (fixture("valid", "meeting.audio"), ("body", "seq"), 0, 2**53 - 1),
        (fixture("valid", "meeting.state"), ("body", "elapsedMs"), 0, 86400000),
        (fixture("valid", "meeting.hint"), ("body", "ttlMs"), 1000, 60000),
        (fixture("valid", "msg.out"), ("seq",), 1, 2**53 - 1),
    ]
    for frame, path, low, high in sites:
        for value in (low - 1, low, low + 1, high - 1, high, high + 1):
            add("keyword", f"{frame['type']}.{'.'.join(path)}-{value}", with_int(frame, path, str(value)))
        add("keyword", f"{frame['type']}.{'.'.join(path)}=float-high", with_int(frame, path, f"{high}.0"))
        add("keyword", f"{frame['type']}.{'.'.join(path)}=exp-high", with_int(frame, path, f"{high}e0"))


def keyword_card_and_long_ref() -> None:
    # conditional keywords: card.state, longRef/truncated, notice, meeting.control, meeting.state, clarify.response
    card = fixture("valid", "card.state")
    for state in ("answered", "expired", "dismissed", "detached", "answered_elsewhere", "bogus"):
        for ids in ({"approvalId": "a1"}, {"clarifyId": "c1"}, {"approvalId": "a1", "clarifyId": "c1"}, {}):
            body = {"state": state, **ids}
            add("keyword", f"card.state-{state}-{'+'.join(ids) or 'noid'}", dump({**card, "body": body}))
    longref = fixture("valid", "msg.out-long-ref")
    for truncated in (None, True, False):
        for full in (None, "text"):
            changed = copy.deepcopy(longref)
            changed["body"]["longRef"].pop("truncated", None)
            changed["body"]["longRef"].pop("fullText", None)
            if truncated is not None:
                changed["body"]["longRef"]["truncated"] = truncated
            if full is not None:
                changed["body"]["longRef"]["fullText"] = full
            add("keyword", f"longRef-truncated={truncated}-fullText={full}", dump(changed))
    for text_len in (511, 512, 513):
        changed = copy.deepcopy(longref)
        changed["body"]["text"] = "a" * text_len
        add("keyword", f"msg.out-text-{text_len}-with-longRef", dump(changed))


def keyword_body_variants() -> None:
    for stem in (
        "msg.out-notice",
        "meeting.control",
        "meeting.state",
        "clarify.response",
        "clarify.response-dismiss",
        "approval.response",
    ):
        base = fixture("valid", stem)
        for key in list(base["body"]):
            for value in (None, "", "x", 0, True):
                changed = copy.deepcopy(base)
                changed["body"][key] = value
                add("keyword", f"{stem}.{key}={value!r}", dump(changed))
            changed = copy.deepcopy(base)
            changed["body"].pop(key)
            add("keyword", f"{stem}-without-{key}", dump(changed))


def keyword_clarify_response() -> None:
    msg_in = MSG_IN
    clarify_response = fixture("valid", "clarify.response")
    for extra in (
        {"answer": "x", "dismissed": True},
        {"dismissed": True},
        {"dismissed": False},
        {"answer": "x", "dismissed": False},
        {},
    ):
        add("keyword", f"clarify.response-{extra}", dump({**clarify_response, "body": {"clarifyId": "c1", **extra}}))
    # the boolean const: dismiss is true or absent, never false (the generated type is Boolean?)
    dismiss = fixture("valid", "clarify.response-dismiss")
    add(
        "keyword",
        "clarify.response-dismiss=false-const",
        dump({**dismiss, "body": {"clarifyId": "c1", "dismiss": False}}),
    )
    # pair frames: msg.in 'text' is minLength 1 and unicode
    add("keyword", "msg.in-empty-text", dump(with_body(msg_in, text="")))
    add("keyword", "msg.in-space-text", dump(with_body(msg_in, text=" ")))
