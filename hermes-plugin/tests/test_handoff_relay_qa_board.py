# SPDX-License-Identifier: Apache-2.0
"""T1.236 QA: acceptance tests for the relay glue, part 2 (front-desk spellings and relay sets through the hook, loops
on the board, board facts that cannot be read, what the walk counts). Part 1 and the helpers are in
test_handoff_relay_qa_glue.py. Includes the security gate's glue-level test gaps (a creator loop above a subscribed
card, a session's review tool)."""

from __future__ import annotations

import sqlite3
import sys

import pytest
from handoff_relay_board import FRONT_DESK, RELAY_KEYS, task_id
from handoff_relay_board import relay_board as relay_board

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs

from test_handoff_relay_qa_glue import (
    INVALID,
    UNVERIFIED,
    as_worker,
    ask_review,
    create,
    message,
    settings,
    tree,
)

# --------------------------------------------------------------------------------------------
# front-desk spellings, relay sets and rule 0 through the hook
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "target", ["assistant", " Assistant ", "ASSISTANT", "\tassistant\t", "assistant\n", "\x0bAssistant"]
)
def test_front_desk_spellings_are_refused_and_stop_the_worker(relay_board, monkeypatch, target):
    settings(relay_board, handoff_origin_profiles=["Assistant "])
    as_worker(monkeypatch, relay_board.chain(2))
    assert "front desk" in message(create(target)) and relay_board.dispatched == ["kanban_block"]
    assert "front desk" in message(ask_review(target))


def test_a_second_origin_profile_is_a_front_desk_too(relay_board, monkeypatch):
    settings(relay_board, handoff_origin_profiles=[FRONT_DESK, "lane"])
    as_worker(monkeypatch, relay_board.chain(2))
    assert "front desk" in message(create("Lane"))


@pytest.mark.parametrize(
    "target",
    ["assi\u017ftant", "\uff41ssistant", "a" * 65, "role\x00-b", "", None, ["assistant"], "caf\u00e9"],
    ids=repr,
)
def test_an_invalid_target_is_refused_by_rule_0_for_worker_and_session(relay_board, monkeypatch, target):
    assert create(target) == INVALID
    as_worker(monkeypatch, relay_board.chain(2))
    assert create(target) == INVALID and relay_board.dispatched == ["kanban_block"]


def test_a_relay_list_limits_both_the_worker_and_the_target(relay_board, monkeypatch):
    settings(relay_board, handoff_relay_profiles=["role-a", "role-b"])
    as_worker(monkeypatch, relay_board.chain(2))
    assert create("role-b") is None
    assert "relay profiles" in message(create("beta")) and relay_board.dispatched == ["kanban_block"]
    relay_board.profile = "beta"
    assert "relay profiles" in message(create("role-b"))


def test_a_star_with_an_except_list_refuses_both_directions(relay_board, monkeypatch):
    settings(relay_board, handoff_relay_profiles="*", handoff_relay_except=["beta"])
    as_worker(monkeypatch, relay_board.chain(2))
    assert create("role-b") is None and "relay profiles" in message(create("BETA"))
    relay_board.profile = "beta"
    assert "relay profiles" in message(create("role-b"))


def test_a_worker_outside_glasses_scope_is_not_judged_and_reads_no_facts(relay_board, monkeypatch):
    relay_board.add(1, by="default")
    relay_board.add(2, by="default", parent=1)
    monkeypatch.setattr(hs, "relay_facts", lambda *a: pytest.fail("facts read for a non-glasses worker"))
    as_worker(monkeypatch, task_id(2))
    assert create("assi\u017ftant", board="x") is None and create(FRONT_DESK) is None


def test_terminal_and_unknown_tool_rows_keep_the_strict_text_and_read_no_facts(relay_board, monkeypatch):
    as_worker(monkeypatch, relay_board.chain(2))
    monkeypatch.setattr(hs, "relay_facts", lambda *a: pytest.fail("facts read"))
    out = hg.pre_tool_call("terminal", {"command": "hermes kanban create x --assignee role-b"})
    assert message(out) == "loop-guard: refused hand-off to hermes kanban create (glasses tasks are one hop)"
    assert "unknown kanban tool" in message(hg.pre_tool_call("kanban_frobnicate", {}))
    assert "could not be read" in message(hg.pre_tool_call("terminal", {"command": 5}))
    assert hg.pre_tool_call("terminal", {"command": "ls"}) is None


@pytest.mark.parametrize("action", ["create", "update", " CREATE ", "Update"])
def test_a_relaying_worker_may_not_schedule_a_job_and_is_not_stopped(relay_board, monkeypatch, action):
    as_worker(monkeypatch, relay_board.chain(2))
    out = hg.pre_tool_call("cronjob_manage", {"action": action, "prompt": "x"})
    assert message(out) == "loop-guard: refused scheduling a job from a glasses task" and relay_board.dispatched == []
    assert hg.pre_tool_call("cronjob_manage", {"action": "list"}) is None


# --------------------------------------------------------------------------------------------
# loops on the board
# --------------------------------------------------------------------------------------------


def test_a_creator_loop_above_a_subscribed_card_is_unverified(relay_board, monkeypatch):
    """The security gate's surviving mutant: the scope check returns at the subscribed card, so only the relay walk
    can see the loop above it."""
    relay_board.add(11, parent=12)
    relay_board.add(12, parent=11)
    as_worker(monkeypatch, relay_board.add(10, parent=11, glasses=True))
    assert create() == UNVERIFIED and relay_board.dispatched == []


def test_a_card_that_names_itself_as_creator_is_unverified(relay_board, monkeypatch):
    as_worker(monkeypatch, relay_board.add(10, parent=10, glasses=True))
    assert create() == UNVERIFIED


def test_a_split_edge_loop_is_unverified(relay_board, monkeypatch):
    relay_board.add(11, parent=10, edge="from_decompose_of", glasses=True)
    as_worker(monkeypatch, relay_board.add(10, parent=11, edge="from_decompose_of", glasses=True))
    assert create() == UNVERIFIED


def test_a_creator_loop_is_unverified_for_a_review_hand_off_too(relay_board, monkeypatch):
    relay_board.add(11, parent=10)
    as_worker(monkeypatch, relay_board.add(10, parent=11, glasses=True))
    assert ask_review() == UNVERIFIED and relay_board.dispatched == []


# --------------------------------------------------------------------------------------------
# board facts that cannot be read: today's UNVERIFIED answer, never an allow and never the strict text
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("call", [create, ask_review], ids=["create", "review"])
@pytest.mark.parametrize(
    "fault", ["top-created-event", "own-created-event", "column", "events-table", "bad-decomposed", "fact-reader"]
)
def test_unreadable_facts_refuse_as_unverified_without_stopping(relay_board, monkeypatch, call, fault):
    own = relay_board.chain(3)
    if fault == "top-created-event":
        relay_board.sql("DELETE FROM task_events WHERE task_id = ? AND kind = 'created'", task_id(1))
    elif fault == "own-created-event":
        relay_board.sql("DELETE FROM task_events WHERE task_id = ? AND kind = 'created'", own)
    elif fault == "column":
        relay_board.sql("ALTER TABLE tasks DROP COLUMN created_at")
    elif fault == "events-table":
        relay_board.sql("DROP TABLE task_events")
    elif fault == "bad-decomposed":
        relay_board.add(50, by="default")
        relay_board.event(50, "decomposed", "{not json")
    else:
        monkeypatch.setattr(hs, "relay_facts", lambda *a: (_ for _ in ()).throw(sqlite3.OperationalError("locked")))
    as_worker(monkeypatch, own)
    assert call() == UNVERIFIED and relay_board.dispatched == []


def test_a_board_that_fails_on_the_second_connection_is_unverified(relay_board, monkeypatch):
    own = relay_board.chain(3)
    module = sys.modules["hermes_cli.kanban_db_connect"]
    real, calls = module.connect, []

    def flaky(board=None):
        calls.append(1)
        if len(calls) > 1:
            raise sqlite3.OperationalError("unable to open database file")
        return real(board)

    monkeypatch.setattr(module, "connect", flaky)
    as_worker(monkeypatch, own)
    assert create() == UNVERIFIED and len(calls) == 2 and relay_board.dispatched == []


def test_a_session_whose_minute_count_cannot_be_read_is_unverified(relay_board, monkeypatch):
    monkeypatch.setattr(hs, "session_minute_cards", lambda *a: (_ for _ in ()).throw(sqlite3.OperationalError("x")))
    assert create() == UNVERIFIED


def test_a_session_on_a_board_without_the_tasks_table_is_unverified(relay_board):
    relay_board.sql("DROP TABLE tasks")
    assert create() == UNVERIFIED


# --------------------------------------------------------------------------------------------
# what the walk counts, and what it must not read
# --------------------------------------------------------------------------------------------


def test_a_chain_deeper_than_the_walk_counts_as_a_full_request_for_a_review_hand_off(relay_board, monkeypatch):
    as_worker(monkeypatch, relay_board.chain(12))
    assert "at most 40 cards and reviews per request" in message(ask_review())
    assert relay_board.dispatched == ["kanban_block"]


def test_the_tree_is_counted_through_all_its_levels(relay_board, monkeypatch):
    settings(relay_board, handoff_max_hops=8, handoff_max_cards_per_request=7)
    as_worker(monkeypatch, relay_board.chain(6))
    assert create() is None  # 6 cards, 6 levels
    own = relay_board.add(7, parent=6, glasses=True)
    as_worker(monkeypatch, own)
    assert "at most 7 cards" in message(create())


def test_a_card_with_a_repeated_created_event_is_counted_once(relay_board, monkeypatch):
    settings(relay_board, handoff_max_cards_per_request=7)
    as_worker(monkeypatch, tree(relay_board, 6))
    relay_board.event(3, "created", {"creator_task_id": task_id(1)})
    relay_board.event(3, "created", {"creator_task_id": task_id(1)})
    assert create() is None  # still 6 cards


def test_a_job_outside_a_relaying_home_reads_no_board(relay_board, monkeypatch):
    settings(relay_board, **dict.fromkeys(RELAY_KEYS, ...))
    as_worker(monkeypatch, task_id(999))  # a task the board does not have: any read would be unverified
    assert hg.pre_tool_call("cronjob_manage", {"action": "create", "prompt": "x"}) is None


def test_a_session_review_tool_reads_no_board_with_relay_keys(relay_board, monkeypatch):
    monkeypatch.setattr(hs, "session_minute_cards", lambda *a: pytest.fail("a session's review call read the board"))
    assert ask_review("assistant") is None and hg.pre_tool_call("kanban_request_changes", {"reason": "r"}) is None


def test_a_job_refusal_does_not_need_the_facts(relay_board, monkeypatch):
    as_worker(monkeypatch, relay_board.chain(2))
    monkeypatch.setattr(hs, "relay_facts", lambda *a: (_ for _ in ()).throw(sqlite3.OperationalError("x")))
    out = hg.pre_tool_call("cronjob_manage", {"action": "create", "prompt": "x"})
    assert message(out) == "loop-guard: refused scheduling a job from a glasses task"


@pytest.mark.xfail(
    strict=True,
    reason="known gap (security gate I8): a created event with a NULL payload reads as 'no creator', so the card "
    "becomes a top card with a fresh budget; Hermes always writes a JSON object, so only a board rewrite reaches it",
)
def test_a_null_created_payload_in_the_middle_of_a_chain_does_not_reset_the_step_count(relay_board, monkeypatch):
    own = relay_board.chain(8)
    relay_board.sql("UPDATE task_events SET payload = NULL WHERE task_id = ? AND kind = 'created'", task_id(4))
    as_worker(monkeypatch, own)
    assert create() is not None  # any block is right (steps or unverified); today it is allowed
