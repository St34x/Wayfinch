# SPDX-License-Identifier: Apache-2.0
"""T1.154: ANSI-C (`$'...'`) and locale (`$"..."`) quotes around a hand-off command, in a glasses worker and a glasses
session. No Hermes.

Bash decodes the escapes of `$'...'` (`\\x63`, `\\143`, `\\u0063`, `\\U00000063`, `\\cX`, ...) and ends that text at a
NUL byte, so `hermes kanban $'create\\0x' y` runs `create`. Each refused row below ran `hermes kanban create` in GNU
bash 5.2 with a stub `hermes`; each allowed row ran another word.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


@pytest.mark.parametrize(
    "command",
    [
        "hermes $'kanban' create y",
        "hermes kanban $'create' y",
        'hermes kanban $"create" y',
        "hermes kanban $'cre'$'ate' y",
        "hermes kanban cr$'e'ate y",
        'hermes kanban $"cre"ate y',
        "hermes $'kan'\"ban\" create y",
        "$'\\x68ermes' kanban create y",
    ],
)
def test_ansi_c_or_locale_quotes_do_not_hide_the_command(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "hermes $'\\x6banban' create y",  # hex
        "hermes kan$'\\x62'an create y",
        "hermes kanban $'\\x63\\x72'eate y",
        "hermes kanban $'\\143reate' y",  # octal
        "hermes kanban $'\\543'reate y",  # octal over 255 keeps the low byte
        "hermes kanban $'\\u0063reate' y",
        "hermes kanban $'\\U00000063reate' y",
        "hermes kanban $'create\\0x' y",  # bash ends the quoted text at a NUL byte
        "hermes kanban $'create\\x00' y",
        "hermes kanban $'create\\c@x' y",
        "hermes kanban $'cre\\0x'ate y",
        "hermes kanban cre$'\\0'ate y",
        "hermes $'\\UFFFFFFFF'kanban create y",  # bash prints nothing for an out-of-range character
        "bash -c $'hermes\\x20kanban create y'",
        "bash -c $'hermes\\tkanban create y'",
    ],
)
def test_ansi_c_escapes_are_decoded_before_the_words_are_read(command):
    assert refused(command)
    assert refused(command, SESSION)


def test_a_quoted_spelling_of_kanban_nested_deeper_than_the_match_reads_is_unreadable():
    command = 'bash -c "bash -c \'bash -c \\"hermes kan\\\\\\"\\\\\\"ban create x\\"\'"'
    assert hp.handoff_target("terminal", {"command": command}) == hp.UNREADABLE
    assert refused(command, SESSION)


@pytest.mark.parametrize("command", ["hermes kanban $'show' t_1", 'hermes kanban $"list"', "echo $'kanban\\tcreate'"])
def test_an_ansi_c_quoted_read_action_or_text_passes(command):
    assert not refused(command)
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban $'cr\\'eate' y",  # bash runs the action `cr'eate`
        "hermes kanban \"$'create'\" y",  # no ANSI-C quote inside double quotes: the action is `$'create'`
        "hermes kanban \\$'create' y",  # an escaped `$`: the action is `$create`
        "hermes kanban $'cre\\\nate' y",  # `$'...'` keeps a backslash-newline
        "hermes kanban $'\\x'create y",  # `\\x` without a hex digit stays as it is
        "hermes kanban $'\\cA'create y",
    ],
)
def test_an_ansi_c_quote_that_bash_reads_as_another_action_passes_in_a_session(command):
    assert refused(command)  # a worker refuses an unknown action
    assert not refused(command, SESSION)
