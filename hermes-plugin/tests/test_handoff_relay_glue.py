# SPDX-License-Identifier: Apache-2.0
"""T1.236: the relay glue of the hand-off guard (layer 2b) on a WAL fake board: the five handoff_* settings, the facts
read from the board (steps up the creator chain, cards and reviews of the request tree, the last minute, auto-split
pieces), the session's minute count, scheduled jobs, and the fail-closed paths. The fake board is
handoff_relay_board.py."""

from __future__ import annotations

import json
import logging
import math
import sys

import pytest
from handoff_relay_board import FRONT_DESK, RELAY_KEYS, task_id
from handoff_relay_board import relay_board as relay_board

from glasses import handoff_guard as hg

STRICT = "loop-guard: refused hand-off to role-b (glasses tasks are one hop)"
UNVERIFIED = {"action": "block", "message": hg.UNVERIFIED_MESSAGE}


def as_worker(monkeypatch, own):
    monkeypatch.setenv("HERMES_KANBAN_TASK", own)


def create(assignee="role-b", **extra):
    return hg.pre_tool_call("kanban_create", {"title": "t", "assignee": assignee, **extra})


def relay_warnings(caplog):
    return [r for r in caplog.records if r.name.startswith("glasses.") and "handoff_" in r.getMessage()]


# --------------------------------------------------------------------------------------------
# the settings (AC10, AC20)
# --------------------------------------------------------------------------------------------


def test_without_relay_keys_a_relay_gets_the_strict_refusal(relay_board, monkeypatch, caplog):
    relay_board.settings = {"handoff_origin_profiles": [FRONT_DESK]}
    as_worker(monkeypatch, relay_board.chain(3))
    with caplog.at_level(logging.WARNING):
        assert create() == {"action": "block", "message": STRICT}
    assert relay_board.dispatched == ["kanban_block"] and relay_warnings(caplog) == []


@pytest.mark.parametrize(
    "change",
    [
        {"handoff_max_hops": None},
        {"handoff_max_hops": "6"},
        {"handoff_max_hops": 6.0},
        {"handoff_max_hops": 9},
        {"handoff_max_hops": math.nan},
        {"handoff_max_hops": math.inf},
        {"handoff_max_hops": "1e0"},
        {"handoff_max_cards_per_request": 0},
        {"handoff_max_cards_per_minute": 121},
        {"handoff_max_cards_per_minute": True},
        {"handoff_relay_profiles": "role-a, role-b"},
        {"handoff_relay_profiles": ["role-a", "role-a"]},
        {"handoff_relay_profiles": []},
        {"handoff_relay_except": ["beta"], "handoff_relay_profiles": ["role-a"]},
        {"handoff_max_hops": ...},
    ],
    ids=repr,
)
def test_an_invalid_setting_keeps_the_strict_rule_with_one_warning_per_process(
    relay_board, monkeypatch, caplog, change
):
    for key, value in change.items():
        if value is ...:
            del relay_board.settings[key]
        else:
            relay_board.settings[key] = value
    as_worker(monkeypatch, relay_board.chain(3))
    with caplog.at_level(logging.WARNING):
        assert create() == {"action": "block", "message": STRICT}
        assert create() == {"action": "block", "message": STRICT}
    found = relay_warnings(caplog)
    assert len(found) == 1 and "strict rule" in found[0].getMessage()
    assert "Infinity" not in found[0].getMessage() and "role-a" not in found[0].getMessage()


def test_relay_keys_without_an_origin_setting_keep_the_strict_rule(relay_board, monkeypatch, caplog):
    relay_board.settings = dict(RELAY_KEYS)
    relay_board.add(1, by=FRONT_DESK, glasses=True)
    as_worker(monkeypatch, relay_board.add(2, parent=1, glasses=True))
    with caplog.at_level(logging.WARNING):
        assert create() == {"action": "block", "message": STRICT}
    assert any("handoff_origin_profiles" in r.getMessage() for r in relay_warnings(caplog))


def test_a_malformed_origin_setting_refuses_as_unverified(relay_board, monkeypatch):
    relay_board.settings["handoff_origin_profiles"] = "assistant,lane"
    as_worker(monkeypatch, relay_board.chain(3))
    assert create() == UNVERIFIED


# --------------------------------------------------------------------------------------------
# steps up the chain (AC10, AC14)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("length", [1, 3, 5])
def test_a_relay_inside_the_steps_is_allowed(relay_board, monkeypatch, length):
    as_worker(monkeypatch, relay_board.chain(length))
    assert create() is None and relay_board.dispatched == []


@pytest.mark.parametrize("length", [6, 8, 9, 12])
def test_a_relay_from_the_sixth_step_or_deeper_is_refused_and_stops_the_task(relay_board, monkeypatch, length):
    as_worker(monkeypatch, relay_board.chain(length))
    verdict = create()
    assert verdict == {
        "action": "block",
        "message": "loop-guard: refused hand-off to role-b: at most 6 steps from the front desk",
    }
    assert relay_board.dispatched == ["kanban_block"]


def test_a_missing_created_event_up_the_chain_refuses_as_unverified(relay_board, monkeypatch):
    own = relay_board.chain(4)
    relay_board.sql("DELETE FROM task_events WHERE task_id = ? AND kind = 'created'", task_id(2))
    as_worker(monkeypatch, own)
    assert create() == UNVERIFIED and relay_board.dispatched == []


def test_a_piece_split_from_the_fifth_step_is_the_sixth_and_cannot_relay(relay_board, monkeypatch):
    relay_board.chain(5)
    relay_board.add(6, by="default", parent=5, edge="from_decompose_of", glasses=True)
    relay_board.event(5, "decomposed", {"child_ids": [task_id(6)], "root_assignee": "role-a"})
    as_worker(monkeypatch, task_id(6))
    assert "at most 6 steps" in create()["message"]


def test_a_piece_split_from_the_fourth_step_may_relay(relay_board, monkeypatch):
    relay_board.chain(4)
    relay_board.add(5, by="default", parent=4, edge="from_decompose_of", glasses=True)
    relay_board.event(4, "decomposed", {"child_ids": [task_id(5)]})
    as_worker(monkeypatch, task_id(5))
    assert create() is None


@pytest.mark.parametrize(
    "damage",
    [
        "both-edges",  # creator_task_id and from_decompose_of on one card: lineage conflict
        "listed-without-edge",  # a piece a decomposed event lists, without its edge: never a fresh top card
        "unreadable-decomposed",  # a decomposed event that does not list ids
        "non-text-edge",
    ],
)
def test_a_damaged_lineage_refuses_as_unverified(relay_board, monkeypatch, damage):
    relay_board.add(1, by=FRONT_DESK, glasses=True)
    payload = {
        "both-edges": {"creator_task_id": task_id(1), "from_decompose_of": task_id(1)},
        "listed-without-edge": {"by": "default"},
        "unreadable-decomposed": {"creator_task_id": task_id(1)},
        "non-text-edge": {"creator_task_id": 7},
    }[damage]
    relay_board.add(2, glasses=True)
    relay_board.sql("UPDATE task_events SET payload = ? WHERE task_id = ?", json.dumps(payload), task_id(2))
    if damage == "listed-without-edge":
        relay_board.event(1, "decomposed", {"child_ids": [task_id(2)]})
    if damage == "unreadable-decomposed":
        relay_board.event(1, "decomposed", "{not json")
    as_worker(monkeypatch, task_id(2))
    assert create() == UNVERIFIED


# --------------------------------------------------------------------------------------------
# cards and reviews of the request tree, and the last minute (AC10, AC14, AC16)
# --------------------------------------------------------------------------------------------


def tree(board, cards, *, recent=0):
    """The front desk's card 1, the worker's card 2 under it, and ``cards`` cards in all; ``recent`` of them new."""
    board.add(1, by=FRONT_DESK, glasses=True)
    for number in range(2, cards + 1):
        board.add(number, parent=1 if number < 4 else 2, glasses=True, age=10 if number > cards - recent else 600)
    return task_id(2)


def test_the_fortieth_card_of_a_tree_is_refused_and_stops_the_task(relay_board, monkeypatch):
    as_worker(monkeypatch, tree(relay_board, 39))
    assert create() is None
    relay_board.add(40, parent=2, glasses=True)
    assert "at most 40 cards and reviews per request" in create()["message"]
    assert relay_board.dispatched == ["kanban_block"]


def test_an_auto_split_piece_counts_in_its_root_tree(relay_board, monkeypatch):
    own = tree(relay_board, 39)
    relay_board.add(40, by="default", parent=3, edge="from_decompose_of", glasses=True)
    relay_board.event(3, "decomposed", {"child_ids": [task_id(40)]})
    as_worker(monkeypatch, own)
    assert "at most 40 cards" in create()["message"]


def test_review_events_count_toward_the_request(relay_board, monkeypatch):
    as_worker(monkeypatch, tree(relay_board, 2))
    for _ in range(18):
        relay_board.event(2, "review_requested", {})
        relay_board.event(2, "changes_requested", {})
    relay_board.event(2, "review_requested", {})
    assert create() is None  # 2 cards and 37 reviews
    relay_board.event(2, "changes_requested", {})
    verdict = hg.pre_tool_call("kanban_request_review", {"summary": "s", "reviewer": "role-b"})
    assert "at most 40 cards and reviews" in verdict["message"]
    assert relay_board.dispatched == ["kanban_block"]


def test_the_fifteenth_new_card_of_a_minute_is_refused_without_stopping(relay_board, monkeypatch):
    as_worker(monkeypatch, tree(relay_board, 20, recent=14))
    assert create() is None
    relay_board.add(21, parent=2, glasses=True, age=5)
    assert "at most 15 new cards per minute" in create()["message"]
    assert relay_board.dispatched == []


def test_parents_must_be_cards_of_the_own_tree(relay_board, monkeypatch):
    own = tree(relay_board, 3)
    relay_board.add(30, by="beta")  # another request
    as_worker(monkeypatch, own)
    assert create(parents=[own, task_id(3)]) is None
    assert "argument parents" in create(parents=[task_id(30)])["message"] and relay_board.dispatched == []


def test_a_terminal_hand_off_keeps_its_strict_refusal_and_reads_no_facts(relay_board, monkeypatch):
    own = relay_board.chain(3)
    relay_board.sql("DROP TABLE task_events")  # facts would be unreadable
    as_worker(monkeypatch, own)
    verdict = hg.pre_tool_call("terminal", {"command": "hermes kanban create x --assignee role-b"})
    assert verdict["message"] == "loop-guard: refused hand-off to hermes kanban create (glasses tasks are one hop)"


# --------------------------------------------------------------------------------------------
# glasses session (AC16) and scheduled jobs (AC19)
# --------------------------------------------------------------------------------------------


def test_a_session_counts_the_front_desk_cards_of_any_session_in_the_last_minute(relay_board):
    relay_board.profile = FRONT_DESK
    for number in range(1, 15):
        relay_board.add(number, by=FRONT_DESK, age=20, session=["s1", "s2", None][number % 3])
    relay_board.add(50, by=FRONT_DESK, age=120, session="s1")  # older than a minute
    relay_board.add(51, by="role-a", age=5, session="s1")  # not the front desk's
    assert create() is None
    relay_board.add(15, by=FRONT_DESK, age=1, session="s3")
    verdict = create()
    assert "at most 15 new cards per minute" in verdict["message"] and relay_board.dispatched == []
    assert "front desk" in create(FRONT_DESK)["message"]


def test_a_session_without_relay_keys_reads_no_board(relay_board):
    relay_board.settings = {"handoff_origin_profiles": [FRONT_DESK]}
    relay_board.profile = FRONT_DESK
    relay_board.sql("DROP TABLE tasks")
    assert create() is None


def test_without_a_hermes_config_reader_a_session_keeps_the_t1154_rules(relay_board):
    relay_board.patch.setitem(sys.modules, "hermes_cli.config_effective", None)  # the import raises ImportError
    relay_board.profile = FRONT_DESK
    relay_board.sql("DROP TABLE tasks")
    assert create() is None and "own profile" in create(FRONT_DESK)["message"]


@pytest.mark.parametrize(("keys", "refused"), [(True, True), (False, False)])
def test_a_glasses_worker_schedules_a_job_only_without_relay_keys(relay_board, monkeypatch, keys, refused):
    if not keys:
        relay_board.settings = {"handoff_origin_profiles": [FRONT_DESK]}
    as_worker(monkeypatch, relay_board.chain(2))
    verdict = hg.pre_tool_call("cronjob_manage", {"action": "create", "schedule": "1m", "prompt": "p"})
    expected = {"action": "block", "message": "loop-guard: refused scheduling a job from a glasses task"}
    assert verdict == (expected if refused else None) and relay_board.dispatched == []
    assert hg.pre_tool_call("cronjob_manage", {"action": "list"}) is None


def test_a_non_glasses_worker_schedules_a_job(relay_board, monkeypatch):
    as_worker(monkeypatch, relay_board.add(1, by="beta"))
    assert hg.pre_tool_call("cronjob_manage", {"action": "create"}) is None
