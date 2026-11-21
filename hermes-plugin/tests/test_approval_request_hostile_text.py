# SPDX-License-Identifier: Apache-2.0
"""QA edge cases of the ``approval.request`` text: oversize commands and ``msg.in`` texts, the bounds of the stores,
every BMP code point between two letters, controls, bidi and format characters, NFKC forms, an option-row lookalike.
Harness: ``approval_qa_rig`` (public API only)."""

from __future__ import annotations

import json
import time
import unicodedata
from collections.abc import Iterator

import pytest
from approval_qa_rig import CHAT, SCHEMA, QaRig, make_rig, prompt, reset, respond, turn

from glasses import status_wiring
from glasses.approval_request import filter_line
from glasses.envelope_encode import encode

BAD_CATEGORIES = {"Cc", "Cf", "Cs", "Zl", "Zp"}


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> QaRig:
    return make_rig()


@pytest.mark.parametrize("size", [301, 1_000, 100_000, 2_000_000])
def test_an_oversize_command_builds_a_small_valid_frame_quickly(rig: QaRig, size: int) -> None:
    start = time.monotonic()
    prompt(rig, "ab " * (size // 3 + 1))
    (frame,) = rig.requests()
    assert time.monotonic() - start < 5.0
    assert len(frame["body"]["summary"].encode()) <= 300 and frame["body"]["summary"].endswith("…")
    assert len(frame["body"]["detail"].encode()) <= 4_000  # the whole command, or its cut start when it does not fit
    assert len(json.dumps(frame).encode()) < 6_000 and SCHEMA.is_valid(frame)


def test_an_oversize_msg_in_gives_a_for_text_of_at_most_200_bytes(rig: QaRig) -> None:
    status_wiring.note_msg_in(CHAT, "m1", "word " * 400_000)
    turn("turn_start", "m1")
    prompt(rig)
    text = rig.requests()[0]["body"]["forText"]
    assert len(text.encode()) <= 200 and text.endswith("…")


def test_the_noted_msg_in_texts_are_bounded(rig: QaRig) -> None:
    for n in range(2_000):
        status_wiring.note_msg_in(CHAT, f"m{n}", "t")
    turn("turn_start", "m0")  # evicted long ago: no forText
    prompt(rig)
    assert "forText" not in rig.requests()[0]["body"]
    turn("turn_start", "m1999")
    prompt(rig, session_key="sk-2")  # own session: one live card per session (T1.354c)
    assert rig.requests()[1]["body"]["forText"] == "t"


def test_pending_cards_are_bounded(rig: QaRig) -> None:
    for n in range(300):
        prompt(rig, f"cmd {n}", session_key=f"sk-{n}")
    assert len(rig.hub.desk._pending) <= 64
    assert respond("appr-1", "once") == "unknown"  # the oldest was evicted: fail closed, nothing resolved
    assert rig.resolved == []
    assert respond("appr-300", "once") == "accepted" and rig.resolved == [("sk-299", "once")]


def _clean(line: str) -> bool:
    return (
        all(unicodedata.category(c) not in BAD_CATEGORIES for c in line)
        and line == line.strip()
        and "  " not in line
        and "\n" not in line
    )


def test_every_bmp_code_point_between_text_is_filtered_to_a_clean_line() -> None:
    bad: list[str] = []
    for cp in range(0x10000):
        line = filter_line(f"a{chr(cp)}b", 300)
        joins = unicodedata.category(chr(cp)).startswith("M")  # a combining mark composes with its neighbour (NFKC)
        if not _clean(line) or (not joins and not (line.startswith("a") and line.endswith("b"))):
            bad.append(f"U+{cp:04X}")
    assert bad == []


def test_astral_format_and_tag_characters_are_filtered() -> None:
    for cp in (0xE0001, 0xE0020, 0xE007F, 0x1D173, 0x1BCA0, 0xF0000, 0x10FFFF):
        line = filter_line(f"a{chr(cp)}b", 300)
        assert unicodedata.category(chr(cp)) not in BAD_CATEGORIES or line == "ab"


@pytest.mark.parametrize(
    "cp",
    [
        0x00,
        0x07,
        0x08,
        0x0B,
        0x0C,
        0x1B,
        0x1F,
        0x7F,
        0x80,
        0x85,
        0x9B,
        0x9F,
        0x2028,
        0x2029,
        0x061C,
        0x200E,
        0x200F,
        0x202A,
        0x202E,
        0x2066,
        0x2069,
        0xFEFF,
    ],
)
def test_controls_and_bidi_never_reach_a_built_frame(rig: QaRig, cp: int) -> None:
    prompt(rig, f"rm{chr(cp)}x")
    (frame,) = rig.requests()
    summary = frame["body"]["summary"]
    assert chr(cp) not in summary and _clean(summary) and summary.startswith("rm") and summary.endswith("x")
    assert SCHEMA.is_valid(frame)
    encode(frame, SCHEMA)


def test_a_nfkc_compatibility_form_cannot_smuggle_a_card_glyph_or_a_line_break() -> None:
    line = filter_line("ｒｍ\u2028－ｒｆ\u3000\ufe19", 300)
    assert "\u2028" not in line and "\u3000" not in line and line.startswith("rm -rf")


def test_a_command_that_looks_like_an_option_row_is_one_line(rig: QaRig) -> None:
    prompt(rig, "ls\n\n▶ Allow once   ◆ Deny\n━━━━━━")
    summary = rig.requests()[0]["body"]["summary"]
    assert "\n" not in summary and "▶" not in summary and "◆" not in summary and "━" not in summary
