# SPDX-License-Identifier: Apache-2.0
"""T1.154: the tools the `pre_tool_call` hook reads in a guarded worker, and two workers on one WAL board. No Hermes.

Part one: tools that hand nothing on pass without a board read; tools that can start other work without a shell
are pinned as strict known gaps. Part two: two workers decide at the same time while a writer holds the board.
"""

from __future__ import annotations

import logging
import sqlite3
import threading

import pytest
from handoff_board_fake import FRONT_DESK, HAND_OFF, hg
from handoff_board_fake import board as board

from glasses import handoff_policy as hp

REFUSED = "loop-guard: refused hand-off to work (glasses tasks are one hop)"


def call(tool, args):
    return hg.pre_tool_call(tool_name=tool, args=args)


@pytest.fixture
def guarded(board):
    """A glasses-scope worker (own subscription) on the fake board."""
    board.add("t_worker", glasses=True)
    return board


# --------------------------------------------------------------------------------------------
# tools that hand nothing on
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("tool", sorted(hp.KANBAN_TOOLS - {"kanban_create", "kanban_request_review"}))
def test_the_other_kanban_tools_of_a_guarded_worker_pass_without_a_board_read(guarded, tool):
    guarded.path = "/nonexistent/kanban.db"  # a board read would raise and refuse
    assert call(tool, {"task_id": "t_other", "summary": "s"}) is None


@pytest.mark.parametrize(
    "tool",
    [
        "read_file",
        "write_file",
        "patch",
        "search_files",
        "web_search",
        "skill_view",
        "memory",
        "todo_list",
        "delegate_task",
    ],
)
def test_non_kanban_tools_of_a_guarded_worker_pass_without_a_board_read(guarded, tool):
    guarded.path = "/nonexistent/kanban.db"
    assert call(tool, {"command": "hermes kanban create x"}) is None


def test_the_hand_off_tools_are_checked_by_exact_name(guarded):
    """Hermes dispatches by exact name, so a look-alike name is no tool; a look-alike ``kanban_*`` name is refused."""
    for name in ("Terminal", "terminal ", "KANBAN_CREATE", "kanban-create"):
        assert call(name, {"command": "hermes kanban create x", "assignee": "work"}) is None
    for name in ("kanban_create ", "kanban_Create", "kanban_create\u200b"):
        verdict = call(name, {"assignee": "work"})
        assert verdict is not None and verdict["message"].startswith("loop-guard: refused an unknown kanban tool")


# --------------------------------------------------------------------------------------------
# tools that can start other work and are not read (known gaps, documented as residual)
# --------------------------------------------------------------------------------------------


@pytest.mark.xfail(strict=True, reason="known gap: a scheduled job runs later in a session that is not glasses scope")
def test_a_guarded_worker_cannot_schedule_a_job_that_hands_off(guarded):
    args = {"action": "create", "schedule": "every 1m", "prompt": "create a Kanban task for assistant"}
    assert call("cronjob_manage", args) is not None


@pytest.mark.xfail(
    strict=True, reason="known gap: text typed into a shell that a process tool already holds is not read"
)
def test_a_guarded_worker_cannot_type_a_hand_off_into_a_running_shell(guarded):
    args = {"action": "submit", "session_id": "proc_1", "data": "hermes kanban create x --assignee work"}
    assert call("process_manage", args) is not None


@pytest.mark.xfail(strict=True, reason="known gap: code run by the code tool is not read")
def test_a_guarded_worker_cannot_run_a_hand_off_through_the_code_tool(guarded):
    code = "import subprocess; subprocess.run(['hermes', 'kanban', 'create', 'x'])"
    assert call("execute_code", {"code": code}) is not None


# --------------------------------------------------------------------------------------------
# two workers, one WAL board, a writer holding it
# --------------------------------------------------------------------------------------------


def test_workers_decide_while_a_writer_holds_the_board(board):
    """Readers are not blocked by a writer in WAL mode: the verdict is the real one, not UNVERIFIED."""
    board.add("t_worker", glasses=True)
    writer = sqlite3.connect(board.path, isolation_level=None)
    writer.execute("BEGIN IMMEDIATE")
    writer.execute("INSERT INTO tasks VALUES ('t_inflight', 'user')")
    results: list[object] = []
    barrier = threading.Barrier(2)

    def worker():
        barrier.wait()
        results.append(call(*HAND_OFF))

    threads = [threading.Thread(target=worker) for _ in range(2)]
    try:
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join(timeout=20)
    finally:
        writer.execute("ROLLBACK")
        writer.close()
    assert not any(thread.is_alive() for thread in threads)
    assert results == [{"action": "block", "message": REFUSED}] * 2


def test_a_pipeline_worker_still_fans_out_while_a_writer_holds_the_board(board):
    board.add("t_worker", created_by="default")
    writer = sqlite3.connect(board.path, isolation_level=None)
    writer.execute("BEGIN IMMEDIATE")
    try:
        assert call(*HAND_OFF) is None
    finally:
        writer.execute("ROLLBACK")
        writer.close()


def test_the_unsubscribe_between_two_calls_does_not_change_the_second_verdict(board):
    """The listed creator keeps the scope when the subscription goes between two hook calls of one run."""
    board.add("t_worker", created_by=FRONT_DESK, glasses=True)
    assert call(*HAND_OFF) == {"action": "block", "message": REFUSED}
    board.unsubscribe("t_worker")
    assert call(*HAND_OFF) == {"action": "block", "message": REFUSED}
    assert board.dispatched == ["kanban_block", "kanban_block"]


def test_the_canary_also_runs_when_only_the_run_variable_marks_a_worker(board, monkeypatch, caplog):
    """A renamed task variable must not also switch the tool-name check off."""
    monkeypatch.delenv("HERMES_KANBAN_TASK")
    monkeypatch.setenv("HERMES_KANBAN_RUN_ID", "7")
    monkeypatch.setitem(hg._state, "canary_done", False)
    board.platform, board.tool_names = "telegram", ["kanban_create", "kanban_request_review"]  # no `terminal`
    with caplog.at_level(logging.DEBUG):
        assert call("web_search", {}) is None
    errors = [r for r in caplog.records if r.levelno == logging.ERROR and r.name.startswith("glasses.")]
    assert len(errors) == 1 and "terminal" in errors[0].getMessage()
