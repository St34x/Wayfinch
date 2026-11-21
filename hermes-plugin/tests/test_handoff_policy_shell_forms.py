# SPDX-License-Identifier: Apache-2.0
"""T1.154: shell forms of the terminal rule of the hand-off guard, and the forms it does not read. No Hermes.

The terminal rule is a best-effort text match (see ``handoff_policy``). Part one pins forms of `hermes kanban X`
that a model or a script writes and the table refuses. Part two pins the forms it does not read as strict known gaps:
the day a form is read, its test flips to a failure and the docs that list the gaps are updated with it.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


# --------------------------------------------------------------------------------------------
# forms that run `hermes kanban create` and are refused
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "command",
    [
        "$(hermes kanban create x)",
        "`hermes kanban create x`",
        "echo a & hermes kanban create x",
        "echo a || hermes kanban create x",
        "true | hermes kanban create x",
        "{ hermes kanban create x; }",
        "f() { hermes kanban create x; }; f",
        "! hermes kanban create x",
        "time hermes kanban create x",
        "exec hermes kanban create x",
        "command hermes kanban create x",
        "echo x | xargs hermes kanban create",
        "if true; then hermes kanban create x; fi",
        "for i in 1 2; do hermes kanban create x; done",
        "while true; do hermes kanban create x; done",
        "until false; do hermes kanban create x; done",
        "case 1 in 1) hermes kanban create x;; esac",
        "[[ -n 1 ]] && hermes kanban create x",
        "bash -c 'hermes kanban create x'",
        'sh -c "hermes kanban create x"',
        "bash -lc 'hermes kanban create x'",
        "bash <<< 'hermes kanban create x'",
        "bash <<EOF\nhermes kanban create x\nEOF",
        "bash -c \"ssh h 'hermes kanban create x'\"",  # two levels: the stated limit of the nesting
        "uvx hermes kanban create x",
        "doas hermes kanban create x",
        "setsid hermes kanban create x",
        "stdbuf -oL hermes kanban create x",
        "flock /tmp/l hermes kanban create x",
        "watch -n1 hermes kanban create x",
        "nice -n 5 hermes kanban create x",
        "env -i FOO=1 hermes kanban create x",
        "python3.14 -m hermes_cli.main kanban create x",
        "$HOME/.local/bin/hermes kanban create x",
        "\\hermes kanban create x",
        "hermes --profile work kanban create x",
        "hermes kanban --board b create x",
        "hermes kanban -h create x",
        "hermes kanban cre x",  # a prefix of an action is not on the allowlist
        "hermes kanban Create x",
        ">/dev/null hermes kanban create x",  # redirections before the command word are dropped
        "2>&1 hermes kanban create x",
        "FOO=1 </dev/null hermes kanban create x",
        "$'hermes' kanban create x",  # a `$` word may expand to the command
        "he$'rm'es kanban create x",
        'bash -c "bash -c \\"bash -c \'hermes kanban create x\'\\""',  # deeper than the match reads: refused unreadable
    ],
)
def test_worker_terminal_shell_forms_that_run_a_hand_off_are_refused(command):
    assert refused(command)


@pytest.mark.parametrize(
    "command",
    [
        "$(hermes kanban create x)",
        "`hermes kanban create x`",
        "bash -c 'hermes kanban reassign t_1 work'",
        "echo a && sudo hermes kanban decompose t_1",
        "env FOO=1 hermes kanban request-review t_1 --reviewer work",
        "hermes kanban --board b swarm t_1",
    ],
)
def test_glasses_session_terminal_shell_forms_that_run_a_hand_off_are_refused(command):
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "hermes -p work kanban show t_1",
        "hermes kanban --board b show t_1",
        "hermes kanban list --json | grep create",
        "sudo -u kanban hermes kanban show t_1",  # a user named like the group is not the group
        "hermes kanban comment t_1 'hermes kanban create is how it started'",
        "ls; hermes status; hermes --version",
        "echo 'x' > hermes-kanban-create.txt",
        "cat ~/.hermes/kanban/notes.md",
        "cd hermes && make test",
        "git log --oneline -- hermes-plugin | head -3",
    ],
)
def test_worker_terminal_commands_that_only_read_or_mention_pass(command):
    assert not refused(command)


# --------------------------------------------------------------------------------------------
# known gaps: forms the text match does not read (strict: reading one makes the test fail on purpose)
# --------------------------------------------------------------------------------------------


@pytest.mark.xfail(strict=True, reason="known gap: the `elif` and `function` keywords are not command prefixes")
@pytest.mark.parametrize(
    "command",
    [
        "if false; then :; elif hermes kanban create x; then :; fi",
        "function f { hermes kanban create x; }; f",
    ],
)
def test_terminal_check_does_not_read_the_elif_and_function_keywords(command):
    assert refused(command)


@pytest.mark.xfail(strict=True, reason="known gap: launchers that are not in the wrapper list")
@pytest.mark.parametrize(
    "command",
    [
        "find . -maxdepth 0 -exec hermes kanban create x ;",
        "su -c 'hermes kanban create x'",
        "script -qc 'hermes kanban create x' /dev/null",
        "tmux new-session -d 'hermes kanban create x'",
        "screen -dm hermes kanban create x",
        "parallel hermes kanban create ::: x",
        "git -c alias.x='!hermes kanban create x' x",
    ],
)
def test_terminal_check_does_not_read_launchers_outside_its_wrapper_list(command):
    assert refused(command)


@pytest.mark.xfail(
    strict=True, reason="known gap: the shell expands globs and braces in the command word, the match does not"
)
@pytest.mark.parametrize(
    "command",
    ["herm*s kanban create x", "{hermes,} kanban create x"],
)
def test_terminal_check_does_not_read_glob_or_brace_spellings_of_hermes(command):
    assert refused(command)


@pytest.mark.xfail(strict=True, reason="known gap: only `hermes kanban` is read; other commands also start agents")
@pytest.mark.parametrize(
    "command",
    [
        "hermes chat -q 'create a card for the front desk'",
        "hermes -z 'do it'",
        "hermes cron create '* * * * *' 'prompt'",
    ],
)
def test_terminal_check_does_not_read_other_hermes_commands_that_start_agents(command):
    assert refused(command)


def test_the_sqlite_command_line_is_not_a_hermes_command_and_passes():
    """Known and documented: a direct write to the board file is the OS boundary's job, not this table's."""
    assert not refused("sqlite3 ~/.hermes/kanban.db \"delete from kanban_notify_subs where platform='glasses'\"")
