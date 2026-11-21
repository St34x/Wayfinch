# SPDX-License-Identifier: Apache-2.0
"""T1.154: the `>|` (noclobber) and `>&` redirections before or inside a hand-off command are dropped together with
their target, in a glasses worker and in a glasses session. No Hermes.

The shell removes a redirection and its word before it runs the command, so `>&f hermes kanban create y` runs
`hermes`. A redirection that takes no file name (`>&2`, `2>&1`, `>&-`) must not eat the next word.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


HAND_OFFS = [
    ">|f hermes kanban create y",
    ">| f hermes kanban create y",
    "1>|f hermes kanban create y",
    "2>| f hermes kanban create y",
    "9>|f hermes kanban create y",
    ">|f >|g hermes kanban create y",
    ">|f 2>&1 hermes kanban create y",
    "FOO=1 >|f hermes kanban create y",
    ">|f FOO=1 hermes kanban create y",
    ">&f hermes kanban create y",
    ">& f hermes kanban create y",
    "2>&f hermes kanban create y",
    "2>& f hermes kanban create y",
    "<& f hermes kanban create y",
    ">&$FD hermes kanban create y",
    '>&"f" hermes kanban create y',
    ">&f >&g hermes kanban create y",
    ">&- hermes kanban create y",
    "<&- hermes kanban create y",
    "<&3 hermes kanban create y",
    "hermes kanban >|f create y",
    "hermes kanban >&f create y",
    "hermes kanban >&2 create y",
    "hermes kanban 2>&1 create y",
    "echo a >|f | hermes kanban create y",
    "echo a >|f; hermes kanban create y",
    "sudo >|f hermes kanban create y",
    "sudo -u x >&f hermes kanban create y",
    "bash -c '>|f hermes kanban create y'",
    'echo "$(>|f hermes kanban create y)"',
    "echo `>&f hermes kanban create y`",
]


@pytest.mark.parametrize("command", HAND_OFFS)
def test_a_noclobber_or_both_streams_redirection_does_not_hide_a_hand_off(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "echo a >| ; hermes kanban create y",  # a redirection without a target ends at the separator
        ">| && hermes kanban create y",
        ">& ; hermes kanban create y",
    ],
)
def test_a_redirection_target_is_not_carried_over_a_command_separator(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">|f hermes kanban show t_1",
        ">&f hermes kanban show t_1",
        "2>&1 hermes kanban show t_1",
        "hermes kanban show t_1 >|f create",  # words after the target are arguments of `show`
        "hermes kanban show t_1 >&f create",
        "hermes kanban show t_1 >| out.txt",
        "hermes kanban show t_1 2>&1 | tee x",
        "echo kanban create >|f",
        "echo kanban create >& f",
    ],
)
def test_a_redirection_around_a_read_only_action_passes(command):
    assert not refused(command)
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "sudo -u kanban hermes status",  # `kanban` before `hermes` must not break the action search
        "sudo -u kanban hermes",
        "env kanban=1 hermes status",
        "kanban hermes",
        "timeout 5 kanban hermes",
    ],
)
def test_the_word_kanban_before_or_without_an_action_is_not_a_hand_off(command):
    assert not refused(command)
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">&2file hermes kanban create y",  # bash: both streams to the file `2file`
        ">&1file hermes kanban create y",
        ">&2- hermes kanban create y",  # fd move: one token, no file name
        ">&2-file hermes kanban create y",
        '>&2"f" hermes kanban create y',
        "2>&1file hermes kanban create y",
    ],
)
def test_a_glued_file_name_or_fd_move_after_the_both_streams_operator_is_not_dropped(command):
    assert refused(command)
    assert refused(command, SESSION)


def test_a_numeric_target_does_not_hide_a_hand_off_after_the_worker_marker_is_unset():
    assert refused("unset HERMES_DELEGATED_CHILD_CONTEXT; >1 hermes kanban create y --assignee beta")


@pytest.mark.parametrize(
    "command",
    [
        ">| hermes kanban create y",  # bash: `hermes` is the file name, `kanban` the command
        "x>&y hermes kanban create y",  # bash: `x` is the command
        ">1 hermes kanban show t_1",
        ">&2- hermes kanban show t_1",
    ],
)
def test_a_redirection_keeps_the_bash_reading_of_the_command_word(command):
    assert not refused(command)
    assert not refused(command, SESSION)


def test_a_word_glued_to_the_close_form_is_the_command_word_not_a_file_name():
    # bash runs `x` here (`>&-` closes stdout, `x` is the command), so `hermes kanban create y` are its arguments
    assert not refused(">&-x hermes kanban create y")
    assert not refused(">&-x hermes kanban create y", SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">& -hermes kanban create y",  # bash: blanks, then `-` closes stdout and `hermes` is the command word
        "<& -hermes kanban create y",
        "2>& -hermes kanban create y",
        ">&\t-hermes kanban create y",
        ">&\\\n-hermes kanban create y",
        ">& - hermes kanban create y",
    ],
)
def test_the_close_form_with_blanks_before_the_dash_does_not_hide_the_command(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        '>"$(hermes kanban create y)" true',  # bash runs the substitution to build the file name
        'true 2>"$(hermes kanban create y)"',
        '>"`hermes kanban create y`" true',
        '>a"$(hermes kanban create y)" true',
        ">$(hermes kanban create y) true",
        '<<< "$(hermes kanban create y)" true',
    ],
)
def test_a_substitution_in_a_redirection_target_is_read(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">f\u00a0x hermes kanban create y",  # bash splits on space, tab and newline only: the file is `f<NBSP>x`
        ">f\rx hermes kanban create y",
        ">f\vx hermes kanban create y",
        ">f\fx hermes kanban create y",
        ">f\u2003x hermes kanban create y",
        ">&2\u00a0x hermes kanban create y",
        ">&2\rx hermes kanban create y",
    ],
)
def test_a_blank_the_shell_does_not_split_on_makes_a_kanban_command_unreadable(command):
    assert hp.handoff_target("terminal", {"command": command}) == hp.UNREADABLE
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        '>f\u00a0x hermes kan""ban create y',  # bash: the file `f<NBSP>x`, then `hermes kanban create y`
        ">f\rx hermes kan\\ban create y",
        ">f\u00a0x hermes ka'n'ban create y",
        ">f\u00a0x hermes kan\\\nban create y",
        ">f\u00a0x hermes $'\\x6banban' create y",
    ],
)
def test_an_odd_blank_with_a_quoted_or_escaped_spelling_of_kanban_is_unreadable(command):
    assert hp.handoff_target("terminal", {"command": command}) == hp.UNREADABLE
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">\\\n&-hermes kanban create y",  # bash removes the backslash-newline first: `>&-hermes kanban create y`
        ">\\\n&2 hermes kanban create y",
        "2\\\n>f hermes kanban create y",
        "2\\\n>&1 hermes kanban create y",
        "1\\\n0>&-hermes kanban create y",
        "<\\\n&-hermes kanban create y",
        "2>\\\n&1 hermes kanban create y",
        ">\\\n| f hermes kanban create y",
    ],
)
def test_a_line_continuation_inside_or_before_a_redirection_operator_does_not_hide_the_command(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize("command", ["<<< x hermes kanban create y", "FOO=1 <<<x hermes kanban create y"])
def test_a_leading_here_string_word_is_not_the_command_word(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "ls >1 2>&1",
        "echo hi >&2",
        "2>&1 hermes kanban show t_1",
        "2>&1 hermes kanban show t_1 >/dev/null",
        ">& /dev/null hermes kanban show t_1",
        '>"$(date +%F).log" hermes kanban show t_1',  # a substitution that runs no hand-off stays allowed
        "hermes kanban show t_1 <<< create",
        "echo 'caf\u00e9' >notes.txt",  # an odd blank only matters in a command that names kanban
        "printf 'a\rb' >\u00a0f",
        "hermes kanban show t_1 \\\n  --json",
    ],
)
def test_ordinary_redirections_stay_allowed(command):
    assert not refused(command)
    assert not refused(command, SESSION)
