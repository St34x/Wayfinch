# SPDX-License-Identifier: Apache-2.0
"""T1.154: the ``handoff_origin_profiles`` setting of the hand-off scope: a list of names, malformed values are
unverified, an absent one warns once, and it is read with the fail-closed loader. Fake board of handoff_board_fake.py.
"""

from __future__ import annotations

import logging
import sys

import pytest
from handoff_board_fake import FRONT_DESK, HAND_OFF, SETTINGS, warnings_of
from handoff_board_fake import board as board

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs


def test_a_malformed_origin_setting_refuses_the_hand_off_with_the_unverified_message(board):
    board.add("t_worker")
    board.config = {"plugins": {"entries": {"glasses": {"settings": {"handoff_origin_profiles": "alpha,beta"}}}}}
    assert hg.pre_tool_call(*HAND_OFF)["message"] == hg.UNVERIFIED_MESSAGE


# --------------------------------------------------------------------------------------------
# the origin setting
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ([FRONT_DESK], {FRONT_DESK}),
        (["Alpha ", "beta", " "], {"alpha", "beta"}),
        ([], set()),
    ],
)
def test_the_origin_setting_is_a_list_of_names(board, raw, expected):
    board.config = {"plugins": {"entries": {"glasses": {"settings": {"handoff_origin_profiles": raw}}}}}
    assert hs.origin_profiles() == expected


@pytest.mark.parametrize("raw", [7, [1], ["a", None], {"a": 1}, "alpha, Beta", "assistant"])  # a string is not a list
def test_a_malformed_origin_setting_is_unverified(board, raw):
    board.config = {"plugins": {"entries": {"glasses": {"settings": {"handoff_origin_profiles": raw}}}}}
    with pytest.raises(hs.ScopeUnverified, match="not a list of names"):
        hs.origin_profiles()


@pytest.mark.parametrize("config", [{}, {"plugins": None}, {"plugins": {"entries": {"glasses": {"settings": 3}}}}, 5])
def test_an_absent_origin_setting_warns_once_per_process_and_leaves_subscriptions_and_chain(
    board, monkeypatch, caplog, config
):
    monkeypatch.setitem(hs._state, "origin_warned", False)
    board.config = config
    board.add("t_worker", created_by=FRONT_DESK)
    with caplog.at_level(logging.DEBUG):
        assert hs.task_in_scope("t_worker") is False  # the listed creator no longer anchors without the setting
        assert hs.task_in_scope("t_worker") is False
    (record,) = warnings_of(caplog)
    assert "handoff_origin_profiles is not set" in record.getMessage()


def test_the_origin_setting_is_read_with_the_fail_closed_loader(board):
    """A torn ``config.yaml`` must raise; the loader's default serves a stale or empty setting instead."""
    seen: list[bool] = []

    def load(fail_closed=False):
        seen.append(fail_closed)
        return SETTINGS

    board.patch.setattr(sys.modules["hermes_cli.config_effective"], "load_user_config_effective", load)
    board.add("t_worker")
    assert hs.task_in_scope("t_worker") is False and seen == [True]
