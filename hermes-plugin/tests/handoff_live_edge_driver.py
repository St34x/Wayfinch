# SPDX-License-Identifier: Apache-2.0
"""T1.154 live edge driver: runs INSIDE the pinned Hermes venv (test_handoff_guard_live_edges.py starts it).

Same scratch home as handoff_live_driver.py. Prints one JSON object: what the hook does after a refusal, with
other lanes and boards, with a dropped subscription, and when Hermes' private allow-list function is gone.
"""

from __future__ import annotations

import json
import logging
import os
import sys

import model_tools  # discovers and registers the tools
from gateway import session_context
from hermes_cli import kanban_db as kb
from hermes_cli import kanban_db_connect as kbc
from hermes_cli import kanban_db_dispatch as kbd
from hermes_cli import kanban_db_notify as kbn
from hermes_cli import plugins
from hermes_cli.profiles import current_profile_name

ENV = (
    "HERMES_KANBAN_TASK",
    "HERMES_KANBAN_RUN_ID",
    "HERMES_KANBAN_CLAIM_LOCK",
    "HERMES_KANBAN_DB",
    "HERMES_KANBAN_BOARD",
)


class Capture(logging.Handler):
    def __init__(self):
        super().__init__(logging.WARNING)
        self.lines: list[str] = []

    def emit(self, record):
        self.lines.append(record.getMessage())


def call(tool, args):
    return json.loads(model_tools.handle_function_call(tool, args, task_id="live"))


def leave():
    for name in ENV:
        os.environ.pop(name, None)


def worker(conn, chat_id="glasses:assistant", platform="glasses", created_by="assistant"):
    tid = kb.create_task(conn, title="TITLE-TEXT", body="BODY-TEXT", assignee="alpha", created_by=created_by)
    if platform:
        kbn.add_notify_sub(conn, task_id=tid, platform=platform, chat_id=chat_id, notifier_profile="default")
    task = kb.claim_task(conn, tid)
    os.environ.update(HERMES_KANBAN_TASK=tid, HERMES_KANBAN_RUN_ID=str(task.current_run_id))
    os.environ["HERMES_KANBAN_CLAIM_LOCK"] = str(task.claim_lock)
    return tid


def count(conn):
    return conn.execute("SELECT COUNT(*) FROM tasks").fetchone()[0]


def status(conn, tid):
    task = kb.get_task(conn, tid)
    return {"status": task.status, "kind": task.block_kind}


def blocked_events(conn, tid):
    return conn.execute("SELECT COUNT(*) FROM task_events WHERE task_id=? AND kind='blocked'", (tid,)).fetchone()[0]


def after_a_refusal(conn, log):
    tid = worker(conn)
    first = call("kanban_create", {"title": "t", "assignee": "beta"})
    del log.lines[:]
    again = call("kanban_create", {"title": "t", "assignee": "beta"})
    terminal = call("terminal", {"command": "hermes kanban assign t_1 beta"})
    complete = call("kanban_complete", {"summary": "done anyway"})
    out = {"first": first, "again": again, "terminal": terminal, "complete": complete, "status": status(conn, tid)}
    out["blocked_events"] = blocked_events(conn, tid)
    out["stop_warnings"] = [x for x in log.lines if "could not stop" in x]
    leave()
    return out


def other_lanes_and_platforms(conn):
    out = {}
    for label, kwargs in (
        ("lane_doc", {"chat_id": "glasses:doc", "created_by": "default"}),
        ("telegram", {"chat_id": "42", "platform": "telegram", "created_by": "default"}),
    ):
        worker(conn, **kwargs)
        before = count(conn)
        out[label] = {
            "result": call("kanban_create", {"title": "t", "assignee": "beta"}),
            "tasks": count(conn) - before,
        }
        leave()
    return out


def dropped_subscription(conn):
    tid = worker(conn)
    kbn.remove_notify_sub(conn, task_id=tid, platform="glasses", chat_id="glasses:assistant")
    before = count(conn)
    result = call("kanban_create", {"title": "t", "assignee": "beta"})
    out = {"result": result, "tasks": count(conn) - before}
    leave()
    return out


def unknown_task():
    os.environ["HERMES_KANBAN_TASK"] = "t_does_not_exist"
    out = {"result": call("kanban_create", {"title": "t", "assignee": "beta"})}
    leave()
    return out


def other_board():
    side_path = kb.kanban_db_path(board="side")
    side = kbc.connect(db_path=side_path)
    tid = worker(side)
    os.environ["HERMES_KANBAN_DB"] = str(side_path)
    os.environ["HERMES_KANBAN_BOARD"] = "side"
    before = count(side)
    result = call("kanban_create", {"title": "t", "assignee": "beta"})
    out = {"result": result, "tasks": count(side) - before, "status": status(side, tid)}
    leave()
    side.close()
    return out


def in_session(platform, log, assignee="beta"):
    tokens = session_context.set_session_vars(platform=platform, chat_id="glasses:assistant", user_id="operator")
    try:
        del log.lines[:]
        return {"result": call("kanban_create", {"title": "t", "assignee": assignee}), "warnings": list(log.lines)}
    finally:
        session_context.clear_session_vars(tokens)


def attribute_gone(log):
    saved = kbd._dispatch_profile_allowlist
    del kbd._dispatch_profile_allowlist
    try:
        out = {"glasses": in_session("glasses", log), "telegram": in_session("telegram", log)}
        out["glasses_own"] = in_session("glasses", log, current_profile_name("default"))
        out["unrelated_tool"] = plugins._dispatch_pre_tool_call_hooks("web_search", {"query": "q"})[0]
    finally:
        kbd._dispatch_profile_allowlist = saved
    return out


def main():
    plugins.discover_plugins(force=True)
    log = Capture()
    logging.getLogger().addHandler(log)
    conn = kbc.connect(board=None)
    observed = {"after_a_refusal": after_a_refusal(conn, log)}
    observed["lanes"] = other_lanes_and_platforms(conn)
    observed["dropped_subscription"] = dropped_subscription(conn)
    observed["unknown_task"] = unknown_task()
    observed["other_board"] = other_board()
    observed["attribute_gone"] = attribute_gone(log)
    sys.stdout.write("OBSERVED " + json.dumps(observed) + "\n")


main()
