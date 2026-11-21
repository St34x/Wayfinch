# SPDX-License-Identifier: Apache-2.0
"""T1.236 QA: acceptance tests for the relay glue on the WAL fake board, written from the task text (AC10, AC14, AC16,
AC20 and the unreadable-facts rule), not from the developer's tests: all-or-nothing settings, limits that come from
the settings and not from constants, per-tree and per-minute counts, loops on the board, board facts that cannot be
read, and front-desk spellings through the hook. Also the security gate's two glue-level test gaps (a creator loop
above a subscribed card, a session's review tool). Uses the developer's board helper (handoff_relay_board.py)."""

from __future__ import annotations

import itertools
import logging
import sys

import pytest
from handoff_relay_board import FRONT_DESK, RELAY_KEYS, task_id
from handoff_relay_board import relay_board as relay_board

from glasses import handoff_guard as hg
from glasses import handoff_policy as hp
from glasses import handoff_scope as hs

STRICT = "loop-guard: refused hand-off to role-b (glasses tasks are one hop)"
UNVERIFIED = {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
INVALID = {"action": "block", "message": "loop-guard: refused a hand-off to an invalid profile name"}
REQUIRED = (
    "handoff_relay_profiles",
    "handoff_max_hops",
    "handoff_max_cards_per_request",
    "handoff_max_cards_per_minute",
)


def as_worker(monkeypatch, own):
    monkeypatch.setenv("HERMES_KANBAN_TASK", own)


def create(assignee="role-b", **extra):
    return hg.pre_tool_call("kanban_create", {"title": "t", "assignee": assignee, **extra})


def ask_review(reviewer="role-b"):
    return hg.pre_tool_call("kanban_request_review", {"summary": "s", "reviewer": reviewer})


def message(verdict):
    assert verdict is not None and verdict["action"] == "block"
    return verdict["message"]


def warnings(caplog):
    return [r for r in caplog.records if r.levelno == logging.WARNING and "handoff_" in r.getMessage()]


def settings(board, **change):
    for key, value in change.items():
        if value is ...:
            board.settings.pop(key, None)
        else:
            board.settings[key] = value


def tree(board, size, *, recent=0, top=1, by="role-a"):
    """The front desk's glasses card ``top`` and ``size - 1`` cards below it; the last ``recent`` are 5 s old."""
    board.add(top, by=FRONT_DESK, glasses=True)
    for number in range(top + 1, top + size):
        young = number > top + size - 1 - recent
        board.add(number, by=by, parent=top, glasses=True, age=5 if young else 600)
    return task_id(top + 1)


# --------------------------------------------------------------------------------------------
# the settings are all or nothing
# --------------------------------------------------------------------------------------------

SUBSETS = [c for n in (1, 2, 3) for c in itertools.combinations(REQUIRED, n)]


@pytest.mark.parametrize("present", SUBSETS, ids=lambda c: "+".join(k.replace("handoff_", "") for k in c))
def test_a_partial_set_of_relay_keys_gives_no_rules_and_one_warning(relay_board, caplog, present):
    relay_board.settings = {"handoff_origin_profiles": [FRONT_DESK], **{k: RELAY_KEYS[k] for k in present}}
    with caplog.at_level(logging.WARNING):
        assert hs.relay_rules() is None and hs.relay_rules() is None
    assert len(warnings(caplog)) == 1


def test_the_full_set_gives_the_rules_and_the_except_list_only_with_a_star(relay_board, caplog):
    with caplog.at_level(logging.WARNING):
        rules = hs.relay_rules()
        assert rules == hp.RelayRules(
            hp.ProfileSet(frozenset(), everyone=True), hp.ProfileSet(frozenset({FRONT_DESK})), 6, 40, 15
        )
        settings(relay_board, handoff_relay_profiles=["Role-a", "role-b "], handoff_max_hops=8)
        got = hs.relay_rules()
        assert got is not None and got.relay.contains("role-a") and got.relay.contains("ROLE-B") and got.max_hops == 8
        settings(relay_board, handoff_relay_profiles="*", handoff_relay_except=["BETA"])
        got = hs.relay_rules()
        assert got is not None and not got.relay.contains("beta") and got.relay.contains("role-a")
    assert warnings(caplog) == []


def test_without_any_relay_key_the_rules_are_none_and_nothing_is_logged(relay_board, caplog):
    relay_board.settings = {"handoff_origin_profiles": [FRONT_DESK]}
    with caplog.at_level(logging.WARNING):
        assert hs.relay_rules() is None
    assert warnings(caplog) == []


BAD = [
    {"handoff_relay_except": ["beta"], "handoff_relay_profiles": ...},  # an except list with no relay key
    {"handoff_relay_except": []},
    {"handoff_relay_except": ["bad name"]},
    {"handoff_relay_except": ["beta", "BETA"]},
    {"handoff_relay_except": "beta"},
    {"handoff_relay_profiles": ["*"]},
    {"handoff_relay_profiles": " * "},
    {"handoff_relay_profiles": ["Role-a", "role-a"]},
    {"handoff_relay_profiles": ["role-a", 5]},
    {"handoff_relay_profiles": ["w\u00f6rter"]},
    {"handoff_relay_profiles": None},
    {"handoff_max_hops": 0},
    {"handoff_max_hops": 9},
    {"handoff_max_cards_per_request": 1001},
    {"handoff_max_cards_per_minute": 0},
    {"handoff_max_cards_per_minute": 121},
    {"handoff_max_cards_per_minute": -1},
    {"handoff_max_cards_per_request": "40"},
    {"handoff_max_hops": False},
    {"handoff_origin_profiles": []},
]


@pytest.mark.parametrize("change", BAD, ids=repr)
def test_any_invalid_value_turns_the_whole_set_off(relay_board, monkeypatch, caplog, change):
    settings(relay_board, **change)
    with caplog.at_level(logging.WARNING):
        assert hs.relay_rules() is None
        as_worker(monkeypatch, relay_board.chain(3))
        assert message(create()) == STRICT
    assert len(warnings(caplog)) == 1 and relay_board.dispatched == ["kanban_block"]


@pytest.mark.parametrize(
    ("key", "low", "high"),
    [("handoff_max_hops", 1, 8), ("handoff_max_cards_per_request", 1, 1000), ("handoff_max_cards_per_minute", 1, 120)],
)
def test_the_bounds_of_the_limits_are_inclusive(relay_board, caplog, key, low, high):
    with caplog.at_level(logging.WARNING):
        for value in (low, high):
            settings(relay_board, **{key: value})
            rules = hs.relay_rules()
            assert rules is not None
        for value in (low - 1, high + 1):
            settings(relay_board, **{key: value})
            assert hs.relay_rules() is None
    assert len(warnings(caplog)) == 1


def test_the_warning_is_once_per_process_across_different_invalid_values_and_names_no_value(relay_board, caplog):
    with caplog.at_level(logging.WARNING):
        settings(relay_board, handoff_max_hops="SECRETVALUE")
        hs.relay_rules()
        settings(relay_board, handoff_max_hops=6, handoff_relay_profiles=["SECRETNAME", "SECRETNAME"])
        hs.relay_rules()
        settings(relay_board, handoff_relay_profiles="*")
        assert hs.relay_rules() is not None  # a fixed config works again
    found = warnings(caplog)
    assert len(found) == 1 and "SECRET" not in found[0].getMessage()


def test_a_config_that_cannot_be_read_refuses_as_unverified(relay_board, monkeypatch):
    as_worker(monkeypatch, relay_board.chain(3))

    def broken(fail_closed=False):
        raise RuntimeError("config.yaml is damaged")

    monkeypatch.setattr(sys.modules["hermes_cli.config_effective"], "load_user_config_effective", broken)
    assert create() == UNVERIFIED and relay_board.dispatched == []


# --------------------------------------------------------------------------------------------
# the limits come from the settings
# --------------------------------------------------------------------------------------------


def test_the_limits_of_the_settings_move_the_boundaries(relay_board, monkeypatch):
    settings(relay_board, handoff_max_hops=3, handoff_max_cards_per_request=7, handoff_max_cards_per_minute=4)
    relay_board.chain(3)
    as_worker(monkeypatch, task_id(2))
    assert create() is None  # step 2 of 3
    as_worker(monkeypatch, task_id(3))
    assert "at most 3 steps" in message(create()) and relay_board.dispatched == ["kanban_block"]


def test_the_request_and_minute_limits_of_the_settings_apply(relay_board, monkeypatch):
    settings(relay_board, handoff_max_cards_per_request=7, handoff_max_cards_per_minute=4)
    as_worker(monkeypatch, tree(relay_board, 6, recent=3))
    assert create() is None
    relay_board.add(7, parent=1, glasses=True, age=5)  # 7th card and 4th recent card: the minute rule is first
    assert "at most 7 cards" in message(create()) and relay_board.dispatched == ["kanban_block"]


# --------------------------------------------------------------------------------------------
# per tree and per minute
# --------------------------------------------------------------------------------------------


def test_the_card_limit_is_per_tree(relay_board, monkeypatch):
    big_worker = tree(relay_board, 40, top=1)
    small_worker = tree(relay_board, 3, top=100)
    as_worker(monkeypatch, small_worker)
    assert create() is None  # 43 cards on the board, 3 in this tree
    as_worker(monkeypatch, big_worker)
    assert "at most 40 cards" in message(create()) and relay_board.dispatched == ["kanban_block"]


def test_the_minute_limit_of_a_worker_counts_its_own_tree_only_and_only_the_last_60_seconds(relay_board, monkeypatch):
    settings(relay_board, handoff_max_cards_per_request=200)
    mine = tree(relay_board, 20, recent=13, top=1)
    tree(relay_board, 30, recent=30, top=100)  # another request, busy
    relay_board.add(60, parent=1, glasses=True, age=65)  # just outside the minute
    as_worker(monkeypatch, mine)
    assert create() is None  # 13 recent cards
    relay_board.add(61, parent=1, glasses=True, age=55)
    assert create() is None  # 14
    relay_board.add(62, parent=1, glasses=True, age=55)
    assert "at most 15 new cards per minute" in message(create())
    assert relay_board.dispatched == []  # not stopped: the worker may try again later


def test_review_events_count_for_the_minute_too(relay_board, monkeypatch):
    settings(relay_board, handoff_max_cards_per_request=200)
    as_worker(monkeypatch, tree(relay_board, 7, recent=6))
    for _ in range(7):
        relay_board.event(2, "review_requested", {}, age=5)
    assert create() is None  # 6 + 7 = 13 recent
    relay_board.event(3, "changes_requested", {}, age=5)
    assert create() is None  # 14
    relay_board.event(3, "review_requested", {}, age=65)  # too old for the minute
    assert create() is None
    relay_board.event(3, "review_requested", {}, age=5)
    assert "per minute" in message(ask_review()) and relay_board.dispatched == []


def test_a_session_counts_the_front_desk_cards_of_the_last_minute_by_creator(relay_board):
    for n in range(14):
        relay_board.add(n + 1, by=FRONT_DESK if n % 2 else " Assistant", session=f"s{n}", age=5)
    for n in range(30):
        relay_board.add(100 + n, by="role-a", age=5)  # not the front desk
        relay_board.add(200 + n, by=FRONT_DESK, age=65)  # too old
    assert create() is None
    relay_board.add(300, by=FRONT_DESK, session=None, age=5)
    assert "at most 15 new cards per minute" in message(create())
    assert relay_board.dispatched == []


def test_a_session_target_in_the_origin_set_and_extra_keys_are_refused(relay_board):
    assert "front desk" in message(create("Assistant"))
    assert "board" in message(create(board="other"))
    assert "parents" in message(create(parents=[task_id(1)]))
    assert create(parents=[]) is None and create("beta", triage=True) is None
    assert relay_board.dispatched == []


def test_a_session_review_tool_is_not_touched_by_the_relay_keys(relay_board):
    """The security gate's surviving mutant, at the hook: the same answer with and without the relay keys."""
    answers = [ask_review(r) for r in ("role-b", "assistant", "assi\u017ftant")]
    settings(relay_board, **dict.fromkeys(RELAY_KEYS, ...))
    assert answers == [ask_review(r) for r in ("role-b", "assistant", "assi\u017ftant")]
