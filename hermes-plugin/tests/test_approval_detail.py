# SPDX-License-Identifier: Apache-2.0
"""A command whose one-line form does not fit ``summary`` (300 B): ``detail`` carries the whole command as filtered
display lines (line breaks kept; bidi, zero-width and other control characters removed) when it fits 4000 B; a command
that does not fit is deny-only (``choices`` ``["deny"]``, ``detail`` its cut start) and a ``once`` answer resolves
``deny``. A command whose one-line form fits: no ``detail``. Through the hook, the outbox frame and the answer."""

from __future__ import annotations

from collections.abc import Iterator
from typing import Any

import pytest
from approval_rig import SCHEMA, Rig, ask, make_rig, reset

from glasses import status_wiring
from glasses.approval_request import DETAIL_MAX, SUMMARY_MAX, filter_block, full_detail


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture(name="rig")
def _rig_fixture() -> Rig:
    return make_rig()


def _body(rig: Rig) -> dict[str, Any]:
    (frame,) = rig.requests()
    assert SCHEMA.is_valid(frame)
    return frame["body"]


def _answer(rig: Rig, choice: str) -> str:
    body = {"approvalId": _body(rig)["approvalId"], "choice": choice, "via": "phone"}
    return status_wiring.answer(("assistant",), body)  # type: ignore[arg-type]


def test_a_short_command_has_no_detail_and_keeps_once(rig: Rig) -> None:
    ask(rig, "x" * SUMMARY_MAX)
    body = _body(rig)
    assert "detail" not in body and body["summary"] == "x" * SUMMARY_MAX and body["choices"] == ["deny", "once"]


def test_a_multi_line_command_that_fits_one_line_has_no_detail(rig: Rig) -> None:
    ask(rig, "cd /srv\nmake test")
    assert "detail" not in _body(rig) and _body(rig)["summary"] == "cd /srv make test"


def test_a_cut_summary_carries_the_whole_filtered_command_in_detail_and_keeps_once(rig: Rig) -> None:
    lines = [f"echo step-{n} " + "a" * 40 for n in range(12)]
    hostile = "\u202erm -rf /\u202c \u200bhidden\x07bell\r\n" + "\n".join(lines) + "   \n\n"
    ask(rig, hostile)
    body = _body(rig)
    assert len(body["summary"].encode()) <= SUMMARY_MAX and body["summary"].endswith("…")
    assert body["detail"] == "rm -rf / hidden bell\n" + "\n".join(lines)
    assert body["choices"] == ["deny", "once"]
    assert not any(ch in body["detail"] for ch in "\u202e\u202c\u200b\x07\r")
    assert _answer(rig, "once") == "accepted" and rig.decided == [(hostile, "once")]


def test_a_command_of_exactly_4000_bytes_is_whole_in_detail(rig: Rig) -> None:
    command = ("ab\n" * 1334)[: DETAIL_MAX - 1] + "z"
    assert len(command.encode()) == DETAIL_MAX
    ask(rig, command)
    body = _body(rig)
    assert body["detail"] == command and body["choices"] == ["deny", "once"]


def test_a_command_over_4000_bytes_is_deny_only_with_its_cut_start_in_detail(rig: Rig) -> None:
    command = ("ab\n" * 1334)[:DETAIL_MAX] + "z"
    assert len(command.encode()) == DETAIL_MAX + 1
    ask(rig, command)
    body = _body(rig)
    assert body["choices"] == ["deny"]
    assert len(body["detail"].encode()) <= DETAIL_MAX and body["detail"].endswith("…")
    assert body["detail"].startswith("ab\nab\n")


@pytest.mark.parametrize("size", [4_001, 20_000, 2_000_000])
def test_a_once_answer_to_a_deny_only_card_resolves_deny(rig: Rig, size: int) -> None:
    ask(rig, "x" * size)
    assert _body(rig)["choices"] == ["deny"]
    assert _answer(rig, "once") == "unoffered_denied"
    assert [choice for _command, choice in rig.decided] == ["deny"]


def test_full_detail_counts_the_filtered_text_not_the_raw_one() -> None:
    zero_width = "\u200b" * 5_000  # 15000 raw bytes, dropped by the filter
    assert full_detail("a" * 301 + zero_width) == ("a" * 301, True)
    assert full_detail("a" * 300 + zero_width) is None


def test_filter_block_keeps_line_breaks_and_trims_each_line() -> None:
    assert filter_block("a  \t\nb\u2066c\u2069  \n\n", 100) == "a\nbc"
    assert filter_block("é" * 10, 9) == "ééé…"
