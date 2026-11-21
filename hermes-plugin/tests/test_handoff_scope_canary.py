# SPDX-License-Identifier: Apache-2.0
"""T1.154: the canary that reports a lost guarded tool, and the sessions of other platforms that are never checked.
Fake board of handoff_board_fake.py.
"""

from __future__ import annotations

import logging
import sys
import types

import pytest
from handoff_board_fake import HAND_OFF, TOOLS, warnings_of
from handoff_board_fake import board as board

from glasses import handoff_guard as hg

# --------------------------------------------------------------------------------------------
# the canary and the other sessions (acceptance 13e, 14)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("missing", [["terminal"], ["kanban_create", "kanban_request_review"]])
def test_a_lost_guarded_tool_logs_one_error_in_a_worker(board, monkeypatch, caplog, missing):
    monkeypatch.setitem(hg._state, "canary_done", False)
    board.tool_names = [name for name in TOOLS if name not in missing]
    with caplog.at_level(logging.DEBUG):
        for _ in range(3):
            assert hg.pre_tool_call("web_search", {"query": "q"}) is None
    (record,) = warnings_of(caplog, logging.ERROR)
    assert all(name in record.getMessage() for name in missing)


def test_the_canary_is_silent_when_the_tools_exist_and_runs_once(board, monkeypatch, caplog):
    monkeypatch.setitem(hg._state, "canary_done", False)
    with caplog.at_level(logging.DEBUG):
        hg.pre_tool_call("web_search", {})
    assert not warnings_of(caplog, logging.ERROR) and hg._state["canary_done"] is True


def test_the_canary_logs_an_error_when_the_registry_cannot_be_read(board, monkeypatch, caplog):
    monkeypatch.setitem(hg._state, "canary_done", False)
    board.patch.setitem(sys.modules, "tools.registry", types.ModuleType("tools.registry"))
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call("web_search", {}) is None
    (record,) = warnings_of(caplog, logging.ERROR)
    assert "could not read the Hermes tool registry" in record.getMessage()


@pytest.mark.parametrize("platform", ["telegram", "cli", ""])
def test_a_session_of_another_platform_is_never_checked_or_blocked(board, monkeypatch, caplog, platform):
    monkeypatch.delenv("HERMES_KANBAN_TASK")
    monkeypatch.setitem(hg._state, "canary_done", False)
    board.platform, board.tool_names = platform, []
    for name in ("hermes_cli.kanban_db_dispatch", "hermes_cli.profiles"):
        board.patch.setitem(sys.modules, name, None)  # importing either raises ImportError
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call(*HAND_OFF) is None
        assert hg.pre_tool_call("terminal", {"command": "hermes kanban create x"}) is None
    assert not warnings_of(caplog, logging.WARNING) and not warnings_of(caplog, logging.ERROR)
    assert hg._state["canary_done"] is False
