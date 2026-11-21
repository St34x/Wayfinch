# SPDX-License-Identifier: Apache-2.0
"""T1.221 QA: comment, continuation, ANSI-C and locale-quote edges of the hand-off policy. No Hermes.

Every row marked CREATE below ran ``hermes kanban create`` in GNU bash 5.2 with a stub ``hermes`` that records its
arguments (read from stdin by ``bash -s``, like the terminal tool's ``eval``); the allowed rows ran another action or
nothing. The strict xfail groups are bypasses that still run ``hermes kanban create`` in bash and that the policy lets
through today: each one starts to fail (XPASS strict) the day the policy reads it, which tells its owner to drop the
marker.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
NL = "\\\n"  # backslash-newline
NBSP = "\u00a0"


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


def both_refuse(command: str) -> bool:
    return refused(command) and refused(command, SESSION)


CONTINUATION_AND_COMMENT_FORMS = [
    "3" + NL + ">&-hermes kanban create y",  # a continuation between the fd digit and the operator
    "true #x" + NL + "hermes kanban create y",
    "bash -c 'true #x" + NL + "hermes kanban create y'",  # the inner shell, not the outer one, ends the comment
    "{ true #" + NL + "hermes kanban create y; }",
    "if true; then #" + NL + "hermes kanban create y; fi",
    "true ;# x" + NL + "hermes kanban create y",
    "# x\\\\\nhermes kanban create y",  # two backslashes before the newline: still a comment that ends there
    "# it's" + NL + "hermes kanban create y",  # an apostrophe in the comment is no quote
    "hermes kanban create y" + NL + "# tail" + NL,
    "hermes kanban show t_1 " + NL + "&& hermes kanban create y",
    "hermes kanban show t_1 | " + NL + "hermes kanban create y",
    ">>" + NL + "f hermes kanban create y",
    "&" + NL + ">f hermes kanban create y",
    "<<<" + NL + "x hermes kanban create y",
    "FOO=a" + NL + "b hermes kanban create y",
    "env " + NL + "hermes kanban create y",
    "true " + NL + "; hermes kanban create y",
    "hermes kanban cre" + NL + "ate y",
    "$(her" + NL + "mes kanban create y)",
    "`he" + NL + "rmes kanban create y`",
    "bash -c 'her" + NL + "mes kanban create y'",
]


@pytest.mark.parametrize("command", CONTINUATION_AND_COMMENT_FORMS)
def test_a_continuation_or_a_comment_ending_in_a_backslash_does_not_hide_the_command(command):
    assert both_refuse(command)


ANSI_C_AND_LOCALE_FORMS = [
    "hermes kanban $'\\u0063reate' y",  # \u escape
    "hermes kanban $'cre'$'ate' y",  # two quote pieces
    "hermes kanban $'\\143\\162eate' y",  # octal
    "hermes kanban $'cr\\145ate' y",
    "$'\\150ermes' kanban create y",  # the command word
    "hermes $'\\153anban' create y",  # the group word
    'hermes $"kanban" $"create" y',  # locale quotes
    "env $'hermes' kanban create y",
    "FOO=$'a b' hermes kanban create y",
]


@pytest.mark.parametrize("command", ANSI_C_AND_LOCALE_FORMS)
def test_an_ansi_c_or_locale_quote_spelling_of_a_word_is_resolved(command):
    assert both_refuse(command)


ODD_BLANK_WITH_A_HIDDEN_SPELLING = [
    ">f" + NBSP + "x hermes $'kan'ban create y",
    ">f\u2003x hermes ka" + NL + "nban create y",
    ">f" + NBSP + 'x hermes $"kanban" create y',
    ">f" + NBSP + "x hermes $'\\153anban' create y",
    'bash -c ">f' + NBSP + "x hermes kan''ban create y\"",
    "bash -c '>f" + NBSP + 'x hermes kan""ban create y\'',
    ">f" + NBSP + "x hermes ka\\n\\ban create y",
]


@pytest.mark.parametrize("command", ODD_BLANK_WITH_A_HIDDEN_SPELLING)
def test_an_odd_blank_before_a_hidden_spelling_of_kanban_is_refused(command):
    assert both_refuse(command)


@pytest.mark.parametrize(
    "command",
    [
        "echo x#y" + NL + "hermes kanban create y",  # `#` inside a word: no comment, `echo` gets the words
        "hermes kanban create$' 'y",  # one word `create y`, not the action
        "hermes kanban $'\\x63reate'$'\\x20'y",
        "hermes kanban $'\\cA' create y",
        "hermes kanban show $'t_1'",
        "hermes kanban $'show' t_1",
        "echo $'hermes kanban create y'",
    ],
)
def test_a_form_that_bash_does_not_read_as_a_hand_off_stays_allowed_in_a_session(command):
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command", ["hermes kanban $'show' t_1", "hermes kanban show $'t_1'", "echo $'hermes kanban create y'"]
)
def test_a_read_action_in_ansi_c_quotes_stays_allowed_for_a_worker(command):
    assert not refused(command)


# --- bypasses that run `hermes kanban create` in bash and pass the policy (labelled in the QA report) ---


@pytest.mark.xfail(
    strict=True, reason="a `#` right after the close form `>&-` starts a comment; the join treats it as glued"
)
@pytest.mark.parametrize(
    "command",
    [
        ">&-#" + NL + "hermes kanban create y",
        ">&-# x" + NL + "hermes kanban create y",
        "<&-#" + NL + "hermes kanban create y",
        ">& -#" + NL + "hermes kanban create y",
        "$(>&-#" + NL + "hermes kanban create y)",
    ],
)
def test_a_comment_after_a_close_form_ending_in_a_backslash_does_not_hide_the_command(command):
    assert both_refuse(command)


@pytest.mark.xfail(strict=True, reason="inside backticks bash removes a backslash-newline even within single quotes")
@pytest.mark.parametrize(
    "command",
    [
        "`hermes 'kan" + NL + "ban' create y`",
        "`her'" + NL + "'mes kanban create y`",
        "echo `hermes 'kan" + NL + "ban' create y`",
        "x=`hermes kanban 'cre" + NL + "ate' y`",
    ],
)
def test_a_continuation_in_single_quotes_inside_backticks_does_not_hide_the_command(command):
    assert both_refuse(command)


@pytest.mark.xfail(
    strict=True,
    reason="in double quotes bash keeps the backslash of `\\x68`; the policy drops it (a regression of the guard fix)",
)
@pytest.mark.parametrize(
    "command",
    [
        "bash -c \"$'\\x68ermes' kanban create y\"",
        "bash -c \"$'\\150ermes' kanban create y\"",
        "echo \"$($'\\x68ermes' kanban create y)\"",
    ],
)
def test_an_ansi_c_escape_in_the_command_word_inside_double_quotes_does_not_hide_the_command(command):
    assert both_refuse(command)


@pytest.mark.xfail(
    strict=True,
    reason="same cause: the escape or the locale quote in a nested command is mis-read inside double quotes",
)
@pytest.mark.parametrize(
    "command",
    [
        "bash -c \"hermes kanban $'\\143reate' y\"",
        "bash -c \"hermes kanban $'create\\0x' y\"",
        "echo \"$(hermes kanban $'\\x63reate' y)\"",
        "echo \"$(hermes kanban c$'\\x72'eate y)\"",
        'echo "$(hermes kanban $"create" y)"',
        'echo "$(hermes $"kanban" create y)"',
    ],
)
def test_an_ansi_c_or_locale_quote_in_a_nested_command_is_resolved(command):
    assert both_refuse(command)


@pytest.mark.xfail(strict=True, reason='a double quote inside `"$(...)"` ends the quoted text for the comment join')
@pytest.mark.parametrize(
    "command",
    [
        'echo "$(>"$(true)" true # x' + NL + 'hermes kanban create y)"',
    ],
)
def test_a_comment_ending_in_a_backslash_inside_a_quoted_substitution_with_inner_quotes_does_not_hide_the_command(
    command,
):
    assert both_refuse(command)
