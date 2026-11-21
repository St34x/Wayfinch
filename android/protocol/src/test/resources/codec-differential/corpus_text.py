# SPDX-License-Identifier: Apache-2.0
# fmt: off
# (dense literal tables: the formatter would explode them one item per line and break the function size limit)
"""Corpus groups about text: surrogates, numbers, timestamps, bidi controls, lexical junk."""

from __future__ import annotations

import json

from corpus_core import FIX, MSG_IN, PING, Recipe, add, dump, fixture, raw, render, with_body


# ------------------------------------------------------------------------------------------------- 6 surrogates
def surrogates_group() -> None:
    def frame_with_text(raw_json_string: str) -> str:
        return dump(with_body(MSG_IN, text="@@T@@")).replace('"@@T@@"', raw_json_string)

    forms = {
        "lone-high": '"\\ud800"',
        "lone-low": '"\\udc00"',
        "pair": '"\\ud83d\\ude00"',
        "pair-upper-hex": '"\\uD83D\\uDE00"',
        "pair-mixed-case": '"\\uD83d\\uDe00"',
        "reversed-pair": '"\\ude00\\ud83d"',
        "high-high-low": '"\\ud83d\\ud83d\\ude00"',
        "high-low-low": '"\\ud83d\\ude00\\ude00"',
        "high-then-char-then-low": '"\\ud83dx\\ude00"',
        "high-at-end": '"abc\\ud83d"',
        "low-at-start": '"\\ude00abc"',
        "high-then-escaped-quote": '"\\ud83d\\""',
        "high-then-backslash-n": '"\\ud83d\\n"',
        "high-then-raw-emoji": '"\\ud83d\U0001f600"',
        "raw-emoji-then-low": '"\U0001f600\\ude00"',
        "pair-split-by-escape-u0041": '"\\ud83d\\u0041\\ude00"',
        "maximum-pair": '"\\udbff\\udfff"',
        "min-high-max-low": '"\\ud800\\udfff"',
        "boundary-d7ff": '"\\ud7ff"',
        "boundary-e000": '"\\ue000"',
        "raw-lone-high": '"\ud800"',
        "raw-lone-low": '"\udc00"',
        "raw-pair-reversed": '"\udc00\ud800"',
    }
    for label, literal in forms.items():
        add("surrogate", f"msg.in.text-{label}", frame_with_text(literal))
    # in a key, in an open object, in an unknown key, in type, in id, in nested keys
    add("surrogate", "key-lone-high", dump(MSG_IN).replace('"origin"', '"\\ud800"'))
    add("surrogate", "key-pair", dump(MSG_IN).replace('"origin"', '"\\ud83d\\ude00"'))
    add("surrogate", "unknown-body-key-lone", dump(MSG_IN)[:-2] + ',"\\ud800":1}}')
    call = fixture("valid", "skill.call")
    add("surrogate", "open-object-value-lone", dump(with_body(call, args={"k": "@@S@@"})).replace('"@@S@@"', '"\\udc00"'))
    add("surrogate", "open-object-key-lone", dump(with_body(call, args={"@@S@@": 1})).replace('"@@S@@"', '"\\udc00"'))
    add("surrogate", "open-object-key-pair", dump(with_body(call, args={"@@S@@": 1})).replace('"@@S@@"', '"\\ud83d\\ude00"'))
    add("surrogate", "open-object-nested-array-lone",
        dump(with_body(call, args={"k": [["@@S@@"]]})).replace('"@@S@@"', '"\\ud800x"'))
    add("surrogate", "type-value-lone", dump(MSG_IN).replace('"msg.in"', '"msg.\\ud800in"'))
    add("surrogate", "id-lone", dump(MSG_IN).replace(MSG_IN["id"], "01JABCDEFGHJKMNPQRSTVWXYZ\\ud800"))
    add("surrogate", "lane-lone", dump({**MSG_IN, "lane": "@@S@@"}).replace('"@@S@@"', '"a\\ud800"'))
    # lone surrogate in a field that is also too long / also a bad pattern / also a wrong direction: which code wins?
    add("surrogate", "plus-too-long", dump(with_body(MSG_IN, text="@@S@@")).replace('"@@S@@"', '"' + "a" * 2001 + '\\ud800"'))
    add("surrogate", "plus-bad-pattern", dump({**MSG_IN, "lane": "@@S@@"}).replace('"@@S@@"', '"A\\ud800"'))
    add("surrogate", "plus-wrong-direction", dump(fixture("valid", "msg.out")).replace('"answer"', '"\\ud800"'))
    add("surrogate", "plus-unknown-field", dump({**MSG_IN, "zzz": "@@S@@"}).replace('"@@S@@"', '"\\ud800"'))
    # surrogates and the cap
    add("surrogate", "escaped-pairs-fill-cap", Recipe(dump(with_body(fixture('valid', 'skill.result'), output={"k": "@@F@@"})).split('"@@F@@"')[0] + '"',
                                                       "\\ud83d\\ude00", 5400, '"}}'))

# ------------------------------------------------------------------------------------------------------- 8 numbers
def numbers_group() -> None:
    call = fixture("valid", "skill.call")
    literals = ["0", "-0", "-0.0", "0.0", "1", "-1", "1.5", "1e5", "1E5", "1e+5", "1e-5", "1E-5", "1e-999", "1e999",
                "-1e999", "0e0", "0e99999999999999999999", "1e99999999999999999999", "1e-99999999999999999999",
                "12345678" * 4, "-" + "12345678" * 4, str(2**53 + 1), "0.1e1",
                "1.7976931348623157e308", "1.7976931348623159e308", "4.9e-324", "2.5e-324", "01", "00", "-01", "+1",
                ".5", "1.", "1.e1", "0x1", "1_000", "1e", "1e+", "--1", "- 1", "-", "Infinity", "-Infinity", "NaN",
                "nan", "inf", "1,5", "1.5.5", "٣", "１", "1\u00a0", "0b1", "0o7", "1n", "1d", "0.0000000000000000000001",
                "1" + "0" * 308, "1" + "0" * 309, "-" + "0" * 400, "0" * 5]
    for literal in literals:
        add("number", f"args-{literal[:30]}", render(with_body(call, args={"k": raw(literal)})))
        add("number", f"args-array-{literal[:30]}", render(with_body(call, args={"k": raw(literal), "j": raw(literal)})))
    for digits in (4299, 4300, 4301, 5000, 20000):
        add("number", f"args-integer-{digits}-digits", render(with_body(call, args={"k": raw("9" * digits)})))
        add("number", f"args-integer-neg-{digits}-digits", render(with_body(call, args={"k": raw("-" + "9" * digits)})))
        add("number", f"args-float-{digits}-digits", render(with_body(call, args={"k": raw("9" * digits + ".5")})))
        add("number", f"args-fraction-{digits}-digits", render(with_body(call, args={"k": raw("0." + "9" * digits)})))
        add("number", f"args-exp-{digits}-digits", render(with_body(call, args={"k": raw("1e" + "9" * digits)})))
        add("number", f"seq-{digits}-digits", render({**fixture("valid", "msg.out"), "seq": raw("9" * digits)}))
    # an integer field spelled as a float/exponent and in-range integers in other spellings
    ack = fixture("valid", "ack")
    for literal in ("1", "-0", "0", "00", "0.0", "0e0", "1E2", "1e2", "1.0", "100", "9007199254740991", "9007199254740991.0",
                    "9.007199254740991e15", "9007199254740992", "1e400", "0e999999"):
        add("number", f"ack.upToSeq={literal}", render({**ack, "body": {**ack["body"], "upToSeq": raw(literal)}}))
    # v
    for literal in ("1", "1.0", "1e0", "01", "2", "0", "-1", "true", '"1"', "1.00", "10e-1"):
        add("number", f"v={literal}", render({**MSG_IN, "v": raw(literal)}))
    # float in an integer field of a non-open place, and floats that are data in open objects
    hello = fixture("valid", "hello")
    for literal in ("1.0", "1e0", "1.5"):
        add("number", f"hello.protocol={literal}", render({**hello, "body": {**hello["body"], "protocol": raw(literal)}}))
    # numbers right at the top level / alone
    for literal in ("1", "-0", "1e999", "NaN", "0.5"):
        add("number", f"alone-{literal}", literal)


# ---------------------------------------------------------------------------------------------------- 10 timestamps
def timestamps_group() -> None:
    def stamp(year: str, month_day: str = "02-29", rest: str = "T12:00:00Z") -> str:
        return f"{year}-{month_day}{rest}"

    years = ["0000", "0001", "0004", "1600", "1700", "1800", "1900", "1996", "2000", "2023", "2024", "2025", "2026",
             "2027", "2028", "2096", "2100", "2200", "2400", "3000", "9996", "9999"]
    welcome = fixture("valid", "welcome")
    approval = fixture("valid", "approval.request")
    for year in years:
        value = stamp(year)
        add("ts", f"ts-{value}", dump({**PING, "ts": value}))
        add("ts", f"welcome.serverTime-{value}", dump(with_body(welcome, serverTime=value)))
        add("ts", f"approval.expiresAt-{value}", dump(with_body(approval, expiresAt=value)))
    for month_day in ("02-28", "02-30", "02-31", "04-31", "06-31", "09-31", "11-31", "01-31", "03-32", "00-10", "13-01",
                      "01-00", "12-31", "02-29", "02-00", "2-29"):
        add("ts", f"md-{month_day}", dump({**PING, "ts": stamp("2027", month_day)}))
        add("ts", f"md-{month_day}-leap", dump({**PING, "ts": stamp("2028", month_day)}))
    for rest in ("T00:00:00Z", "T23:59:59Z", "T24:00:00Z", "T23:59:60Z", "T12:00:00.123456789Z", "T12:00:00.1234567890Z",
                 "T12:00:00.Z", "T12:00:00+14:00", "T12:00:00-14:00", "T12:00:00+14:01", "T12:00:00-13:59", "T12:00:00+00:00",
                 "T12:00:00-00:00", "T12:00:00+0000", "T12:00:00z", "t12:00:00Z", "T12:00Z", "T12:00:00", " T12:00:00Z",
                 "T12:00:00Z ", "T12:00:00Z\n", "T12:00:00Z\u2028", "T12:00:00\u200eZ", "T1:00:00Z", "T12:60:00Z"):
        for year in ("2027", "2028"):
            add("ts", f"rest-{year}-{rest!r}", dump({**PING, "ts": stamp(year, "02-28", rest)}, ascii_only=True))
        add("ts", f"feb29-nonleap-rest-{rest!r}", dump({**PING, "ts": stamp("2027", "02-29", rest)}, ascii_only=True))
    for odd in ("2027-02-29", "٢٠٢٧-02-29T12:00:00Z", "2027-02-29T12:00:00Z".replace("-", "\u2212"), "20270229T120000Z",
                "+2027-02-29T12:00:00Z", "12027-02-29T12:00:00Z", "2027-2-29T12:00:00Z", "2027-02-29t12:00:00Z",
                "2027-02-29 12:00:00Z", "2027-02-29T12:00:00Z".upper(), "0000-00-00T00:00:00Z"):
        add("ts", f"odd-{odd!r}", dump({**PING, "ts": odd}, ascii_only=True))
    # non-string timestamps
    for literal in ("null", "0", '["2027-02-29T12:00:00Z"]', "{}", "true"):
        add("ts", f"nonstring-{literal}", render({**PING, "ts": raw(literal)}))


# ------------------------------------------------------------------------------------------------------- 11 bidi
def bidi_group() -> None:
    controls = ["\u061c", "\u200e", "\u200f", "\u202a", "\u202b", "\u202c", "\u202d", "\u202e", "\u2066", "\u2067",
                "\u2068", "\u2069", "\u200b", "\u200c", "\u200d", "\u2060", "\ufeff", "\u00ad", "\u0085", "\u2028",
                "\u2029", "\u206a", "\u206f", "\u2065", "\u202f", "\u2062", "\u180e", "\ufff9", "\U000e0001", "\u034f"]
    approval = fixture("valid", "approval.request")
    clarify = fixture("valid", "clarify.request")
    out = fixture("valid", "msg.out")
    for control in controls:
        label = f"U+{ord(control):04X}"
        for escaped in (False, True):
            how = "esc" if escaped else "raw"
            add("bidi", f"summary-{label}-{how}", dump(with_body(approval, summary=f"Run{control}ls"), escaped))
            add("bidi", f"detail-{label}-{how}", dump(with_body(approval, detail=f"x{control}"), escaped))
            add("bidi", f"question-{label}-{how}", dump(with_body(clarify, question=f"{control}Which?"), escaped))
            add("bidi", f"choices-{label}-{how}", dump(with_body(clarify, choices=["ok", f"a{control}b"]), escaped))
            add("bidi", f"msg.out.text-{label}-{how}", dump(with_body(out, text=f"a{control}b"), escaped))
            add("bidi", f"approval-choice-{label}-{how}", dump(with_body(approval, choices=[f"a{control}b"]), escaped))
    # a bidi control in a key, in an unrelated card field
    add("bidi", "approval-id-has-bidi", dump(with_body(approval, approvalId="a\u202eb")))
    add("bidi", "approval-unknown-key-bidi", dump(with_body(approval, **{"su\u202emmary": "x"})))


# --------------------------------------------------------------------------------- 13 empty / whitespace / BOM / junk
def lexical_group() -> None:
    frame = dump(MSG_IN)
    pretty = json.dumps(MSG_IN, indent=2)
    junk = ["", " ", "\n", "\t", "\r\n", "  \n  ", "\ufeff", "\ufeff" + frame, "\ufeff\ufeff" + frame, frame + "\ufeff",
            "{}", "[]", "null", "0", "true", '""', '"x"', "{", "}", "{\"", "{}{}", frame + frame, frame + " x",
            frame + "x", frame + ",", frame + "\x00", frame + "\u2028", frame + "\u0085", frame + "\u00a0",
            "\u00a0" + frame, "\u2028" + frame, "\x0b" + frame, "\x0c" + frame, "\x1e" + frame, "\x00" + frame,
            frame + "\n", frame + "\r\n", " \t\r\n" + frame + " \t\r\n", pretty, pretty + "\n\n", "\n" * 100 + frame,
            frame.replace(":", " : "), frame.replace(",", " ,\n"), frame.replace("{", "{ ", 1),
            "// c\n" + frame, "/* c */" + frame, frame + "// c", "#" + frame, frame.replace('"', "'"),
            frame.replace('"v"', "v"), frame.replace(',"id"', ',,"id"'), frame.replace(',"id"', ',"id"', 1)[:-1] + ",}",
            frame.replace('"origin":"ptt"', '"origin":"ptt",'), "[" + frame + "]", '"' + frame.replace('"', '\\"') + '"',
            "\\" + frame, frame.replace("true", "True"), frame[:-1], frame[:-2], frame[1:], frame[:10], frame[:1],
            "\ufffe" + frame, "\uffff", "\ud800", "\udc00", "\ud83d\ude00", "\U0001f600", "\x00", "\x01", "\x7f",
            "\u0000{}", "{}\u0000", "{\"a\":\"\x00\"}", "{\"a\":\"\x1f\"}", "{\"a\":\"\t\"}", "{\"a\":\"\n\"}",
            "{\"a\":\"\x7f\"}", "{\"a\":\"\u0085\"}"]
    for index, text in enumerate(junk):
        add("lexical", f"junk-{index}", text)
    # control characters raw inside a string of a valid frame
    for code in (0, 1, 8, 9, 10, 12, 13, 27, 31, 32, 127, 0x85, 0x2028):
        add("lexical", f"raw-control-{code}-in-text", dump(MSG_IN).replace('"hello"', f'"a{chr(code)}b"') if '"hello"' in dump(MSG_IN) else
            dump(with_body(MSG_IN, text=f"a{chr(code)}b")))
    # escapes
    for esc in ("\\n", "\\t", "\\b", "\\f", "\\r", "\\/", '\\"', "\\\\", "\\u0041", "\\u00e9", "\\x41", "\\a", "\\'", "\\u12", "\\u", "\\U0041",
                "\\u004", "\\u00G1", "\\\n", "\\ ", "\\0", "\\v", "\\u+041", "\\u 041", "\\u-041"):
        add("lexical", f"escape-{esc!r}", dump(MSG_IN).replace('"text":"', '"text":"' + esc, 1) if '"text":"' in dump(MSG_IN) else
            dump(with_body(MSG_IN, text="x")))
    # truncated frames: a handful per fixture class
    for kind in ("valid", "codec-valid"):
        for path in sorted((FIX / kind).glob("*.json"))[:12]:
            text = dump(json.loads(path.read_text(encoding="utf-8")))
            for cut in (1, len(text) // 3, len(text) // 2, len(text) - 2, len(text) - 1):
                add("lexical", f"truncated-{kind}-{path.stem}-{cut}", text[:cut])
