# SPDX-License-Identifier: Apache-2.0
"""T1.154: the real Hermes-facing functions of the hand-off guard against fake Hermes modules (handoff_hermes_fake.py):
the board read (task_in_scope) and the stop of the worker's own task (_stop_task). The session read is in
test_handoff_guard_session_context.py, logging and odd calls in test_handoff_guard_logging_and_odd_calls.py.
"""

from __future__ import annotations

import json
import logging

import pytest
from handoff_hermes_fake import HAND_OFF, WORKER_TASK, warnings_of
from handoff_hermes_fake import hermes as hermes

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs

# --------------------------------------------------------------------------------------------
# the board read (task_in_scope)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("subs", "expected"),
    [
        ([], False),
        ([{"platform": "glasses", "chat_id": "glasses:assistant"}], True),
        ([{"platform": "glasses", "chat_id": "glasses:doc"}], True),
        ([{"platform": "telegram"}, {"platform": "glasses"}], True),
        ([{"platform": "telegram"}], False),
        ([{"platform": "Glasses"}], False),
    ],
)
def test_worker_is_glasses_when_one_subscription_is_from_glasses(hermes, subs, expected):
    hermes.subs = subs
    assert hs.task_in_scope(WORKER_TASK) is expected
    assert hermes.connect_calls == [None] and hermes.conn.closed


def test_the_connection_is_closed_when_the_read_fails(hermes):
    hermes.list_error = OSError("database is locked")
    with pytest.raises(OSError, match="locked"):
        hs.task_in_scope(WORKER_TASK)
    assert hermes.conn.closed


@pytest.mark.parametrize("subs", [None, 7, ["glasses"], [None], [{"chat_id": "glasses:assistant"}]])
def test_a_malformed_board_answer_refuses_the_hand_off(hermes, caplog, subs):
    hermes.subs = subs
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call(*HAND_OFF) == {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
    (record,) = warnings_of(caplog)
    assert "hand-off refused" in record.getMessage() and not hermes.dispatched


def test_a_board_that_cannot_be_opened_refuses_the_hand_off(hermes):
    hermes.connect_error = PermissionError("Kanban descendants require an initialized board")
    assert hg.pre_tool_call(*HAND_OFF)["message"] == hg.UNVERIFIED_MESSAGE
    assert not hermes.dispatched


# --------------------------------------------------------------------------------------------
# blocking the worker's own task (_stop_task)
# --------------------------------------------------------------------------------------------


def test_the_task_is_blocked_with_the_native_tool_and_the_refusal_text(hermes):
    hermes.subs = [{"platform": "glasses"}]
    directive = hg.pre_tool_call(*HAND_OFF)
    assert hermes.dispatched == [("kanban_block", {"reason": directive["message"], "kind": "needs_input"})]


@pytest.mark.parametrize(
    ("answer", "stopped"),
    [
        (json.dumps({"ok": True}), True),
        ({"ok": True}, True),
        (json.dumps({"error": "x"}), False),
        (json.dumps({"ok": "true"}), False),
        (json.dumps([1]), False),
        ("null", False),
        (None, False),
    ],
)
def test_stop_task_reads_the_native_answer(hermes, answer, stopped):
    hermes.answer = answer
    assert hg._stop_task("loop-guard: r") is stopped


def test_stop_task_raises_on_an_answer_that_is_not_json(hermes):
    hermes.answer = "<html>"
    with pytest.raises(ValueError, match="Expecting"):
        hg._stop_task("loop-guard: r")


@pytest.mark.parametrize("answer", ["<html>", json.dumps({"error": "stale run"}), None])
def test_a_native_answer_that_is_not_ok_keeps_the_refusal_and_logs_once(hermes, caplog, answer):
    hermes.subs, hermes.answer = [{"platform": "glasses"}], answer
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call(*HAND_OFF)
    assert directive["message"].startswith("loop-guard: refused hand-off to work")
    stop_lines = [r.getMessage() for r in warnings_of(caplog) if "could not stop" in r.getMessage()]
    assert len(stop_lines) == 1 and WORKER_TASK in stop_lines[0]
