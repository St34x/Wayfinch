# SPDX-License-Identifier: Apache-2.0
"""T1.154: the ``pre_tool_call`` hook glue with fakes for the Hermes side (no Hermes import, conftest.py).

The bindings to real Hermes code are covered by test_handoff_guard_live.py.
"""

from __future__ import annotations

import logging

import pytest

from glasses import handoff_guard as hg
from glasses import handoff_policy as hp
from glasses import handoff_scope as hs

SECRETS = {"title": "TITLE-TEXT", "body": "BODY-TEXT"}
HAND_OFF = ("kanban_create", {"title": "t", "assignee": "work"})


class Seams:
    """Replaces the three functions that talk to Hermes; records what the hook asked for."""

    def __init__(self, monkeypatch, *, glasses: object = True, session: object = None, stop: object = True):
        self.glasses_calls: list[str] = []
        self.stops: list[str] = []
        self.session_calls = 0
        self.glasses, self.session, self.stop = glasses, session, stop
        monkeypatch.setattr(hs, "task_in_scope", self._task_is_glasses)
        monkeypatch.setattr(hg, "_session_context", self._session_context)
        monkeypatch.setattr(hg, "_stop_task", self._stop_task)

    def _task_is_glasses(self, task_id):
        self.glasses_calls.append(task_id)
        if isinstance(self.glasses, Exception):
            raise self.glasses
        return self.glasses

    def _session_context(self):
        self.session_calls += 1
        if isinstance(self.session, Exception):
            raise self.session
        return self.session or hp.Context(worker=False, glasses=False)

    def _stop_task(self, reason):
        self.stops.append(reason)
        if isinstance(self.stop, Exception):
            raise self.stop
        return self.stop

    def untouched(self):
        return not (self.glasses_calls or self.stops or self.session_calls)


@pytest.fixture(autouse=True)
def _canary_done(monkeypatch):
    """The canary reads the Hermes tool registry; test_handoff_scope_canary.py covers it with fakes."""
    monkeypatch.setitem(hg._state, "canary_done", True)
    monkeypatch.setitem(hs._state, "origin_warned", True)


@pytest.fixture
def worker_env(monkeypatch):
    monkeypatch.setenv("HERMES_KANBAN_TASK", "t_abc123")


@pytest.fixture
def session_env(monkeypatch):
    monkeypatch.delenv("HERMES_KANBAN_TASK", raising=False)


def warnings_of(caplog):
    return [r for r in caplog.records if r.levelno == logging.WARNING and r.name == hg.logger.name]


# --------------------------------------------------------------------------------------------
# tools that cannot hand work on cost nothing: no board read, no log, no directive
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("tool", "args"),
    [
        ("kanban_comment", {"body": "x", "assignee": "work"}),
        ("kanban_complete", {"summary": "s"}),
        ("kanban_block", {"reason": "r"}),
        ("web_search", {"query": "q"}),
        ("terminal", {"command": "ls -la"}),
        ("terminal", {"command": "hermes kanban show t_1"}),
        ("terminal", {"command": "git commit -m 'hermes kanban create'"}),
        ("kanban_request_review", {"summary": "s"}),
    ],
)
def test_calls_that_are_not_hand_offs_pass_without_a_board_read(monkeypatch, worker_env, caplog, tool, args):
    seams = Seams(monkeypatch, glasses=RuntimeError("must not be called"), stop=RuntimeError("must not be called"))
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call(tool, args) is None
    assert seams.untouched() and not warnings_of(caplog)


# --------------------------------------------------------------------------------------------
# glasses-origin worker
# --------------------------------------------------------------------------------------------


def test_worker_hand_off_is_blocked_stops_the_task_and_logs_once(monkeypatch, worker_env, caplog):
    seams = Seams(monkeypatch)
    args = {"assignee": "work", **SECRETS}
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call("kanban_create", args, task_id="x", session_id="s")
    message = "loop-guard: refused hand-off to work (glasses tasks are one hop)"
    assert directive == {"action": "block", "message": message}
    assert seams.glasses_calls == ["t_abc123"] and seams.stops == [message]
    (record,) = warnings_of(caplog)
    text = record.getMessage()
    assert "t_abc123" in text and "kanban_create" in text and "work" in text
    assert "TITLE-TEXT" not in caplog.text and "BODY-TEXT" not in caplog.text


def test_worker_terminal_hand_off_is_refused_without_stopping_the_task_or_logging_the_command(
    monkeypatch, worker_env, caplog
):
    seams = Seams(monkeypatch)
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call("terminal", {"command": "hermes kanban create SECRET-TITLE --assignee work"})
    assert directive and directive["action"] == "block" and directive["message"].startswith("loop-guard:")
    assert not seams.stops  # a text match can misfire: the task keeps running
    assert "SECRET-TITLE" not in caplog.text and "SECRET-TITLE" not in directive["message"]
    assert "hermes kanban create" in warnings_of(caplog)[0].getMessage()


def test_worker_review_request_with_reviewer_is_blocked(monkeypatch, worker_env):
    seams = Seams(monkeypatch)
    directive = hg.pre_tool_call("kanban_request_review", {"summary": "s", "reviewer": "work"})
    assert directive and directive["message"].startswith("loop-guard:") and len(seams.stops) == 1


def test_worker_without_a_glasses_subscription_still_fans_out(monkeypatch, worker_env, caplog):
    seams = Seams(monkeypatch, glasses=False)
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call("kanban_create", {"assignee": "work"}) is None
    assert seams.glasses_calls == ["t_abc123"] and not seams.stops and not warnings_of(caplog)


def test_a_failed_stop_does_not_let_the_hand_off_through(monkeypatch, worker_env, caplog):
    for stop in (False, RuntimeError("db locked")):
        seams = Seams(monkeypatch, stop=stop)
        caplog.clear()
        with caplog.at_level(logging.DEBUG):
            directive = hg.pre_tool_call("kanban_create", {"assignee": "work"})
        assert directive and directive["action"] == "block" and len(seams.stops) == 1
        assert any("could not stop" in r.getMessage() for r in warnings_of(caplog))


def test_non_dict_args_are_treated_as_empty(monkeypatch, worker_env):
    Seams(monkeypatch)
    directive = hg.pre_tool_call("kanban_create", None)
    assert directive and "<none>" in directive["message"]


@pytest.mark.parametrize("args", [None, {}, {"command": 7}, {"cmd": "hermes kanban create x"}])
def test_a_terminal_call_without_a_text_command_is_refused_in_a_glasses_worker(monkeypatch, worker_env, args):
    seams = Seams(monkeypatch)
    directive = hg.pre_tool_call("terminal", args)
    assert directive and directive["message"].startswith("loop-guard:") and not seams.stops


def test_a_terminal_call_without_a_text_command_passes_in_a_worker_outside_glasses_scope(monkeypatch, worker_env):
    Seams(monkeypatch, glasses=False)
    assert hg.pre_tool_call("terminal", None) is None


@pytest.mark.parametrize("name", ["kanban_frobnicate", "kanban_", "kanban_create2"])
def test_an_unknown_kanban_tool_is_refused_in_a_glasses_worker_and_passes_elsewhere(monkeypatch, worker_env, name):
    seams = Seams(monkeypatch)
    directive = hg.pre_tool_call(name, {})
    assert directive and "update the glasses plugin" in directive["message"] and not seams.stops
    Seams(monkeypatch, glasses=False)
    assert hg.pre_tool_call(name, {}) is None
    assert hg.pre_tool_call("frobnicate", {}) is None


def test_a_raising_target_reader_refuses_with_the_unverified_message(monkeypatch, worker_env, caplog):
    Seams(monkeypatch)

    def boom(tool_name, args):
        raise RuntimeError("SECRET-ARG")

    monkeypatch.setattr(hp, "handoff_target", boom)
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call(*HAND_OFF) == {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
    assert "RuntimeError" in caplog.text and "SECRET-ARG" not in caplog.text


@pytest.mark.parametrize("variable", ["HERMES_SESSION_SOURCE", "HERMES_KANBAN_RUN_ID"])
def test_worker_variables_without_a_task_id_refuse_the_hand_off(monkeypatch, caplog, variable):
    seams = Seams(monkeypatch, glasses=False)
    monkeypatch.delenv("HERMES_KANBAN_TASK", raising=False)
    monkeypatch.setenv(variable, "kanban" if variable == "HERMES_SESSION_SOURCE" else "42")
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call(*HAND_OFF)
    assert directive == {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
    (record,) = warnings_of(caplog)
    assert "ScopeUnverified" in record.getMessage() and not seams.stops and not seams.glasses_calls


# --------------------------------------------------------------------------------------------
# glasses session: a plain error, nothing is stopped
# --------------------------------------------------------------------------------------------


def test_session_hand_off_to_its_own_profile_is_a_plain_error(monkeypatch, session_env, caplog):
    ctx = hp.Context(worker=False, glasses=True, own_profile="assistant")
    seams = Seams(monkeypatch, session=ctx)
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call("kanban_create", {"assignee": "assistant"})
    assert directive and directive["message"].startswith("loop-guard:")
    assert not seams.stops and not seams.glasses_calls


def test_session_hand_off_to_another_profile_passes(monkeypatch, session_env):
    seams = Seams(monkeypatch, session=hp.Context(worker=False, glasses=True, own_profile="assistant"))
    assert hg.pre_tool_call("kanban_create", {"assignee": "work"}) is None
    assert seams.session_calls == 1 and not seams.stops


@pytest.mark.parametrize(
    ("command", "refused"),
    [
        ("hermes kanban create x --assignee work", True),
        ("her''mes kan\"\"ban assign t_1 work", True),
        ("python -m hermes_cli.main kanban request-review t_1", True),
        ("hermes kanban boards && hermes kanban create x --assignee work", True),
        ('X="$(2>/dev/null hermes kanban create x)"', True),
        ("hermes kanban show t_1", False),
        ("hermes kanban notify-unsubscribe t_1", False),
        ("grep -rn 'hermes kanban create' docs/", False),
    ],
)
def test_session_terminal_hand_off_is_a_plain_error_and_stops_nothing(monkeypatch, session_env, command, refused):
    seams = Seams(monkeypatch, session=hp.Context(worker=False, glasses=True, own_profile="assistant"))
    directive = hg.pre_tool_call("terminal", {"command": command})
    assert bool(directive) is refused and not seams.stops and not seams.glasses_calls
    assert hg.pre_tool_call("kanban_create", {"assignee": "work"}) is None


def test_other_platform_session_passes(monkeypatch, session_env):
    Seams(monkeypatch)
    assert hg.pre_tool_call("kanban_create", {"assignee": "assistant"}) is None


# --------------------------------------------------------------------------------------------
# fails closed, for hand-off attempts only
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("tool", "args"),
    [
        ("kanban_create", {"assignee": "work"}),
        ("kanban_request_review", {"reviewer": "work"}),
        ("terminal", {"command": "hermes kanban assign t_1 work"}),
    ],
)
def test_unreadable_board_refuses_the_hand_off(monkeypatch, worker_env, caplog, tool, args):
    seams = Seams(monkeypatch, glasses=OSError("database is locked"))
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call(tool, args)
    assert directive == {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
    assert hg.UNVERIFIED_MESSAGE.startswith("loop-guard:") and not seams.stops
    (record,) = warnings_of(caplog)
    assert "OSError" in record.getMessage() and "database is locked" not in caplog.text


def test_unreadable_session_refuses_a_kanban_create(monkeypatch, session_env):
    Seams(monkeypatch, session=RuntimeError("no config"))
    assert hg.pre_tool_call("kanban_create", {"assignee": "work"}) == {
        "action": "block",
        "message": hg.UNVERIFIED_MESSAGE,
    }


def test_a_broken_guard_leaves_other_tools_alone(monkeypatch, worker_env):
    Seams(monkeypatch, glasses=OSError("x"))
    assert hg.pre_tool_call("web_search", {"query": "q"}) is None
    assert hg.pre_tool_call("terminal", {"command": "ls"}) is None


def test_without_hermes_the_hand_off_is_refused(worker_env):
    """No seam faked: the real bindings need Hermes modules, which this venv lacks."""
    assert hg.pre_tool_call("kanban_create", {"assignee": "work"}) == {
        "action": "block",
        "message": hg.UNVERIFIED_MESSAGE,
    }


def test_hook_accepts_the_payload_fields_hermes_sends(monkeypatch, worker_env):
    Seams(monkeypatch, glasses=False)
    extra = {"task_id": "", "session_id": "s", "tool_call_id": "c", "turn_id": "t", "telemetry_schema_version": 1}
    assert hg.pre_tool_call(tool_name="kanban_create", args={"assignee": "work"}, **extra) is None
