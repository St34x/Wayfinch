# SPDX-License-Identifier: Apache-2.0
"""T1.154: edge cases of the hand-off decision table: shell spellings, names, contexts, and known gaps. No Hermes."""

from __future__ import annotations

import time

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
LISTED = hp.Context(worker=False, glasses=True, own_profile="assistant", dispatch_profiles=frozenset({"work"}))


def refused(command: str) -> bool:
    return hp.decide("terminal", {"command": command}, WORKER).refuse


# --------------------------------------------------------------------------------------------
# spellings of `hermes kanban <hand-off>` that a model produces and the table refuses
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "command",
    [
        "HERMES_HOME=/x hermes kanban create x",
        '"hermes" kanban create x',
        "hermes 'kanban' create x",
        "hermes kanban 'create' x",
        'hermes kanban "assign" t_1 work',
        "hermes\tkanban\tcreate x",
        "hermes   kanban   create",
        "hermes\u00a0kanban create x",
        "nohup hermes kanban create x &",
        "uv run hermes kanban create x",
        "timeout 5 hermes kanban create x",
        "sudo -u svc hermes kanban create x",
        "xargs hermes kanban create",
        "hermes kanban create>out.txt",
        "hermes kanban create<<<x",
        "hermes kanban create;ls",
        "hermes kanban --board=side swarm t_1",
        "hermes -p=work kanban reassign t_1 work",
        "python3 -m hermes_cli kanban create x",
        "./hermes kanban create x",
        "/opt/venv/bin/python /opt/hermes/hermes kanban create x",
        "ssh host hermes kanban create x",
        "hermes kanban -- create x",
        "ls && (cd /tmp; hermes kanban assign t_1 work) | cat",
    ],
)
def test_worker_terminal_hand_off_spellings_are_refused(command):
    assert refused(command)


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban\ncreate x",  # two commands: `hermes kanban`, then something called `create`
        "hermes kanban",
        "hermes",
        "hermes kanban show t_1 --json",
        "hermes kanban complete t_1 --summary done",
        "hermes kanban attach t_1 /tmp/out.txt",
    ],
)
def test_worker_terminal_commands_that_do_not_hand_off_pass(command):
    assert not refused(command)


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban boards create side",
        "hermes kanban boards import archive.tar.gz",
        "hermes kanban CREATE x",  # not a Hermes action word: refused as <unknown>
        "hermes kanban unblock t_1",
        "hermes kanban claim t_1",
        "hermes kanban link t_1 t_2",
        "hermes kanban notify-subscribe t_1 --platform glasses",
        "hermes kanban notify-unsubscribe t_1 --platform glasses --chat-id glasses:assistant",
        "hermes kanban request-review t_1 --summary done --reviewer work",
        "hermes kanban dispatch",
        "hermes kanban unlink t_1 t_2",
        "hermes kanban \\\n  create x",
        "python hermes_cli/main.py kanban create x",
        "hermes -p work --model m --provider p --toolsets t --max-turns 3 kanban create x",
        "hermes kanban cre''ate x",
        "he''rmes kanban create x",
        "her\"mes\" kan'ban' cre\\ate x",
    ],
)
def test_worker_terminal_action_outside_the_allowlist_is_refused(command):
    assert refused(command)


def test_refusal_names_only_known_actions():
    for command, action in [("hermes kanban CREATE x", "<unknown>"), ("hermes kanban claim t_1", "claim")]:
        assert hp.handoff_target("terminal", {"command": command}) == f"hermes kanban {action}"
    assert "SECRET" not in hp.decide("terminal", {"command": "hermes kanban SECRET"}, WORKER).message


# --------------------------------------------------------------------------------------------
# names, tool arguments and contexts
# --------------------------------------------------------------------------------------------


def test_own_profile_comparison_ignores_case_and_surrounding_blanks():
    ctx = hp.Context(worker=False, glasses=True, own_profile="  Assistant ")
    assert hp.decide("kanban_create", {"assignee": "assistant"}, ctx).refuse
    assert hp.decide("kanban_create", {"assignee": " ASSISTANT\t"}, ctx).refuse


def test_session_without_own_profile_name_still_applies_the_dispatch_list():
    ctx = hp.Context(worker=False, glasses=True, own_profile="", dispatch_profiles=frozenset({"work"}))
    assert hp.decide("kanban_create", {"assignee": "work"}, ctx) == hp.ALLOW
    assert hp.decide("kanban_create", {"assignee": "ghost"}, ctx).refuse


@pytest.mark.parametrize("assignee", [7, ["work"], {"a": 1}, True, 1.5])
def test_worker_refuses_a_non_text_assignee_without_echoing_it(assignee):
    v = hp.decide("kanban_create", {"assignee": assignee}, WORKER)
    assert v.refuse and v.stop_task and v.target == "<invalid>"


@pytest.mark.parametrize("assignee", ["", None, False, 0])
def test_worker_refuses_a_missing_assignee(assignee):
    assert hp.decide("kanban_create", {"assignee": assignee}, WORKER).target == "<none>"


@pytest.mark.parametrize("reviewer", [" ", "work\nSECRET", ["work"], 7, True])
def test_worker_review_with_an_odd_reviewer_is_still_a_hand_off(reviewer):
    v = hp.decide("kanban_request_review", {"summary": "s", "reviewer": reviewer}, WORKER)
    assert v.refuse and v.target == "<invalid>" and "SECRET" not in v.message


@pytest.mark.parametrize("reviewer", ["", 0, False, None, []])
def test_falsy_reviewer_is_no_hand_off(reviewer):
    assert hp.handoff_target("kanban_request_review", {"reviewer": reviewer}) is None


def test_session_dispatch_list_does_not_apply_to_a_non_glasses_session():
    ctx = hp.Context(worker=False, glasses=False, own_profile="x", dispatch_profiles=frozenset())
    assert hp.decide("kanban_create", {"assignee": "ghost"}, ctx) == hp.ALLOW


def test_dispatch_list_is_ignored_for_a_non_glasses_worker():
    ctx = hp.Context(worker=True, glasses=False, dispatch_profiles=frozenset())
    assert hp.decide("kanban_create", {"assignee": "ghost"}, ctx) == hp.ALLOW


def test_every_refusal_is_a_loop_guard_message_with_no_model_text():
    cases = [
        ("kanban_create", {"assignee": "x\nINJECT"}, WORKER),
        ("kanban_create", {"assignee": "x\nINJECT"}, LISTED),
        ("terminal", {"command": "hermes kanban create INJECT"}, WORKER),
    ]
    for tool, args, ctx in cases:
        v = hp.decide(tool, args, ctx)
        assert v.refuse and v.message.startswith("loop-guard: ") and "INJECT" not in v.message


def test_extra_arguments_are_ignored():
    args = {"assignee": "work", "board": "b", "parents": ["t_1"], "unknown": object()}
    assert hp.decide("kanban_create", args, WORKER).target == "work"


def test_table_is_linear_on_a_megabyte_command():
    started = time.perf_counter()
    for command in ("echo " + "x" * 1_000_000, "hermes " * 150_000, ";" * 1_000_000, "(" * 100_000 + "hermes"):
        hp.handoff_target("terminal", {"command": command})
    assert time.perf_counter() - started < 10


# --------------------------------------------------------------------------------------------
# known gaps: each test states the behaviour a fix must give and is expected to fail until then
# --------------------------------------------------------------------------------------------


@pytest.mark.xfail(strict=True, reason="known gap: a variable that holds only part of the command")
def test_shell_variable_expansion_is_a_hand_off():
    assert refused('h="hermes kanban"; $h create x')


@pytest.mark.parametrize(
    "command",
    [
        'grep -rn "hermes kanban create" docs/',
        'git commit -m "document hermes kanban create"',
        "echo hermes kanban assign",
        "hermes -p work chat -q 'kanban create'",
    ],
)
def test_text_that_only_mentions_a_hand_off_command_passes(command):
    assert not refused(command)


@pytest.mark.xfail(
    strict=True, reason="known gap: `execute_code` can start the CLI with subprocess; only three tools are guarded"
)
def test_code_execution_tool_is_guarded():
    code = "import subprocess\nsubprocess.run(['hermes', 'kanban', 'create', 'x', '--assignee', 'work'])"
    assert hp.decide("execute_code", {"code": code}, WORKER).refuse


@pytest.mark.xfail(strict=True, reason="known gap: a missing assignee is reported as 'not in kanban.dispatch_profiles'")
def test_session_message_for_a_missing_assignee_does_not_blame_the_list():
    v = hp.decide("kanban_create", {"title": "t"}, LISTED)
    assert "dispatch_profiles" not in v.message
