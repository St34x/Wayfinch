# SPDX-License-Identifier: Apache-2.0
"""Corpus groups about size: the frame caps (UTF-8 bytes, UTF-16 length, audio caps) and the per-field byte limits."""

from __future__ import annotations

import copy

from corpus_core import MSG_IN, Recipe, add, dump, fixture, sized, u8, with_body


# ------------------------------------------------------------------------------------------------------ 4 frame caps
def _chunk_frame() -> dict:
    return {
        "v": 1,
        "id": MSG_IN["id"],
        "type": "audio.chunk",
        "ts": MSG_IN["ts"],
        "body": {"clipId": "c1", "chunk": "AAAA"},
    }


def caps_group() -> None:
    caps_message_pad()
    caps_audio_chunk()
    caps_audio_variants()
    caps_audio_length()
    caps_multibyte()
    caps_garbage()


def caps_message_pad() -> None:
    msg_in = dump(MSG_IN)
    for total in (65534, 65535, 65536, 65537, 65538, 70000):
        add("cap", f"msg.in-pad-{total}", sized(msg_in, total))
        add("cap", f"msg.in-leadpad-{total}", Recipe(" " * 0, " ", total - u8(msg_in), msg_in))


def caps_audio_chunk() -> None:
    chunk = dump(_chunk_frame())
    for total in (32766, 32767, 32768, 32769, 32770, 40000, 65536, 65537):
        add("cap", f"audio.chunk-pad-{total}", sized(chunk, total))
    escaped_forms = {
        "key-escaped": chunk.replace('"type"', '"typ\\u0065"'),
        "value-escaped": chunk.replace('"audio.chunk"', '"audio.\\u0063hunk"'),
        "both-escaped": chunk.replace('"type"', '"t\\u0079pe"').replace('"audio.chunk"', '"\\u0061udio.chunk"'),
        "space-around-colon": chunk.replace('"type":"audio.chunk"', '"type" \n:\t "audio.chunk"'),
    }
    for label, form in escaped_forms.items():
        for total in (32768, 32769, 33000):
            add("cap", f"audio.chunk-{label}-{total}", sized(form, total))
    meeting = {
        "v": 1,
        "id": MSG_IN["id"],
        "type": "meeting.audio",
        "ts": MSG_IN["ts"],
        "body": {"meetingId": MSG_IN["id"], "seq": 0, "mime": "audio/ogg;codecs=opus", "chunk": "AAAA"},
    }
    for total in (32768, 32769):
        add("cap", f"meeting.audio-pad-{total}", sized(dump(meeting), total))


def caps_audio_variants() -> None:
    chunk_frame = _chunk_frame()
    # type spelled twice: the smaller cap wins when either is audio
    twice = '{"type":"msg.in",' + dump(chunk_frame)[1:]
    for total in (32768, 32769):
        add("cap", f"duplicate-type-audio-second-{total}", sized(twice, total))
    twice_b = dump(chunk_frame)[:-1] + ',"type":"msg.in"}'
    for total in (32768, 32769):
        add("cap", f"duplicate-type-audio-first-{total}", sized(twice_b, total))
    # the audio type mentioned only inside strings / nested keys
    nested_type = dump({**MSG_IN, "body": {**MSG_IN["body"], "x": {"type": "audio.chunk"}}})
    add("cap", "nested-type-key-32769", sized(nested_type, 32769))
    text_type = dump(with_body(MSG_IN, text='"type":"audio.chunk"'))
    add("cap", "type-text-inside-string-32769", sized(text_type, 32769))


def caps_audio_length() -> None:
    chunk_frame = _chunk_frame()
    # an audio chunk that is really big: 31744 base64 characters is the limit
    for length in (31740, 31744, 31748):
        add("cap", f"audio.chunk-{length}-chars", dump(with_body(chunk_frame, chunk="A" * length)))
        add("cap", f"audio.chunk-{length}-chars-eq", dump(with_body(chunk_frame, chunk="A" * (length - 4) + "AA==")))


def caps_multibyte() -> None:
    # multi-byte content right at the cap: a skill.result output string of 2/3/4-byte characters, padded with spaces
    result = fixture("valid", "skill.result")
    for label, char in (("2byte", "\u00e9"), ("3byte", "\u20ac"), ("4byte-raw", "\U0001f600")):
        for total in (65535, 65536, 65537):
            probe = dump(with_body(result, output={"k": ""}))
            room = total - u8(probe) - 2
            count = room // u8(char)
            head_text = dump(with_body(result, output={"k": char * count}))
            add("cap", f"result-output-{label}-{total}", sized(head_text, total))
        # UTF-16 length under the cap but bytes over it
        probe = dump(with_body(result, output={"k": ""}))
        count = (65536 - u8(probe)) // u8(char) + 1
        add(
            "cap", f"result-output-{label}-bytes-over-length-under", dump(with_body(result, output={"k": char * count}))
        )


def caps_garbage() -> None:
    # UTF-16 length over the cap
    add("cap", "len-65537-ascii-garbage", Recipe("", "x", 65537))
    add("cap", "len-65536-ascii-garbage", Recipe("", "x", 65536))
    add("cap", "len-32768-emoji-raw", Recipe("", "\U0001f600", 32768))
    add("cap", "len-16384-emoji-raw", Recipe("", "\U0001f600", 16384))
    add("cap", "len-16385-emoji-raw", Recipe("", "\U0001f600", 16385))
    add("cap", "len-21846-3byte", Recipe("", "\u20ac", 21846))
    add("cap", "len-21845-3byte", Recipe("", "\u20ac", 21845))
    add("cap", "raw-lone-surrogate-65536-bytes", Recipe('"', "\ud800", 21845, 'a"'))
    add("cap", "raw-lone-surrogate-65535-units-small", '"' + "\ud800" * 3 + '"')


# --------------------------------------------------------------------------------------------- 5 UTF-8 byte limits
LIMIT_ROWS = [
    ("msg.in", "valid", "msg.in", "text", 2048, ""),
    ("msg.out", "valid", "msg.out", "text", 2048, ""),
    ("approval.request", "valid", "approval.request", "summary", 300, ""),
    ("approval.request", "valid", "approval.request", "detail", 4000, ""),
    ("clarify.request", "valid", "clarify.request", "question", 2000, ""),
    ("clarify.response", "valid", "clarify.response", "answer", 2000, ""),
    ("meeting.hint", "valid", "meeting.hint", "text", 180, ""),
    ("error", "valid", "error", "message", 500, ""),
    ("skill.result", "valid", "skill.result", "error", 500, ""),
    ("hello", "valid", "hello", "appVersion", 64, ""),
    ("meeting.state", "valid", "meeting.state", "provider", 64, ""),
]
CHARS = {"ascii": "a", "2byte": "\u00e9", "3byte": "\u20ac", "4byte": "\U0001f600", "cjk": "\u4e2d"}


def fit(char: str, limit: int, delta: int) -> str:
    """A string of `char`s (plus ASCII filler for the remainder) of exactly limit+delta UTF-8 bytes."""
    want = limit + delta
    count, rest = divmod(want, u8(char))
    return char * count + "a" * rest


def limits_group() -> None:
    for _, kind, stem, field, limit, _ in LIMIT_ROWS:
        limit_row_cases(kind, stem, field, limit)
    limits_nested()
    limits_escapes()


def limit_row_cases(kind: str, stem: str, field: str, limit: int) -> None:
    base = fixture(kind, stem)
    for label, char in CHARS.items():
        for delta in (-1, 0, 1, 2, 3):
            value = fit(char, limit, delta)
            add("bytes", f"{stem}.{field}-{label}-{delta:+d}", dump(with_body(base, **{field: value})))
            if char == "\U0001f600" and delta in (0, 1):
                add(
                    "bytes",
                    f"{stem}.{field}-{label}-escaped-{delta:+d}",
                    dump(with_body(base, **{field: value}), ascii_only=True),
                )


def limits_nested() -> None:
    # nested fields of the limit table
    for delta in (-1, 0, 1):
        for label in ("ascii", "2byte", "4byte"):
            value = fit(CHARS[label], 4096, delta)
            ref = fixture("valid", "msg.out-long-ref")
            changed = copy.deepcopy(ref)
            changed["body"]["longRef"]["fullText"] = value
            add("bytes", f"longRef.fullText-{label}-{delta:+d}", dump(changed))
            short = fit(CHARS[label], 512, delta)
            changed = copy.deepcopy(ref)
            changed["body"]["text"] = short
            add("bytes", f"msg.out.text-with-longRef-{label}-{delta:+d}", dump(changed))
            glasses_field = fit(CHARS[label], 64, delta)
            hello = fixture("valid", "hello")
            for sub in ("model", "fw"):
                changed = copy.deepcopy(hello)
                changed["body"]["glasses"][sub] = glasses_field
                add("bytes", f"hello.glasses.{sub}-{label}-{delta:+d}", dump(changed))
            for list_stem, key, limit in (("clarify.request", "choices", 200), ("meeting.start", "prepTerms", 100)):
                base = fixture("valid", list_stem)
                changed = copy.deepcopy(base)
                changed["body"][key] = [fit(CHARS[label], limit, delta)]
                add("bytes", f"{list_stem}.{key}[]-{label}-{delta:+d}", dump(changed))


def limits_escapes() -> None:
    # escapes of every spelling decode to the same bytes
    add(
        "bytes",
        "msg.in-text-escaped-2048-ascii",
        dump(with_body(MSG_IN, text="a" * 2048), ascii_only=True).replace("aa", "\\u0061a", 50),
    )
    add(
        "bytes", "msg.in-text-pair-escaped-512-emoji", dump(with_body(MSG_IN, text="\U0001f600" * 512), ascii_only=True)
    )
    add(
        "bytes", "msg.in-text-pair-escaped-513-emoji", dump(with_body(MSG_IN, text="\U0001f600" * 513), ascii_only=True)
    )
    add(
        "bytes",
        "msg.in-text-pair-escaped-uppercase-hex",
        dump(with_body(MSG_IN, text="\U0001f600" * 500), ascii_only=True)
        .replace("ud83d", "uD83D")
        .replace("ude00", "uDE00"),
    )
    # control characters escaped count 1 byte each once decoded
    add("bytes", "msg.in-text-controls-2048", dump(with_body(MSG_IN, text="\u0001" * 2048), ascii_only=True))
    add("bytes", "msg.in-text-controls-2049", dump(with_body(MSG_IN, text="\u0001" * 2049), ascii_only=True))
    add("bytes", "msg.in-text-nul-2048", dump(with_body(MSG_IN, text="\u0000" * 2048), ascii_only=True))
    add("bytes", "msg.in-text-del-nel", dump(with_body(MSG_IN, text="\u007f\u0085\u2028\u2029"), ascii_only=True))
    add("bytes", "msg.in-text-noncharacters", dump(with_body(MSG_IN, text="\ufffe\uffff\ufdd0\U0010ffff")))
    add("bytes", "msg.in-text-bom-inside", dump(with_body(MSG_IN, text="\ufeffhi")))
