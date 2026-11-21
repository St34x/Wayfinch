# SPDX-License-Identifier: Apache-2.0
"""T1.154: line continuations and comments around a hand-off command, in a glasses worker and a glasses session.
No Hermes.

Bash removes a backslash-newline before it splits words, outside quotes and inside double quotes, but not in single
quotes and not in a comment: a comment ends at its newline even when it ends in a backslash. Each refused row below
ran `hermes kanban create y` in GNU bash 5.2 with a stub `hermes`; each allowed row did not (or ran a read action).
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
NL = "\\\n"  # backslash-newline


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


@pytest.mark.parametrize(
    "command",
    [
        '"her' + NL + 'mes" kanban create y',
        'hermes "kan' + NL + 'ban" create y',
        'hermes kanban "cre' + NL + 'ate" y',
        'hermes kanban $"cre' + NL + 'ate" y',
        "bash -c \"hermes kan'" + NL + "'ban create y\"",  # the outer shell joins, the inner one reads `kan''ban`
    ],
)
def test_a_line_continuation_inside_double_quotes_does_not_hide_the_command(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "# x " + NL + "hermes kanban create y",
        "true # " + NL + "hermes kanban create y",
        "true #" + NL + "hermes kanban create y",
        "true;#" + NL + "hermes kanban create y",
        "true " + NL + "#" + NL + "hermes kanban create y",  # the first continuation leaves a blank before `#`
        "(#" + NL + "hermes kanban create y)",
        "$(#" + NL + "hermes kanban create y\n)",
        "hermes kanban show t_1 " + NL + "# x\\\nhermes kanban create y",
        "echo $'\\'' # kanban" + NL + "hermes kanban create y",
        '"$(# ' + NL + 'hermes kanban create y\n)"',  # a comment inside a substitution inside double quotes
        'echo "$(true #' + NL + 'hermes kanban create y\n)"',
    ],
)
def test_a_comment_that_ends_in_a_backslash_does_not_swallow_the_next_line(command):
    assert refused(command)
    assert refused(command, SESSION)


def test_a_hash_glued_to_a_word_by_a_continuation_is_no_comment():
    # bash joins all three lines: `hermes --profile work# kanban create y` runs `hermes` with `kanban create y`
    command = "hermes --profile work" + NL + "#" + NL + " kanban create y"
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban show t_1 # note " + NL + "hermes kanban list",  # comment, then a read on the next line
        "hermes kanban show t_1 " + NL + " --json # create\\",  # a comment that ends the text in a backslash
        "hermes kanban show t_1 " + NL + "--json",
        "hermes kanban comment t_1 'a " + NL + "b' # it" + NL + "s",  # single quotes keep the continuation
        'hermes kanban comment t_1 "see #' + NL + '12"',  # in double quotes a `#` starts no comment
        "true" + NL + "#" + NL + "hermes kanban create y",  # bash runs `true#hermes`: no blank before `#`
        "x\\ #" + NL + "hermes kanban create y",  # an escaped blank is part of the word: bash runs `x #hermes`
        'echo "`# ' + NL + 'hermes kanban create y`"',  # bash joins first, so the whole line is a comment
    ],
)
def test_comments_and_continuations_keep_the_bash_reading(command):
    assert not refused(command)
    assert not refused(command, SESSION)
