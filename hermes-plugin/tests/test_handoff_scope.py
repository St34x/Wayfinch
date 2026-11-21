# SPDX-License-Identifier: Apache-2.0
"""T1.154: which workers are in glasses scope (own subscription, creator profile, creator chain), on the fake board of
handoff_board_fake.py. The origin setting is in test_handoff_scope_origin_setting.py, the canary and the other
sessions in test_handoff_scope_canary.py; the live test (test_handoff_guard_live.py) asks the same questions of the
pinned Hermes.
"""

from __future__ import annotations

import json

import pytest
from handoff_board_fake import FRONT_DESK, HAND_OFF, chain, opened
from handoff_board_fake import board as board

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs


def test_the_fake_board_is_in_wal_mode_like_the_live_one(board):
    with opened(board.path) as conn:
        assert conn.execute("PRAGMA journal_mode").fetchone() == ("wal",)


# --------------------------------------------------------------------------------------------
# the scope a worker cannot switch (acceptance 9, 10)
# --------------------------------------------------------------------------------------------


def test_the_own_subscription_anchors_the_scope(board):
    board.add("t_worker", glasses=True)
    assert hs.task_in_scope("t_worker") is True


def test_a_worker_that_removed_its_subscription_stays_in_scope_by_its_creator_profile(board):
    board.add("t_worker", created_by=FRONT_DESK, glasses=True)
    board.unsubscribe("t_worker")
    assert hs.task_in_scope("t_worker") is True
    assert hg.pre_tool_call(*HAND_OFF)["message"].startswith("loop-guard: refused hand-off to work")
    assert board.dispatched == ["kanban_block"]


@pytest.mark.parametrize("created_by", [" Assistant ", "ASSISTANT"])
def test_the_creator_profile_is_compared_without_case_and_blanks(board, created_by):
    board.add("t_worker", created_by=created_by)
    assert hs.task_in_scope("t_worker") is True


def test_a_pipeline_card_of_another_profile_is_not_in_scope(board):
    board.add("t_worker", created_by="default")
    assert hs.task_in_scope("t_worker") is False
    assert hg.pre_tool_call(*HAND_OFF) is None and not board.dispatched


def test_a_card_made_by_a_tool_of_a_guarded_worker_is_guarded_through_the_creator_chain(board):
    board.add("t_parent", glasses=True)
    board.add("t_worker", created_by="work", creator="t_parent")
    board.add("t_leaf", created_by="work", creator="t_worker")
    assert hs.task_in_scope("t_leaf") is True
    assert hs.task_in_scope("t_worker") is True


def test_a_card_made_by_the_command_line_has_no_creator_chain(board):
    """Known gap by design: the CLI records no ``creator_task_id`` (the terminal tool scrubs the task variable)."""
    board.add("t_parent", glasses=True)
    board.add("t_worker", created_by="work", creator=None)
    assert hs.task_in_scope("t_worker") is False


def test_the_chain_is_followed_for_eight_ancestors(board):
    chain(board, 9, glasses_at=8)
    assert hs.task_in_scope("t0") is True


def test_a_chain_without_an_anchor_that_ends_within_the_depth_is_not_in_scope(board):
    chain(board, 9)
    assert hs.task_in_scope("t0") is False


@pytest.mark.parametrize("length", [10, 25])
def test_a_chain_deeper_than_the_limit_is_unverified(board, length):
    chain(board, length)
    with pytest.raises(hs.ScopeUnverified, match="deeper than 8"):
        hs.task_in_scope("t0")


def test_a_cycle_is_unverified(board):
    board.add("t_a", creator="t_b")
    board.add("t_b", creator="t_a")
    with pytest.raises(hs.ScopeUnverified, match="loops"):
        hs.task_in_scope("t_a")


@pytest.mark.parametrize(
    ("tasks", "start"),
    [
        ({}, "t_worker"),  # the task is not on the board
        ({"t_worker": {"creator": "t_gone"}}, "t_worker"),  # an ancestor is not on the board
        ({"t_worker": {"created_event": False}}, "t_worker"),  # unreadable events
    ],
)
def test_an_unreadable_task_or_chain_is_unverified_and_refuses_the_hand_off(board, tasks, start):
    for task_id, fields in tasks.items():
        board.add(task_id, **fields)
    with pytest.raises(hs.ScopeUnverified):
        hs.task_in_scope(start)
    assert hg.pre_tool_call(*HAND_OFF) == {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
    assert not board.dispatched


def test_the_creator_is_read_from_the_created_event_and_not_from_the_first_event(board):
    """A later event kind must never stand in for the missing ``created`` one."""
    board.add("t_worker", creator="t_parent", created_event=False)
    board.add("t_parent", glasses=True)
    with opened(board.path) as conn:
        conn.execute("INSERT INTO events VALUES ('t_worker', 'commented', ?)", (json.dumps({"note": "first"}),))
        conn.execute(
            "INSERT INTO events VALUES ('t_worker', 'created', ?)", (json.dumps({"creator_task_id": "t_parent"}),)
        )
    assert hs.task_in_scope("t_worker") is True
