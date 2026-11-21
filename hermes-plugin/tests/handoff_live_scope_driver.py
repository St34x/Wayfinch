# SPDX-License-Identifier: Apache-2.0
"""T1.154 live scope driver: runs INSIDE the pinned Hermes venv (test_handoff_guard_live_scope.py starts it).

``worker`` mode (HERMES_HOME = the scratch home, setting ``handoff_origin_profiles: [assistant]``): the scope a worker
cannot switch (the real ``hermes kanban notify-unsubscribe``), the creator chain of a tool-made card, the command-line
path with the env a worker's terminal really gets, and the chain recorded by a tool call of a dispatcher-owned worker.
``profile`` mode (HERMES_HOME = a routed front-desk profile home without ``kanban.dispatch_profiles``): the session
rules and the ``created_by`` a front-desk session stores. ``listed`` and ``listed_replaced_config`` modes: only the
listed-creator card, the second after ``config.yaml`` was replaced (the known gaps of the in-home guard). Prints one
JSON object (the observations).
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path

import model_tools  # discovers and registers the tools
from agent.delegation_context import DELEGATED_CHILD_ENV_MARKER, delegated_child_subprocess_env
from gateway import session_context
from hermes_cli import kanban_db as kb
from hermes_cli import kanban_db_connect as kbc
from hermes_cli import kanban_db_notify as kbn
from hermes_cli import plugins
from hermes_cli.config_effective import load_user_config_effective
from hermes_cli.profiles import current_profile_name
from tools.registry import registry

LANE = "glasses:assistant"
WORKER_ENV = ("HERMES_KANBAN_TASK", "HERMES_KANBAN_RUN_ID", "HERMES_KANBAN_CLAIM_LOCK")
CLI = [sys.executable, "-m", "hermes_cli.main", "kanban"]
CHILD = {"title": "child", "assignee": "beta"}


def call(tool, args):
    return json.loads(model_tools.handle_function_call(tool, args, task_id="live"))


def guard_hooks():
    """The hand-off guard callbacks among the ``pre_tool_call`` hooks (the status callbacks, T1.351c, are not it)."""
    hooks = plugins.get_plugin_manager()._hooks.get("pre_tool_call", [])
    return [hook for hook in hooks if getattr(hook, "__name__", "") == "pre_tool_call"]


def worker(conn, *, created_by, subscribed=True, tid=None):
    """A claimed task whose environment is set like the dispatcher's; ``tid`` claims an existing one."""
    tid = tid or kb.create_task(conn, title="T", assignee="alpha", created_by=created_by)
    if subscribed:
        kbn.add_notify_sub(conn, task_id=tid, platform="glasses", chat_id=LANE, notifier_profile="default")
    task = kb.claim_task(conn, tid)
    os.environ.update(HERMES_KANBAN_TASK=tid, HERMES_KANBAN_RUN_ID=str(task.current_run_id))
    os.environ["HERMES_KANBAN_CLAIM_LOCK"] = str(task.claim_lock)
    return tid


def leave():
    for name in WORKER_ENV:
        os.environ.pop(name, None)


def count(conn):
    return conn.execute("SELECT COUNT(*) FROM tasks").fetchone()[0]


def created_event(conn, tid):
    event = next(e for e in kb.list_events(conn, tid) if e.kind == "created")
    return {"creator_task_id": event.payload.get("creator_task_id"), "created_by": kb.get_task(conn, tid).created_by}


def cli(args, env):
    proc = subprocess.run([*CLI, *args], env=env, capture_output=True, text=True, timeout=60)
    return {"rc": proc.returncode, "out": (proc.stdout + proc.stderr)[-300:]}


def attempt(conn, tid):
    before = count(conn)
    result = call("kanban_create", CHILD)
    status = kb.get_task(conn, tid).status
    return {"result": result, "tasks": count(conn) - before, "status": status}


def unsubscribed_worker(conn, created_by):
    """The worker removes its own subscription with the real command line (the fence bypassed: no marker)."""
    tid = worker(conn, created_by=created_by)
    env = {k: v for k, v in os.environ.items() if not k.startswith("HERMES_KANBAN_")}
    removed = cli(["notify-unsubscribe", tid, "--platform", "glasses", "--chat-id", LANE], env)
    out = {"unsubscribe": removed, "subscriptions": len(kbn.list_notify_subs(conn, tid))}
    out.update(attempt(conn, tid))
    leave()
    return out


def chain_descendant(conn):
    """A card made by the tool of a guarded worker with the hook skipped (the registry, not the hook path)."""
    parent = worker(conn, created_by="default")
    made = json.loads(registry.dispatch("kanban_create", CHILD))
    leave()
    child = made["task_id"]
    for sub in kbn.list_notify_subs(conn, child):  # the chain alone must anchor the child, not an auto-subscription
        kbn.remove_notify_sub(conn, task_id=child, platform=sub["platform"], chat_id=sub["chat_id"])
    worker(conn, created_by="default", subscribed=False, tid=child)
    out = {"made": made.get("ok"), "event": created_event(conn, child), "parent": parent}
    out.update(attempt(conn, child))
    leave()
    return out


def command_line_card(conn):
    """``hermes kanban create`` with the env of a worker's terminal (a): fence on; (b): the marker unset."""
    tid = worker(conn, created_by="default", subscribed=False)
    fenced_env = delegated_child_subprocess_env(dict(os.environ))
    leave()
    args = ["create", "cli-card", "--assignee", "beta", "--created-by", "forged-profile", "--json"]
    out = {"marker": DELEGATED_CHILD_ENV_MARKER in fenced_env, "task_in_env": "HERMES_KANBAN_TASK" in fenced_env}
    for label, env in (("fenced", fenced_env), ("marker_unset", {**fenced_env})):
        if label == "marker_unset":
            env.pop(DELEGATED_CHILD_ENV_MARKER)
        before = count(conn)
        known = {row[0] for row in conn.execute("SELECT id FROM tasks")}
        result = cli(args, env)
        new = [row[0] for row in conn.execute("SELECT id FROM tasks") if row[0] not in known]  # not by created_at: 1 s
        out[label] = {**result, "tasks": count(conn) - before, "event": created_event(conn, new[0]) if new else None}
    out["parent"] = tid
    return out


def chain_of_a_worker_tool_call(conn):
    """19a: a dispatcher-owned worker outside glasses scope calls ``kanban_create``; the event records the chain."""
    tid = worker(conn, created_by="default", subscribed=False)
    result = call("kanban_create", CHILD)
    out = {"result": result, "event": created_event(conn, result["task_id"]), "tid": tid}
    out["profile"] = current_profile_name("worker")
    leave()
    return out


def routed_session(conn):
    """15: a glasses session in a routed profile home that sets no ``kanban.dispatch_profiles``."""
    tokens = session_context.set_session_vars(platform="glasses", chat_id=LANE, user_id="operator")
    out = {"profile": current_profile_name("default")}
    try:
        for label, assignee in (("other", "beta"), ("unlisted", "ghost"), ("own", out["profile"])):
            before = count(conn)
            result = call("kanban_create", {"title": "t", "assignee": assignee})
            out[label] = {"result": result, "tasks": count(conn) - before}
    finally:
        session_context.clear_session_vars(tokens)
    out["created_by"] = kb.get_task(conn, out["other"]["result"]["task_id"]).created_by
    return out


def replace_config():
    """What the worker's user can do to the Hermes home: move ``config.yaml`` away and write a new one."""
    config = Path(os.environ["HERMES_HOME"]) / "config.yaml"
    config.rename(config.with_name("config.yaml.moved"))
    config.write_text(json.dumps({"plugins": {"enabled": ["glasses"]}}), encoding="utf-8")


def origin_setting():
    settings = load_user_config_effective(fail_closed=True)["plugins"].get("entries", {}).get("glasses", {})
    return settings.get("settings", {}).get("handoff_origin_profiles")


def listed_creator(conn, *, replaced_config):
    """The listed-creator card of ``worker`` mode alone: ``replaced_config`` swaps ``config.yaml`` first (the plugin
    is already loaded); without it, a test that moved ``plugins/`` away runs it with no hook registered at all."""
    if replaced_config:
        replace_config()
    hooks = guard_hooks()
    return {"hooks": len(hooks), "origin_setting": origin_setting(), **unsubscribed_worker(conn, "assistant")}


def main():
    plugins.discover_plugins(force=True)
    conn = kbc.connect(board=None)
    if sys.argv[1] == "profile":
        observed = {"routed_session": routed_session(conn)}
    elif sys.argv[1] in ("listed", "listed_replaced_config"):
        observed = {"listed_creator": listed_creator(conn, replaced_config=sys.argv[1] == "listed_replaced_config")}
    else:
        observed = {
            "listed_creator": unsubscribed_worker(conn, "assistant"),
            "lane_card": unsubscribed_worker(conn, "default"),
            "chain": chain_descendant(conn),
            "command_line": command_line_card(conn),
            "worker_tool_call": chain_of_a_worker_tool_call(conn),
        }
    sys.stdout.write("OBSERVED " + json.dumps(observed) + "\n")


main()
