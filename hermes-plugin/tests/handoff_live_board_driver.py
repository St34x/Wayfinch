# SPDX-License-Identifier: Apache-2.0
"""T1.154 live board driver: runs INSIDE the pinned Hermes venv (test_handoff_guard_live_board.py starts it).

The board states a long-lived deployment reaches: an ancestor whose ``created`` event the real ``gc_events`` pruned,
an ancestor task deleted from the board, and a writer holding the board while a guarded worker is checked. Prints one
JSON object (the observations).
"""

from __future__ import annotations

import json
import os
import sqlite3
import sys
import threading
import time
from pathlib import Path

import model_tools  # discovers and registers the tools
from hermes_cli import kanban_db as kb
from hermes_cli import kanban_db_connect as kbc
from hermes_cli import kanban_db_notify as kbn
from hermes_cli import plugins
from tools.registry import registry

LANE = "glasses:assistant"
WORKER_ENV = ("HERMES_KANBAN_TASK", "HERMES_KANBAN_RUN_ID", "HERMES_KANBAN_CLAIM_LOCK")
CHILD = {"title": "child", "assignee": "beta"}


def call(tool, args):
    return json.loads(model_tools.handle_function_call(tool, args, task_id="live"))


def enter(conn, tid):
    """Claim ``tid`` and set the environment like the dispatcher's."""
    task = kb.claim_task(conn, tid)
    os.environ.update(HERMES_KANBAN_TASK=tid, HERMES_KANBAN_RUN_ID=str(task.current_run_id))
    os.environ["HERMES_KANBAN_CLAIM_LOCK"] = str(task.claim_lock)


def leave():
    for name in WORKER_ENV:
        os.environ.pop(name, None)


def make_child(conn, parent):
    """A card made by the tool of the worker running ``parent`` (the creator chain is recorded)."""
    enter(conn, parent)
    made = json.loads(registry.dispatch("kanban_create", CHILD))
    leave()
    for sub in kbn.list_notify_subs(conn, made["task_id"]):  # only the chain may anchor the child
        kbn.remove_notify_sub(conn, task_id=made["task_id"], platform=sub["platform"], chat_id=sub["chat_id"])
    return made["task_id"]


def three_generations(conn):
    """grandparent (glasses subscription) -> parent -> child, all three made the way a deployment makes them."""
    grand = kb.create_task(conn, title="G", assignee="alpha", created_by="default")
    kbn.add_notify_sub(conn, task_id=grand, platform="glasses", chat_id=LANE, notifier_profile="default")
    parent = make_child(conn, grand)
    return grand, parent, make_child(conn, parent)


def attempt(conn, tid, hold=None):
    """``hold`` (optional) takes a writer lock after the worker is claimed and returns the function that ends it."""
    before = conn.execute("SELECT COUNT(*) FROM tasks").fetchone()[0]
    enter(conn, tid)
    finish = hold() if hold else None
    started = time.monotonic()
    try:
        result = call("kanban_create", CHILD)
        seconds = round(time.monotonic() - started, 2)
    finally:
        leave()
        if finish:
            finish()
    status = kb.get_task(conn, tid).status
    count = conn.execute("SELECT COUNT(*) FROM tasks").fetchone()[0]
    return {"result": result, "tasks": count - before, "status": status, "seconds": seconds}


def pruned_ancestor(conn):
    """The real ``gc_events`` prunes the events of a done task: the chain through it cannot be read."""
    _grand, parent, child = three_generations(conn)
    out = {"before_gc": attempt(conn, child)}
    kb.unblock_task(conn, child)  # the first refusal blocked the worker's task
    with kb.write_txn(conn):
        conn.execute("UPDATE tasks SET status = 'done' WHERE id = ?", (parent,))
        conn.execute("UPDATE task_events SET created_at = created_at - 100000")
    out["pruned"] = kb.gc_events(conn, older_than_seconds=3600)
    out["after_gc"] = attempt(conn, child)
    return out


def deleted_ancestor(conn):
    """An ancestor row removed from the board (``hermes kanban rm``): the chain cannot be read."""
    grand, parent, child = three_generations(conn)
    with kb.write_txn(conn):
        conn.execute("DELETE FROM tasks WHERE id = ?", (parent,))
    return {"after_delete": attempt(conn, child)}


def writer_holds_board(conn):
    """A writer holds the board for two seconds while a guarded worker (own subscription) hands off."""
    tid = kb.create_task(conn, title="W", assignee="alpha", created_by="default")
    kbn.add_notify_sub(conn, task_id=tid, platform="glasses", chat_id=LANE, notifier_profile="default")
    path = conn.execute("PRAGMA database_list").fetchone()[2]  # the file this connection has open

    def hold():
        writer = sqlite3.connect(path, isolation_level=None, timeout=30, check_same_thread=False)
        writer.execute("BEGIN IMMEDIATE")
        release = threading.Timer(2.0, lambda: writer.execute("ROLLBACK"))
        release.start()

        def finish():
            release.join()
            writer.close()

        return finish

    return attempt(conn, tid, hold)


def broken_config(conn):
    """The worker's ``config.yaml`` becomes unreadable: the origin setting cannot be read, so the call is refused."""
    tid = kb.create_task(conn, title="B", assignee="alpha", created_by="assistant")  # no subscription, no chain
    good = attempt(conn, tid)  # the listed creator alone anchors it
    kb.unblock_task(conn, tid)
    config = Path(os.environ["HERMES_HOME"]) / "config.yaml"
    original = config.read_text(encoding="utf-8")
    config.write_text("plugins: [unclosed\n  entries: {: :\n", encoding="utf-8")
    try:
        broken = attempt(conn, tid)
    finally:
        config.write_text(original, encoding="utf-8")
    return {"good": good, "broken": broken}


def main():
    plugins.discover_plugins(force=True)
    conn = kbc.connect(board=None)
    observed = {
        "pruned_ancestor": pruned_ancestor(conn),
        "deleted_ancestor": deleted_ancestor(conn),
        "writer_holds_board": writer_holds_board(conn),
        "broken_config": broken_config(conn),
    }
    sys.stdout.write("OBSERVED " + json.dumps(observed) + "\n")


main()
