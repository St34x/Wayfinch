# SPDX-License-Identifier: Apache-2.0
"""T1.154 live driver: runs INSIDE the pinned Hermes venv (test_handoff_guard_live.py starts it), never in pytest.

HERMES_HOME is a scratch home whose plugins/glasses is this repository's plugin, enabled in config.yaml with
``kanban.dispatch_profiles: [alpha, beta]``. The real plugin manager loads the plugin; tool calls go through
``model_tools.handle_function_call`` against a real Kanban board. Prints one JSON object (the observations).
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

LANE = "glasses:assistant"
TOOL_ENV = ("HERMES_KANBAN_TASK", "HERMES_KANBAN_RUN_ID", "HERMES_KANBAN_CLAIM_LOCK")


class Capture(logging.Handler):
    def __init__(self):
        super().__init__(logging.WARNING)
        self.lines: list[str] = []

    def emit(self, record):
        self.lines.append(record.getMessage())


def call(tool, args):
    return json.loads(model_tools.handle_function_call(tool, args, task_id="live"))


def guard_hooks():
    """The hand-off guard callbacks among the ``pre_tool_call`` hooks (the status callbacks, T1.351c, are not it)."""
    hooks = plugins.get_plugin_manager()._hooks.get("pre_tool_call", [])
    return [hook for hook in hooks if getattr(hook, "__name__", "") == "pre_tool_call"]


def blocked_by_hook(tool, args):
    """The hook decision alone (no tool runs): the block message or None."""
    return plugins._dispatch_pre_tool_call_hooks(tool, args)[0]


def worker(conn, subscribed, created_by="assistant"):
    """A claimed task whose environment is set like the dispatcher's (kanban_db_dispatch.py:2888)."""
    tid = kb.create_task(conn, title="TITLE-TEXT", body="BODY-TEXT", assignee="alpha", created_by=created_by)
    if subscribed:
        kbn.add_notify_sub(conn, task_id=tid, platform="glasses", chat_id=LANE, notifier_profile="default")
    task = kb.claim_task(conn, tid)
    os.environ.update(HERMES_KANBAN_TASK=tid, HERMES_KANBAN_RUN_ID=str(task.current_run_id))
    os.environ["HERMES_KANBAN_CLAIM_LOCK"] = str(task.claim_lock)
    return tid


def leave_worker():
    for name in TOOL_ENV:
        os.environ.pop(name, None)


def count(conn):
    return conn.execute("SELECT COUNT(*) FROM tasks").fetchone()[0]


def task_state(conn, tid):
    task = kb.get_task(conn, tid)
    _old, _new, events = kbn.claim_unseen_events_for_sub(conn, task_id=tid, platform="glasses", chat_id=LANE)
    return {
        "status": task.status,
        "kind": task.block_kind,
        "events": [e.kind for e in events],
        "reason": next((e.payload.get("reason") for e in events if e.kind == "blocked"), None),
    }


def glasses_worker_refusals(conn, log):
    out = {}
    cases = [("kanban_create", {"title": "TITLE-TEXT", "assignee": name}) for name in ("beta", "assistant", "alpha")]
    cases.append(("kanban_request_review", {"summary": "s", "reviewer": "beta"}))
    cases += [("terminal", {"command": f"hermes -p beta kanban {action} X-SECRET"}) for action in ("create", "assign")]
    for action in ("reassign", "swarm", "decompose"):
        cases.append(("terminal", {"command": f"cd /tmp && hermes kanban --board main {action} X-SECRET"}))
    for form in ('echo "$(hermes kanban create X-SECRET)"', "2>/dev/null hermes kanban create X-SECRET"):
        cases.append(("terminal", {"command": form}))
    cases.append(("terminal", {"command": "hermes kanban --bo main create X-SECRET"}))
    for tool, args in cases:
        tid, before = worker(conn, subscribed=True), count(conn)
        del log.lines[:]
        result = call(tool, args)
        out[f"{tool}:{args.get('assignee') or args.get('reviewer') or args['command'][:40]}"] = {
            "result": result,
            "tasks_created": count(conn) - before,
            "task": task_state(conn, tid),
            "warnings": list(log.lines),
            "tid": tid,
        }
        leave_worker()
    return out


def passing_calls(conn):
    worker(conn, subscribed=True)
    passes = {
        "show": blocked_by_hook("terminal", {"command": "hermes kanban show t_1"}),
        "comment": blocked_by_hook("kanban_comment", {"body": "x"}),
        "complete": blocked_by_hook("kanban_complete", {"summary": "s"}),
        "block": blocked_by_hook("kanban_block", {"reason": "r"}),
        "review_without_reviewer": blocked_by_hook("kanban_request_review", {"summary": "s"}),
        "terminal_actions": [
            blocked_by_hook("terminal", {"command": f"hermes kanban {action} t_1"})
            for action in ("comment", "log", "complete", "block", "heartbeat")
        ],
        "terminal_other": blocked_by_hook("terminal", {"command": "grep -rn 'hermes kanban create' docs/"}),
    }
    leave_worker()
    return passes


def plain_worker_fans_out(conn):
    worker(conn, subscribed=False, created_by="default")  # not the listed front-desk profile
    before = count(conn)
    result = call("kanban_create", {"title": "child", "assignee": "beta"})
    leave_worker()
    return {"result": result, "tasks_created": count(conn) - before}


def glasses_session(conn):
    leave_worker()
    tokens = session_context.set_session_vars(platform="glasses", chat_id=LANE, user_id="operator")
    out = {"own_profile": current_profile_name("default")}
    try:
        for label, assignee in (("other", "beta"), ("own", out["own_profile"]), ("outside_list", "ghost")):
            before = count(conn)
            result = call("kanban_create", {"title": "t", "assignee": assignee})
            out[label] = {"result": result, "tasks": count(conn) - before}
    finally:
        session_context.clear_session_vars(tokens)
    out["other_platform"] = call("kanban_create", {"title": "t", "assignee": out["own_profile"]})
    return out


def dispatch_skips(conn):
    third = kb.create_task(conn, title="t", assignee="gamma", created_by="x")
    listed = kb.create_task(conn, title="t", assignee="beta", created_by="x")
    result = kbd.dispatch_once(conn, dry_run=True)
    return {"third": third in result.skipped_nonspawnable, "listed": listed in result.skipped_nonspawnable}


def main():
    plugins.discover_plugins(force=True)
    hooks = guard_hooks()
    log = Capture()
    logging.getLogger().addHandler(log)
    conn = kbc.connect(board=None)
    observed = {"hooks": len(hooks), "refusals": glasses_worker_refusals(conn, log)}
    observed["passes"] = passing_calls(conn)
    observed["plain_worker"] = plain_worker_fans_out(conn)
    observed["session"] = glasses_session(conn)
    observed["dispatch"] = dispatch_skips(conn)
    sys.stdout.write("OBSERVED " + json.dumps(observed) + "\n")


main()
