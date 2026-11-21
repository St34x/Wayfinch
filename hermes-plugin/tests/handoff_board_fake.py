# SPDX-License-Identifier: Apache-2.0
"""T1.154: the fake Kanban board of the hand-off scope tests, a real SQLite file in WAL mode (no Hermes).

The board has the tables the guard reads (tasks, created events, notify subscriptions); the Hermes functions that read
it are fakes in ``sys.modules`` for one test (conftest.py checks that nothing leaks). The ``board`` fixture is imported
by the scope, origin-setting, canary and tool-surface tests; the live tests (test_handoff_guard_live*.py) run the same
questions against the pinned Hermes.
"""

from __future__ import annotations

import contextlib
import json
import logging
import sqlite3
import sys
import types

import pytest

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs

FRONT_DESK = "assistant"
SETTINGS = {"plugins": {"entries": {"glasses": {"settings": {"handoff_origin_profiles": [FRONT_DESK]}}}}}
TOOLS = ("kanban_create", "kanban_request_review", "terminal")
HAND_OFF = ("kanban_create", {"title": "t", "assignee": "work"})


@contextlib.contextmanager
def opened(path):
    """One committed transaction on a connection that is closed on exit: ``with sqlite3.connect()`` alone only
    commits, and an unclosed connection sits in a reference cycle (Python 3.14 here), so its descriptors stay open
    until a full garbage collection - about 620 from this file and the tool-surface one, Errno 24 under 1024."""
    conn = sqlite3.connect(path)
    try:
        with conn:
            yield conn
    finally:
        conn.close()


class Board:
    """Fake Kanban board in WAL mode, like the live one, plus the Hermes functions that read it."""

    def __init__(self, path, monkeypatch):
        self.path = str(path)
        with opened(self.path) as conn:
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute("CREATE TABLE tasks (id TEXT PRIMARY KEY, created_by TEXT)")
            conn.execute("CREATE TABLE events (task_id TEXT, kind TEXT, payload TEXT)")
            conn.execute("CREATE TABLE subs (task_id TEXT, platform TEXT)")
        self.config: object = SETTINGS
        self.platform = "glasses"
        self.tool_names = list(TOOLS)
        self.dispatched: list[str] = []
        self.patch = monkeypatch  # undone before conftest's leak check, unlike the shared fixture
        self._install(monkeypatch)

    def add(self, task_id, *, created_by="user", creator=None, glasses=False, created_event=True):
        with opened(self.path) as conn:
            conn.execute("INSERT INTO tasks VALUES (?, ?)", (task_id, created_by))
            if created_event:
                payload = json.dumps({"creator_task_id": creator})
                conn.execute("INSERT INTO events VALUES (?, 'created', ?)", (task_id, payload))
            if glasses:
                conn.execute("INSERT INTO subs VALUES (?, 'glasses')", (task_id,))

    def unsubscribe(self, task_id):  # what ``hermes kanban notify-unsubscribe`` does
        with opened(self.path) as conn:
            conn.execute("DELETE FROM subs WHERE task_id = ?", (task_id,))

    def _rows(self, sql, task_id):
        with opened(self.path) as conn:
            return conn.execute(sql, (task_id,)).fetchall()

    def _install(self, monkeypatch):
        def module(name, **attrs):
            new = types.ModuleType(name)
            new.__dict__.update(attrs)
            if "." not in name:
                new.__path__ = []  # type: ignore[attr-defined]
            monkeypatch.setitem(sys.modules, name, new)

        def get_task(conn, task_id):
            rows = self._rows("SELECT created_by FROM tasks WHERE id = ?", task_id)
            return types.SimpleNamespace(created_by=rows[0][0]) if rows else None

        def list_events(conn, task_id):
            rows = self._rows("SELECT kind, payload FROM events WHERE task_id = ?", task_id)
            return [types.SimpleNamespace(kind=kind, payload=json.loads(payload)) for kind, payload in rows]

        def subs(conn, task_id):
            return [{"platform": row[0]} for row in self._rows("SELECT platform FROM subs WHERE task_id = ?", task_id)]

        registry = types.SimpleNamespace(
            dispatch=lambda name, args: self.dispatched.append(name) or json.dumps({"ok": True}),
            get_all_tool_names=lambda: list(self.tool_names),
        )
        for package in ("hermes_cli", "gateway", "tools"):
            module(package)
        module("hermes_cli.kanban_db_connect", connect=lambda board=None: sqlite3.connect(self.path))  # closed by hs
        module("hermes_cli.kanban_db", get_task=get_task, list_events=list_events)
        module("hermes_cli.kanban_db_notify", list_notify_subs=subs)
        module("hermes_cli.config_effective", load_user_config_effective=lambda fail_closed=False: self.config)
        module("gateway.session_context", get_session_env=lambda name, default="": self.platform)
        module("tools.registry", registry=registry)


@pytest.fixture
def board(tmp_path, monkeypatch):
    monkeypatch.setenv("HERMES_KANBAN_TASK", "t_worker")
    monkeypatch.setitem(hg._state, "canary_done", True)
    monkeypatch.setitem(hs._state, "origin_warned", True)
    with pytest.MonkeyPatch.context() as patch:
        yield Board(tmp_path / "kanban.db", patch)


def warnings_of(caplog, level=logging.WARNING):
    return [r for r in caplog.records if r.levelno == level and r.name.startswith("glasses.")]


def chain(board, length, *, glasses_at=None):
    """Tasks t0 (the worker's) up to t<length-1>, each created by a tool call of the next; returns t0's id."""
    for index in range(length):
        parent = f"t{index + 1}" if index + 1 < length else None
        board.add(f"t{index}", creator=parent, glasses=index == glasses_at)
    return "t0"
