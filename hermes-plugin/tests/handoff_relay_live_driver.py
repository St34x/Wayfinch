# SPDX-License-Identifier: Apache-2.0
"""T1.236 QA live relay driver: runs INSIDE the pinned Hermes venv (test_handoff_relay_live.py starts it).

Writes a board with the real Hermes functions (cards made by the ``kanban_create`` tool of a running worker, an
auto-split triage card, a review hand-off), then reads it with the relay SQL of ``handoff_scope``. The relay glue
is otherwise tested on a hand-written schema (handoff_relay_board.py); this checks that the columns, the event
payloads and the integer stamps are the ones the real Hermes writes. Prints one ``OBSERVED {json}`` line.
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path

import model_tools  # noqa: F401 - discovers and registers the tools
from hermes_cli import kanban_db as kb
from hermes_cli import kanban_db_connect as kbc
from hermes_cli import kanban_db_graph as kbg
from hermes_cli import kanban_db_notify as kbn
from tools.registry import registry

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from glasses import handoff_relay as relay
from glasses import handoff_scope as hs

WORKER_ENV = ("HERMES_KANBAN_TASK", "HERMES_KANBAN_RUN_ID", "HERMES_KANBAN_CLAIM_LOCK")
RULES = relay.RelayRules(
    relay.ProfileSet(frozenset(), everyone=True), relay.ProfileSet(frozenset({"assistant"})), 6, 40, 15
)


def made_by(conn, parent, **args):
    """A card made by the tool of the worker running ``parent`` (the creator chain is recorded)."""
    task = kb.claim_task(conn, parent) or kb.get_task(conn, parent)  # w1 already runs after its first child
    os.environ.update(HERMES_KANBAN_TASK=parent, HERMES_KANBAN_RUN_ID=str(task.current_run_id))
    os.environ["HERMES_KANBAN_CLAIM_LOCK"] = str(task.claim_lock)
    try:
        made = json.loads(registry.dispatch("kanban_create", {"title": "card", "assignee": "beta", **args}))
    finally:
        for name in WORKER_ENV:
            os.environ.pop(name, None)
    return made["task_id"]


def facts(task_id):
    got = hs.relay_facts(task_id, RULES)
    return {"depth": got.depth, "request": got.request_cards, "minute": got.minute_cards, "tree": len(got.tree_ids)}


def main():
    conn = kbc.connect(board=None)
    front = kb.create_task(conn, title="front", assignee="alpha", created_by="assistant")
    kbn.add_notify_sub(conn, task_id=front, platform="glasses", chat_id="glasses:assistant", notifier_profile="default")
    w1 = made_by(conn, front)
    w2 = made_by(conn, w1)
    w3 = made_by(conn, w2)
    chain = {"w1": facts(w1), "w2": facts(w2), "w3": facts(w3)}
    triage = made_by(conn, w1, triage=True)
    pieces = kbg.decompose_triage_task(
        conn, triage, root_assignee="beta", children=[{"title": f"piece {n}", "assignee": "beta"} for n in range(3)]
    )
    split = {"piece": facts(pieces[0]), "w3": facts(w3)}
    reviewed = kb.request_review(conn, w2, summary="s", reviewer="beta", force=True)
    after_review = facts(w3)
    stamps = {
        "tasks": [r[0] for r in conn.execute("SELECT DISTINCT typeof(created_at) FROM tasks")],
        "events": [r[0] for r in conn.execute("SELECT DISTINCT typeof(created_at) FROM task_events")],
    }
    seen_by = {r[0] for r in conn.execute("SELECT created_by FROM tasks")}
    conn.close()
    sys.stdout.write(
        "OBSERVED "
        + json.dumps({
            "chain": chain,
            "split": split,
            "reviewed": bool(reviewed),
            "after_review": after_review,
            "stamps": stamps,
            "created_by": sorted(x for x in seen_by if x),
            "session_minute": hs.session_minute_cards(frozenset({"assistant"}), 15),
        })
        + "\n"
    )


main()
