# SPDX-License-Identifier: Apache-2.0
"""T1.236: a fake Kanban board for the relay glue tests, a real SQLite file in WAL mode with the column names of the
pinned Hermes schema (``tasks``, ``task_events``, ``kanban_notify_subs``), because the relay facts are read with SQL
on those tables. The Hermes functions the guard calls are fakes in ``sys.modules`` for one test, as in
handoff_board_fake.py (whose ``events``/``subs`` tables the T1.154 tests keep)."""

from __future__ import annotations

import json
import sqlite3
import sys
import time
import types

import pytest
from handoff_board_fake import opened

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs

FRONT_DESK = "assistant"
RELAY_KEYS = {
    "handoff_relay_profiles": "*",
    "handoff_max_hops": 6,
    "handoff_max_cards_per_request": 40,
    "handoff_max_cards_per_minute": 15,
}
SCHEMA = (
    "CREATE TABLE tasks (id TEXT PRIMARY KEY, created_by TEXT, created_at INTEGER NOT NULL, session_id TEXT)",
    "CREATE TABLE task_events (id INTEGER PRIMARY KEY AUTOINCREMENT, task_id TEXT NOT NULL, kind TEXT NOT NULL, "
    "payload TEXT, created_at INTEGER NOT NULL)",
    "CREATE TABLE kanban_notify_subs (task_id TEXT, platform TEXT)",
)


def task_id(number: int) -> str:
    return f"t_{number:08x}"


class RelayBoard:
    """WAL board with the Hermes table names, plus fakes of the Hermes functions the guard and its scope check call."""

    def __init__(self, path, monkeypatch):
        self.path = str(path)
        with opened(self.path) as conn:
            conn.execute("PRAGMA journal_mode=WAL")
            for statement in SCHEMA:
                conn.execute(statement)
        self.settings: dict[str, object] = {"handoff_origin_profiles": [FRONT_DESK], **RELAY_KEYS}
        self.platform, self.profile = "glasses", "role-a"
        self.dispatched: list[str] = []
        self.patch = monkeypatch  # undone before conftest's leak check
        self._install(monkeypatch)

    def add(self, number, *, by="role-a", parent=None, edge="creator_task_id", age=600, glasses=False, session=None):
        """A card ``t_<number>`` created ``age`` seconds ago; ``parent`` is the number of its creator card."""
        payload = {edge: task_id(parent)} if parent is not None else {}
        created = int(time.time()) - age
        with opened(self.path) as conn:
            conn.execute("INSERT INTO tasks VALUES (?, ?, ?, ?)", (task_id(number), by, created, session))
            conn.execute(
                "INSERT INTO task_events (task_id, kind, payload, created_at) VALUES (?, 'created', ?, ?)",
                (task_id(number), json.dumps(payload), created),
            )
            if glasses:
                conn.execute("INSERT INTO kanban_notify_subs VALUES (?, 'glasses')", (task_id(number),))
        return task_id(number)

    def event(self, number, kind, payload, age=600):
        with opened(self.path) as conn:
            conn.execute(
                "INSERT INTO task_events (task_id, kind, payload, created_at) VALUES (?, ?, ?, ?)",
                (
                    task_id(number),
                    kind,
                    payload if isinstance(payload, str) else json.dumps(payload),
                    int(time.time()) - age,
                ),
            )

    def sql(self, statement, *params):
        with opened(self.path) as conn:
            conn.execute(statement, params)

    def chain(self, length, *, worker_by="role-a"):
        """Cards 1..length: card 1 is the front desk's glasses card, card k+1 is created by card k; returns the last."""
        self.add(1, by=FRONT_DESK, glasses=True)
        for number in range(2, length + 1):
            self.add(number, by=worker_by, parent=number - 1, glasses=True)
        return task_id(length)

    def _rows(self, statement, *params):
        with opened(self.path) as conn:
            return conn.execute(statement, params).fetchall()

    def _install(self, monkeypatch):
        def module(name, **attrs):
            new = types.ModuleType(name)
            new.__dict__.update(attrs)
            if "." not in name:
                new.__path__ = []  # type: ignore[attr-defined]
            monkeypatch.setitem(sys.modules, name, new)

        def get_task(conn, wanted):
            rows = self._rows("SELECT created_by FROM tasks WHERE id = ?", wanted)
            return types.SimpleNamespace(created_by=rows[0][0]) if rows else None

        def list_events(conn, wanted):
            rows = self._rows("SELECT kind, payload FROM task_events WHERE task_id = ? ORDER BY id", wanted)
            return [types.SimpleNamespace(kind=kind, payload=json.loads(payload or "{}")) for kind, payload in rows]

        def subs(conn, wanted):
            return [
                {"platform": p}
                for (p,) in self._rows("SELECT platform FROM kanban_notify_subs WHERE task_id = ?", wanted)
            ]

        registry = types.SimpleNamespace(
            dispatch=lambda name, args: self.dispatched.append(name) or json.dumps({"ok": True}),
            get_all_tool_names=lambda: ["kanban_create", "kanban_request_review", "terminal"],
        )

        def config(fail_closed=False):
            return {"plugins": {"entries": {"glasses": {"settings": self.settings}}}}

        for package in ("hermes_cli", "gateway", "tools"):
            module(package)
        module("hermes_cli.kanban_db_connect", connect=lambda board=None: sqlite3.connect(self.path))  # closed by hs
        module("hermes_cli.kanban_db", get_task=get_task, list_events=list_events)
        module("hermes_cli.kanban_db_notify", list_notify_subs=subs)
        module("hermes_cli.config_effective", load_user_config_effective=config)
        module(
            "hermes_cli.profiles",
            current_profile_name=lambda default="": self.profile,
            normalize_profile_name=str.lower,
        )
        module("hermes_cli.kanban_db_dispatch", _dispatch_profile_allowlist=lambda normalize: None)
        module("gateway.session_context", get_session_env=lambda name, default="": self.platform)
        module("tools.registry", registry=registry)


@pytest.fixture
def relay_board(tmp_path, monkeypatch):
    for name in (hg.TASK_ENV, hg.RUN_ENV, hg.SOURCE_ENV):
        monkeypatch.delenv(name, raising=False)  # a session unless the test names a worker task
    monkeypatch.setitem(hg._state, "canary_done", True)
    monkeypatch.setitem(hs._state, "origin_warned", True)
    monkeypatch.setitem(hs._state, "relay_warned", False)
    with pytest.MonkeyPatch.context() as patch:
        yield RelayBoard(tmp_path / "kanban.db", patch)
