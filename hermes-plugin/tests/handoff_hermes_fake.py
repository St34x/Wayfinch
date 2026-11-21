# SPDX-License-Identifier: Apache-2.0
"""T1.154: the fake Hermes modules of the hand-off guard edge tests (no Hermes).

Every behaviour of a fake is a field the test sets. The fakes are put into ``sys.modules`` for one test and removed
afterwards (conftest.py checks that nothing leaks). The ``hermes`` fixture is imported by the board-read, session-read
and logging tests of the guard.
"""

from __future__ import annotations

import json
import logging
import sys
import types

import pytest

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs

WORKER_TASK = "t_edge01"
GUARDED = ("kanban_create", "kanban_request_review", "terminal")


class FakeConn:
    def __init__(self):
        self.closed = False

    def close(self):
        self.closed = True


class Hermes:
    """Fake of the Hermes modules the guard imports lazily; every behaviour is a field the test sets."""

    def __init__(self, monkeypatch):
        self.conn = FakeConn()
        self.subs: object = []
        self.connect_error: Exception | None = None
        self.list_error: Exception | None = None
        self.platform = "glasses"
        self.allowed: object = None
        self.allowlist_error: Exception | None = None
        self.profile = "assistant"
        self.created_by = "worker"
        self.config: object = {}
        self.answer: object = json.dumps({"ok": True})
        self.dispatched: list[tuple[str, dict]] = []
        self.connect_calls: list[object] = []
        self.install(monkeypatch)

    def install(self, monkeypatch):
        def package(name):
            module = types.ModuleType(name)
            module.__path__ = []  # type: ignore[attr-defined]
            monkeypatch.setitem(sys.modules, name, module)
            return module

        def child(parent, name, **attrs):
            module = types.ModuleType(f"{parent.__name__}.{name}")
            module.__dict__.update(attrs)
            setattr(parent, name, module)
            monkeypatch.setitem(sys.modules, module.__name__, module)
            return module

        cli, gateway, tools = package("hermes_cli"), package("gateway"), package("tools")
        child(cli, "kanban_db_connect", connect=self.connect)
        child(cli, "kanban_db_notify", list_notify_subs=self.list_notify_subs)
        child(cli, "kanban_db_dispatch", _dispatch_profile_allowlist=self.dispatch_allowlist)
        child(cli, "kanban_db", get_task=self.get_task, list_events=self.list_events)
        child(cli, "config_effective", load_user_config_effective=lambda fail_closed=False: self.config)
        child(cli, "profiles", current_profile_name=lambda default="": self.profile, normalize_profile_name=str.lower)
        child(gateway, "session_context", get_session_env=lambda name, default="": self.platform)
        registry = types.SimpleNamespace(
            dispatch=lambda name, args: self.dispatch(name, args), get_all_tool_names=lambda: list(GUARDED)
        )
        child(tools, "registry", registry=registry)
        self.modules = {"cli": cli, "tools": tools}

    def connect(self, board=None):
        self.connect_calls.append(board)
        if self.connect_error:
            raise self.connect_error
        return self.conn

    def get_task(self, conn, task_id):
        return types.SimpleNamespace(created_by=self.created_by) if task_id == WORKER_TASK else None

    def list_events(self, conn, task_id):
        return [types.SimpleNamespace(kind="created", payload={})]

    def list_notify_subs(self, conn, task_id):
        assert conn is self.conn
        if self.list_error:
            raise self.list_error
        return self.subs

    def dispatch_allowlist(self, normalize):
        if self.allowlist_error:
            raise self.allowlist_error
        return self.allowed

    def dispatch(self, name, args):
        self.dispatched.append((name, args))
        return self.answer


@pytest.fixture
def hermes(monkeypatch):
    """Own MonkeyPatch: the shared one is undone after conftest's leak check, which would flag the fake modules."""
    monkeypatch.setenv("HERMES_KANBAN_TASK", WORKER_TASK)
    monkeypatch.setitem(hg._state, "canary_done", True)
    monkeypatch.setitem(hs._state, "origin_warned", True)
    with pytest.MonkeyPatch.context() as patch:
        yield Hermes(patch)


def session(monkeypatch):
    monkeypatch.delenv("HERMES_KANBAN_TASK", raising=False)


def warnings_of(caplog):
    return [r for r in caplog.records if r.levelno == logging.WARNING and r.name == hg.logger.name]


HAND_OFF = ("kanban_create", {"title": "t", "assignee": "work"})
