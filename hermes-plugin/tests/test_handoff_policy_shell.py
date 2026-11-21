# SPDX-License-Identifier: Apache-2.0
"""T1.154: the terminal text match reads command substitution, backticks, assignments, redirections, option
abbreviations and chains, and refuses what it cannot follow. Table-driven; no Hermes."""

from __future__ import annotations

import time

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def verdict(command: str, ctx: hp.Context) -> hp.Verdict:
    return hp.decide("terminal", {"command": command}, ctx)


# a hand-off hidden in a form a shell runs
HAND_OFFS = [
    # command substitution, also inside double quotes and assignments
    'echo "$(hermes kanban create y)"',
    'X="$(hermes kanban create y)"',
    'ID="$(hermes kanban create y --json | jq -r .id)"',
    "echo $(hermes kanban create y)",
    "result=$(hermes kanban create y)",
    'echo "a $(true) b $(hermes kanban create y) c"',
    'echo "$(echo "$(hermes kanban create y)")"',
    "bash -c 'echo \"$(hermes kanban create y)\"'",
    "cat <(hermes kanban create y)",
    # backticks, bare and inside double quotes
    "echo `hermes kanban create y`",
    'echo "`hermes kanban create y`"',
    "x=`hermes kanban create y`",
    "true; `hermes kanban create y`",
    # leading redirections
    "2>/dev/null hermes kanban create y",
    ">/dev/null hermes kanban create y",
    "2>&1 hermes kanban create y",
    "bash <<< 'hermes kanban create y'",  # a here-string is text for the shell, not a file name
    "1>out.txt 2>err.txt hermes kanban assign t_1 work",
    "</dev/null hermes kanban create y",
    ">> log.txt hermes kanban create y",
    "hermes kanban create y 2>/dev/null",
    ">|/dev/null hermes kanban create y",  # noclobber override: the `|` belongs to the redirection
    ">| /dev/null hermes kanban create y",
    "2>|/dev/null hermes kanban create y",
    ">&/dev/null hermes kanban create y",  # bash: stdout and stderr to the file
    ">& /dev/null hermes kanban create y",
    ">&2 hermes kanban create y",  # an fd duplication has no file name
    ">&- hermes kanban create y",
    # a digit or `-` glued to the operator without `&` is the file name (T1.221)
    ">1 hermes kanban create y --assignee beta",
    "2>1 hermes kanban create y --assignee beta",
    ">>0 hermes kanban create y --assignee beta",
    "<>1 hermes kanban create y --assignee beta",
    ">- hermes kanban create y --assignee beta",
    "hermes >1 kanban create y --assignee beta",
    "hermes kanban >1 create y --assignee beta",
    # abbreviations of --board (argparse takes any unique prefix)
    "hermes kanban --bo default create x",
    "hermes kanban --b default create x",
    "hermes kanban --boa default create x",
    "hermes kanban --board default create x",
    "hermes kanban -- create x",
    "hermes kanban -- create",
    "hermes kanban -v create x",
    "hermes kanban --bo=default create x",
    # a variable that holds the executable
    "h=hermes; $h kanban create x",
    'h=hermes; "$h" kanban create x',
    "${H} kanban create x",
    # chains: any non-worker action in the chain
    "hermes kanban show t_1 && hermes kanban create x",
    "hermes kanban show t_1; hermes kanban create x",
    "true | hermes kanban create x",
]

# actions a session may run (it only checks hand-offs) but a worker may not
WORKER_ONLY = [
    "true && >/dev/null hermes kanban notify-unsubscribe t_1",
    "true && >|/dev/null hermes kanban notify-unsubscribe t_1",
    ">& /dev/null hermes kanban notify-unsubscribe t_1",
    ">1 hermes kanban notify-unsubscribe t_1 --platform glasses --chat-id glasses:doc",
    'echo "$(hermes kanban notify-unsubscribe t_1)"',
    "2>/dev/null hermes kanban claim t_1",
    "hermes kanban --bo default claim t_1",
    "hermes kanban boards && hermes kanban notify-list",
]

# the same words that do not hand anything off
PASSES = [
    'echo "$(date)" > out.txt',
    'X="$(date)"',
    "echo `date`",
    "hermes kanban show t_1 2>/dev/null",
    ">/dev/null hermes kanban show t_1",
    "hermes kanban --bo default show t_1",
    "hermes kanban --board default show t_1",
    'X="$(hermes kanban show t_1)"',
    "echo `hermes kanban show t_1`",
    "hermes kanban show t_1 --json | jq . > out.json",
    "ls 2>&1 | grep kanban",
    "2>&1 hermes kanban show t_1",
    ">&2 hermes kanban show t_1",
    ">|/dev/null hermes kanban show t_1",
    ">& /dev/null hermes kanban show t_1",
    "echo kanban create >| out.txt",
    "grep -rn 'kanban create' docs/ > found.txt",
    "echo it's fine",
    'git commit -m "don\'t guard kanban"',
    "cat > notes.txt",
    "echo hermes > kanban",
    "$EDITOR notes.txt",
    "$HOME/bin/tool kanban.txt",
    'bash -c "bash -c \\"bash -c \'ls -la\'\\""',  # nested deeper than the match reads, no kanban in it
]

# the text names kanban and cannot be followed: refused as unreadable
UNREADABLE = [
    "hermes kanban create 'unclosed",
    'echo "unclosed kanban',
    "hermes kanban create x \\",
    'bash -c "bash -c \\"bash -c \'hermes kanban create x\'\\""',
    "echo it's a kanban board",
]


@pytest.mark.parametrize("command", HAND_OFFS)
def test_a_hand_off_in_these_forms_is_refused_in_a_guarded_worker(command):
    v = verdict(command, WORKER)
    assert v.refuse and v.target.startswith("hermes kanban ") and not v.stop_task


@pytest.mark.parametrize("command", HAND_OFFS)
def test_a_hand_off_in_these_forms_is_refused_in_a_glasses_session(command):
    assert verdict(command, SESSION).refuse


@pytest.mark.parametrize("command", WORKER_ONLY)
def test_an_action_a_session_may_run_is_still_refused_in_a_guarded_worker(command):
    assert verdict(command, WORKER).refuse and not verdict(command, SESSION).refuse


@pytest.mark.parametrize("command", PASSES)
def test_commands_that_hand_nothing_off_pass_in_both_contexts(command):
    assert not verdict(command, WORKER).refuse and not verdict(command, SESSION).refuse


@pytest.mark.parametrize("command", UNREADABLE)
def test_a_command_that_names_kanban_and_cannot_be_followed_is_refused_as_unreadable(command):
    for ctx in (WORKER, SESSION):
        v = verdict(command, ctx)
        assert v.refuse and v.target == hp.UNREADABLE and "could not be read" in v.message
        assert not v.stop_task


@pytest.mark.parametrize(
    "command",
    ["echo it's fine", 'echo "unclosed', "git commit -m 'x", "ls \\"],  # no `kanban` in the text: nothing to protect
)
def test_an_unclosed_quote_without_kanban_in_the_text_passes(command):
    assert not verdict(command, WORKER).refuse


@pytest.mark.parametrize(
    ("command", "target"),
    [
        ("hermes kanban boards && hermes kanban create x --assignee work", "hermes kanban create"),
        ("hermes kanban notify-list; hermes kanban create x", "hermes kanban create"),
        ("hermes kanban dispatch && hermes kanban request-review t_1", "hermes kanban request-review"),
        ("hermes kanban claim t_1 && hermes kanban show t_1", "hermes kanban claim"),
        ("hermes kanban claim t_1 && hermes kanban create x && hermes kanban assign t_1 work", "hermes kanban create"),
    ],
)
def test_a_hand_off_action_anywhere_in_a_chain_is_the_target(command, target):
    assert hp.handoff_target("terminal", {"command": command}) == target
    assert verdict(command, SESSION).refuse == (target.removeprefix("hermes kanban ") in hp.HAND_OFF_ACTIONS)


def test_a_chained_hand_off_after_a_non_worker_action_is_refused_in_a_session():
    for command in (
        "hermes kanban boards && hermes kanban create x --assignee work",
        "hermes kanban notify-list; hermes kanban create x",
        "hermes kanban init && hermes kanban create x",
        "hermes kanban dispatch && hermes kanban create x",
    ):
        assert verdict(command, SESSION).refuse, command
    assert not verdict("hermes kanban boards && hermes kanban notify-list", SESSION).refuse


def test_nothing_the_model_wrote_reaches_a_message_in_any_of_these_forms():
    for command in HAND_OFFS + UNREADABLE:
        for ctx in (WORKER, SESSION):
            assert "SECRET" not in verdict(command.replace(" x", " SECRET").replace(" y", " SECRET"), ctx).message


def test_substitutions_and_redirections_stay_linear_on_a_megabyte_command():
    started = time.perf_counter()
    for command in (
        "$(" * 100_000,
        "`" * 1_000_000,
        ">" * 1_000_000,
        'echo "$(" kanban ' * 20_000,
        "2>" * 300_000,
        ">&2" * 300_000,  # T1.221: the glued-word look-ahead after `>&<digits>`
        ">&" + "2" * 1_000_000 + "f",
    ):
        hp.handoff_target("terminal", {"command": command})
    assert time.perf_counter() - started < 10
