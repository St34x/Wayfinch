# SPDX-License-Identifier: Apache-2.0
"""T1.154: the pure hand-off decision table (tool x context -> verdict). No Hermes import."""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
PLAIN_WORKER = hp.Context(worker=True, glasses=False)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
OTHER_SESSION = hp.Context(worker=False, glasses=False, own_profile="assistant")


def verdict(tool, args, ctx):
    return hp.decide(tool, args, ctx)


# --------------------------------------------------------------------------------------------
# glasses-origin worker: every way to hand work on is refused and stops the task
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("assignee", ["work", "assistant", "default", "alpha"])
def test_worker_kanban_create_is_refused_for_any_assignee(assignee):
    v = verdict("kanban_create", {"title": "t", "assignee": assignee}, WORKER)
    assert v.refuse and v.stop_task and v.target == assignee
    assert v.message == f"loop-guard: refused hand-off to {assignee} (glasses tasks are one hop)"


def test_worker_kanban_create_without_assignee_is_refused():
    v = verdict("kanban_create", {"title": "t"}, WORKER)
    assert v.refuse and v.stop_task and v.target == "<none>"


def test_worker_request_review_with_reviewer_is_refused():
    v = verdict("kanban_request_review", {"summary": "s", "reviewer": "work"}, WORKER)
    assert (v.refuse, v.stop_task, v.target) == (True, True, "work")


@pytest.mark.parametrize(
    "args", [{"summary": "s"}, {"summary": "s", "reviewer": ""}, {"summary": "s", "reviewer": None}]
)
def test_worker_request_review_without_reviewer_passes(args):
    assert not verdict("kanban_request_review", args, WORKER).refuse


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban create 'x' --assignee work",
        "hermes kanban assign t_1 work",
        "hermes kanban reassign t_1 work",
        "hermes kanban swarm t_1",
        "hermes kanban decompose",
        "hermes -p work kanban create x",
        "hermes --profile work kanban --board main create x",
        "hermes kanban --board=main assign t_1 work",
        "/usr/local/bin/hermes kanban reassign t_1 work",
        "cd /tmp && hermes kanban create x",
        "true; hermes kanban swarm t_1",
        'bash -c "hermes kanban create x"',
        "env X=1 hermes kanban assign t_1 work",
        "echo ok | hermes kanban create x",
        "(hermes kanban create x)",
        "$(hermes kanban create x)",
        "python -m hermes_cli.main kanban create x",
    ],
)
def test_worker_terminal_kanban_hand_off_is_refused(command):
    v = verdict("terminal", {"command": command}, WORKER)
    assert v.refuse and not v.stop_task and v.target.startswith("hermes kanban ")  # a text match never blocks the task


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban show t_1",
        "hermes kanban list",
        "hermes kanban comment t_1 hi",
        "hermes kanban complete t_1 --summary done",
        "hermes kanban --board create show t_1",
        "hermes chat -q hi",
        "echo hermes; kanban create",
        "ls kanban create",
        "kanban create",
        "git commit -m 'kanban create'",
        "",
    ],
)
def test_worker_terminal_other_commands_pass(command):
    assert not verdict("terminal", {"command": command}, WORKER).refuse


@pytest.mark.parametrize("args", [{}, {"command": 7}, {"command": None}, {"command": ["hermes", "kanban", "create"]}])
def test_terminal_without_a_text_command_is_refused_in_a_guarded_worker(args):
    v = verdict("terminal", args, WORKER)
    assert v.refuse and not v.stop_task and v.target == hp.UNREADABLE
    assert "could not be read" in v.message
    assert not verdict("terminal", args, PLAIN_WORKER).refuse


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban boards create other",
        "hermes kanban notify-unsubscribe t_1 --platform glasses",
        "hermes kanban claim t_1",
        "hermes kanban request-review t_1 --reviewer work",
        "hermes kanban frobnicate",
    ],
)
def test_worker_terminal_action_outside_the_allowlist_is_refused(command):
    v = verdict("terminal", {"command": command}, WORKER)
    assert v.refuse and not v.stop_task and v.target.startswith("hermes kanban ")


@pytest.mark.parametrize(
    "tool",
    ["kanban_comment", "kanban_complete", "kanban_block", "kanban_show", "web_search", "read_file", "delegate_task"],
)
def test_other_tools_pass_in_a_worker(tool):
    args = {"assignee": "work", "reviewer": "work", "command": "hermes kanban create x"}
    assert hp.handoff_target(tool, args) is None
    assert not verdict(tool, args, WORKER).refuse


# --------------------------------------------------------------------------------------------
# a worker whose task is not a glasses task keeps fanning out (behaviour unchanged)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("tool", "args"),
    [
        ("kanban_create", {"title": "t", "assignee": "work"}),
        ("kanban_request_review", {"summary": "s", "reviewer": "work"}),
        ("terminal", {"command": "hermes kanban create x"}),
    ],
)
def test_non_glasses_worker_is_not_restricted(tool, args):
    assert verdict(tool, args, PLAIN_WORKER) == hp.ALLOW


# --------------------------------------------------------------------------------------------
# glasses session (front desk or a lane): own profile refused with a plain error; nothing is stopped
# --------------------------------------------------------------------------------------------


def test_session_kanban_create_to_another_profile_is_allowed():
    assert verdict("kanban_create", {"title": "t", "assignee": "work"}, SESSION) == hp.ALLOW


@pytest.mark.parametrize("assignee", ["assistant", "Assistant", " assistant "])
def test_session_kanban_create_to_its_own_profile_is_refused(assignee):
    v = verdict("kanban_create", {"title": "t", "assignee": assignee}, SESSION)
    assert v.refuse and not v.stop_task
    assert v.message.startswith("loop-guard:") and "own profile" in v.message


def test_session_with_a_dispatch_list_refuses_a_profile_outside_it():
    ctx = hp.Context(
        worker=False, glasses=True, own_profile="assistant", dispatch_profiles=frozenset({"work", "default"})
    )
    assert verdict("kanban_create", {"assignee": "work"}, ctx) == hp.ALLOW
    assert verdict("kanban_create", {"assignee": "Default"}, ctx) == hp.ALLOW
    v = verdict("kanban_create", {"assignee": "ghost"}, ctx)
    assert v.refuse and not v.stop_task and "kanban.dispatch_profiles" in v.message
    assert verdict("kanban_create", {"assignee": "assistant"}, ctx).refuse


def test_session_with_an_empty_dispatch_list_refuses_every_hand_off():
    ctx = hp.Context(worker=False, glasses=True, own_profile="assistant", dispatch_profiles=frozenset())
    assert verdict("kanban_create", {"assignee": "work"}, ctx).refuse


def test_session_tool_rules_cover_kanban_create_only():
    assert not verdict("kanban_request_review", {"reviewer": "assistant"}, SESSION).refuse


@pytest.mark.parametrize(
    "command",
    [f"hermes kanban {a} x" for a in sorted(hp.HAND_OFF_ACTIONS)]
    + ["her''mes kanban cre\"ate\" x", "hermes kanban \\\n create"],
)
def test_session_terminal_hand_off_is_a_plain_refusal(command):
    v = verdict("terminal", {"command": command}, SESSION)
    assert v.refuse and not v.stop_task and "kanban_create tool" in v.message


@pytest.mark.parametrize(
    "command", ["hermes kanban show t_1", "hermes kanban notify-unsubscribe t_1", "ls", "git status"]
)
def test_session_terminal_other_commands_pass(command):
    assert not verdict("terminal", {"command": command}, SESSION).refuse


def test_session_terminal_without_a_text_command_is_refused():
    assert verdict("terminal", {"command": None}, SESSION).refuse


def test_unknown_kanban_tool_is_refused_in_a_guarded_worker_only():
    v = verdict("kanban_frobnicate", {}, WORKER)
    assert v.refuse and not v.stop_task and v.target == hp.UNKNOWN_TOOL
    assert not verdict("kanban_frobnicate", {}, PLAIN_WORKER).refuse
    assert not verdict("kanban_frobnicate", {}, SESSION).refuse
    assert not any(
        verdict(t, {}, WORKER).refuse for t in sorted(hp.KANBAN_TOOLS - {"kanban_create", "kanban_request_review"})
    )


def test_non_glasses_session_is_not_restricted():
    assert verdict("kanban_create", {"assignee": "assistant"}, OTHER_SESSION) == hp.ALLOW


# --------------------------------------------------------------------------------------------
# model-supplied text never reaches the message
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("name", ["work\nSECRET", "x" * 65, "a b", "../../etc", "d\u00e9v", "-work", "work; rm"])
def test_unusual_targets_are_replaced_not_echoed(name):
    v = verdict("kanban_create", {"assignee": name}, WORKER)
    assert v.refuse and v.target == "<invalid>"
    assert name not in v.message and len(v.message) < 160


def test_non_text_target_is_replaced():
    assert verdict("kanban_create", {"assignee": None}, WORKER).target == "<none>"
    assert verdict("kanban_create", {"assignee": 7}, WORKER).target == "<invalid>"
    assert verdict("kanban_request_review", {"reviewer": ["work"]}, WORKER).target == "<invalid>"


def test_message_never_contains_title_body_or_command():
    args = {"title": "TITLE-TEXT", "body": "BODY-TEXT", "assignee": "work"}
    v = verdict("kanban_create", args, WORKER)
    assert "TITLE-TEXT" not in v.message and "BODY-TEXT" not in v.message
    v = verdict("terminal", {"command": "hermes kanban create SECRET-TITLE"}, WORKER)
    assert "SECRET-TITLE" not in v.message


def test_guarded_tools_are_exactly_the_three():
    assert frozenset({"kanban_create", "kanban_request_review", "terminal"}) == hp.GUARDED_TOOLS
