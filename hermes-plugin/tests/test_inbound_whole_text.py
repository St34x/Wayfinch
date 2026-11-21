# SPDX-License-Identifier: Apache-2.0
"""A ``msg.in`` text of any length (T1.454): no 2000-byte cut; a text over one frame's 2048 bytes arrives as parts
(``part``/``partOf``/``final``) that ``glasses.inbound`` joins in order, once, before the agent. A missing or
out-of-order part refuses the text cleanly (``parts_broken``, ``corr`` = part 0's id) and hands nothing on."""

from __future__ import annotations

import contextlib
import copy
import json
from typing import Any

from server_helpers import MSG_IN, SCHEMA

from glasses import inbound
from glasses.envelope import decode
from glasses.envelope_rules import BYTE_LIMITS

from test_inbound import DEVICE, build, route, ulid

PART_BYTES = 2048


def split(text: str, size: int = PART_BYTES) -> list[str]:
    """*text* in parts of at most *size* UTF-8 bytes, never inside a code point (the phone's rule)."""
    parts, cur, used = [], [], 0
    for ch in text:
        n = len(ch.encode("utf-8"))
        if used + n > size:
            parts.append("".join(cur))
            cur, used = [], 0
        cur.append(ch)
        used += n
    parts.append("".join(cur))
    return parts


def frames(text: str, base: int = 100) -> list[Any]:
    """The schema-valid ``msg.in`` frames of *text*: one frame when it fits, else parts."""
    chunks = split(text)
    out = []
    for i, chunk in enumerate(chunks):
        frame = copy.deepcopy(MSG_IN)
        frame["id"], frame["body"]["text"] = ulid(base + i), chunk
        if len(chunks) > 1:
            frame["body"]["part"] = i
            if i:
                frame["body"]["partOf"] = ulid(base)
            if i < len(chunks) - 1:
                frame["body"]["final"] = False
        assert SCHEMA.is_valid(frame), i
        out.append(frame)
    return out


def test_no_2000_byte_cut_of_msg_in_text_is_left():
    assert ("msg.in", "text", 2000) not in BYTE_LIMITS
    assert ("msg.in", "text", PART_BYTES) in BYTE_LIMITS  # one frame's part, like msg.out


def test_a_frame_of_2048_bytes_decodes_and_reaches_the_agent_whole():
    frame = copy.deepcopy(MSG_IN)
    frame["body"]["text"] = "ж" * 1024  # 2048 B, over the old 2000-byte cut
    assert decode(json.dumps(frame, ensure_ascii=False), SCHEMA)
    router, rec, _ = build()
    assert route(router, frame) == inbound.HANDED_ON
    assert rec.delivered[0][0].text == "ж" * 1024


def test_a_10000_byte_text_in_parts_is_joined_once_in_order():
    text = "".join(f"{i:05d}ж€😀 " for i in range(800))
    assert len(text.encode("utf-8")) > 10_000
    router, rec, _ = build()
    parts = frames(text)
    assert len(parts) > 4
    outcomes = [route(router, f) for f in parts]
    assert outcomes == [inbound.PART_HELD] * (len(parts) - 1) + [inbound.HANDED_ON]
    ((got, _),) = rec.delivered
    assert got.text == text and got.message_id == parts[0]["id"] and rec.refused == []


def test_a_200000_byte_text_is_joined_whole():
    text = "abcdefghij" * 20_000
    router, rec, _ = build()
    for f in frames(text):
        route(router, f)
    assert [t.text for t, _ in rec.delivered] == [text]


def test_a_repeated_part_is_a_duplicate_and_the_text_is_handed_on_once():
    parts = frames("x" * 5000)
    router, rec, _ = build()
    assert route(router, parts[0]) == inbound.PART_HELD
    assert route(router, parts[0]) == inbound.DUPLICATE
    for f in parts[1:]:
        route(router, f)
    for f in parts:
        assert route(router, f) == inbound.DUPLICATE
    assert len(rec.delivered) == 1 and rec.refused == []


def test_an_out_of_order_part_refuses_the_text_and_hands_nothing_on():
    parts = frames("y" * 7000)
    router, rec, _ = build()
    route(router, parts[0])
    assert route(router, parts[2]) == "parts_broken"
    assert route(router, parts[1]) == "parts_broken"  # the text is gone: a later part has nothing to continue
    assert rec.delivered == []
    assert {r[1] for r in rec.refused} == {"parts_broken"} and {r[3] for r in rec.refused} == {parts[0]["id"]}


def test_a_missing_last_part_then_a_new_text_refuses_the_open_one_and_takes_the_new():
    parts = frames("z" * 5000)
    router, rec, _ = build()
    route(router, parts[0])
    route(router, parts[1])
    new = frames("hello", base=300)[0]
    assert route(router, new) == inbound.HANDED_ON
    assert [t.text for t, _ in rec.delivered] == ["hello"]
    assert rec.refused == [(DEVICE, "parts_broken", inbound.PARTS_BROKEN.message, parts[0]["id"])]


def test_a_refused_text_can_be_sent_again_with_the_same_ids():
    parts = frames("q" * 5000)
    router, rec, _ = build()
    route(router, parts[0])
    route(router, parts[2])  # out of order: refused, ids released
    for f in parts:
        route(router, f)
    assert [t.text for t, _ in rec.delivered] == ["q" * 5000]


def test_a_part_without_an_open_text_is_refused_with_its_part_of():
    parts = frames("w" * 5000)
    router, rec, _ = build()
    assert route(router, parts[1]) == "parts_broken"
    assert rec.refused == [(DEVICE, "parts_broken", inbound.PARTS_BROKEN.message, parts[0]["id"])]
    assert rec.delivered == []


def test_part_fields_that_disagree_are_refused():
    router, rec, _ = build()
    bad = copy.deepcopy(MSG_IN)
    bad["body"]["final"] = False  # final false without part
    assert route(router, bad) == "parts_broken" and rec.delivered == []
    zero_with_of = frames("v" * 5000, base=400)[0]
    zero_with_of["body"]["partOf"] = ulid(1)
    assert route(router, zero_with_of) == "parts_broken"


def test_parts_of_two_devices_do_not_mix():
    a, b = frames("A" * 5000, base=500), frames("B" * 5000, base=600)
    router, rec, _ = build()
    for fa, fb in zip(a, b, strict=True):
        route(router, fa, device="dev-a")
        route(router, fb, device="dev-b")
    assert sorted(t.text for t, _ in rec.delivered) == ["A" * 5000, "B" * 5000]


def test_a_revoked_device_loses_its_open_text():
    parts = frames("r" * 5000)
    router, rec, _ = build()
    route(router, parts[0])
    router.forget(DEVICE)
    assert route(router, parts[1]) == "parts_broken"  # nothing open any more
    assert rec.delivered == []


def test_a_failed_hand_on_releases_every_part_id():
    parts = frames("f" * 5000)
    router, rec, _ = build()
    rec.fail = True
    for f in parts[:-1]:
        route(router, f)
    with contextlib.suppress(RuntimeError):
        route(router, parts[-1])
    rec.fail = False
    for f in parts:
        route(router, f)
    assert [t.text for t, _ in rec.delivered] == ["f" * 5000]
