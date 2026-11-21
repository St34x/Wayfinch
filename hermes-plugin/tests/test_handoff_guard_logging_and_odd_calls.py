# SPDX-License-Identifier: Apache-2.0
"""T1.154: what the hand-off guard logs (no model text, no exception text, no traceback) and how it treats odd calls and
cost, against fake Hermes modules (handoff_hermes_fake.py).
"""

from __future__ import annotations

import logging
import threading
import time

import pytest
from handoff_hermes_fake import HAND_OFF
from handoff_hermes_fake import hermes as hermes

from glasses import handoff_guard as hg

# --------------------------------------------------------------------------------------------
# logging: no model text, no exception text, no traceback
# --------------------------------------------------------------------------------------------


def test_warnings_carry_neither_exception_text_nor_traceback(hermes, caplog):
    hermes.subs = [{"platform": "glasses"}]

    def failing_dispatch(name, args):
        raise RuntimeError("SECRET-FROM-DB")

    hermes.dispatch = failing_dispatch
    with caplog.at_level(logging.DEBUG):
        hg.pre_tool_call("kanban_create", {"title": "SECRET-TITLE", "assignee": "work"})
        hg.pre_tool_call("terminal", {"command": "hermes kanban create SECRET-TITLE"})
    assert any("could not stop" in r.getMessage() and "RuntimeError" in r.getMessage() for r in caplog.records)
    assert "SECRET" not in caplog.text
    assert all(r.exc_info is None for r in caplog.records)


def test_a_failed_check_logs_the_class_name_only(hermes, caplog):
    hermes.list_error = OSError("SECRET-PATH /home/user/kanban.db")
    with caplog.at_level(logging.DEBUG):
        hg.pre_tool_call(*HAND_OFF)
    assert "OSError" in caplog.text and "SECRET-PATH" not in caplog.text
    assert all(r.exc_info is None for r in caplog.records)


# --------------------------------------------------------------------------------------------
# odd calls and cost
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("tool", [None, "", 7, "Kanban_Create", " kanban_create"])
def test_names_that_are_not_exactly_a_guarded_tool_return_at_once(hermes, tool):
    hermes.list_error = RuntimeError("must not be read")
    assert hg.pre_tool_call(tool, {"assignee": "work"}) is None
    assert not hermes.connect_calls


@pytest.mark.parametrize("args", ["hermes kanban create x", ["kanban_create"], 7, ("assignee", "work")])
def test_arguments_that_are_not_a_dict_hand_nothing_on(hermes, args):
    hermes.list_error = RuntimeError("must not be read")
    assert hg.pre_tool_call("kanban_comment", args) is None
    assert hg.pre_tool_call("web_search", args) is None
    assert not hermes.connect_calls


@pytest.mark.parametrize("args", ["hermes kanban create x", ["kanban_create"], 7, ("assignee", "work")])
def test_a_terminal_call_with_arguments_that_are_not_a_dict_is_refused_only_in_glasses_scope(hermes, args):
    assert hg.pre_tool_call("terminal", args) is None  # the worker's task is not in glasses scope
    hermes.subs = [{"platform": "glasses"}]
    assert hg.pre_tool_call("terminal", args)["message"].startswith("loop-guard: refused a terminal call")


def test_a_worker_task_id_of_only_blanks_is_read_as_a_session(hermes, monkeypatch):
    monkeypatch.setenv("HERMES_KANBAN_TASK", "   ")
    hermes.platform = "telegram"
    assert hg.pre_tool_call(*HAND_OFF) is None
    assert not hermes.connect_calls


def test_the_non_hand_off_path_costs_microseconds(hermes):
    hermes.list_error = RuntimeError("must not be read")
    started = time.perf_counter()
    for _ in range(20_000):
        hg.pre_tool_call("read_file", {"path": "x"})
        hg.pre_tool_call("terminal", {"command": "ls -la"})
    assert time.perf_counter() - started < 2.0
    assert not hermes.connect_calls


def test_parallel_hand_offs_are_each_refused_and_each_stop_the_task(hermes):
    hermes.subs = [{"platform": "glasses"}]
    results: list[object] = []

    def attempt():
        results.append(hg.pre_tool_call(*HAND_OFF))

    threads = [threading.Thread(target=attempt) for _ in range(16)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=10)
    assert len(results) == 16 and all(r and r["action"] == "block" for r in results)
    assert len(hermes.dispatched) == 16
