# SPDX-License-Identifier: Apache-2.0
"""T1.221 QA: edge cases around the redirection, here-string and odd-blank handling of the hand-off policy.

The redirection and here-string rows were checked against GNU bash 5.2 with a stub ``hermes`` that records its
arguments (rows with ``sudo``, ``ssh`` or an odd blank excepted): the refused rows really run ``hermes kanban create``
there, the allowed ones do not. No Hermes.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="alpha")


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


def target(command: str) -> str | None:
    return hp.handoff_target("terminal", {"command": command})


@pytest.mark.parametrize(
    "command",
    [
        ">& \t -hermes kanban create y",  # several blanks of both kinds before the dash
        ">&\\\n  -hermes kanban create y",  # a line continuation, then blanks
        ">&   - hermes kanban create y",
        "1>& -hermes kanban create y",
        "3<& -hermes kanban create y",
        ">& -a=b hermes kanban create y",  # an assignment glued behind the close form is still skipped
        "FOO=1 >& -hermes kanban create y",
        ">&- >& -hermes kanban create y",
        "3<&0- hermes kanban create y",  # an fd move takes no file name
        "echo a; >& -hermes kanban create y",
        "bash -c '>& -hermes kanban create y'",
        'echo "$(>& -hermes kanban create y)"',
    ],
)
def test_a_close_form_with_blanks_or_neighbours_still_shows_the_command_word(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        '>&"$(hermes kanban create y)" true',
        "2>&$(hermes kanban create y) true",
        '>|"$(hermes kanban create y)" true',
        '&>"$(hermes kanban create y)" true',
        "123>$(hermes kanban create y) true",
        ">&`hermes kanban create y` true",
        "true >f 2>$(hermes kanban create y)",
        'true >a >"$(hermes kanban create y)"',
        'FOO=1 >"$(hermes kanban create y)" true',
        "bash -c '>\"$(hermes kanban create y)\" true'",
        'echo "$(true >"$(hermes kanban create y)")"',
        '>"$(ssh h hermes kanban create y)" true',
    ],
)
def test_a_substitution_in_any_redirection_target_form_is_read(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "0<<<x hermes kanban create y",
        ">f <<<x hermes kanban create y",
        '<<<x >f FOO="a b" hermes kanban create y',
        'FOO="a b" <<<x hermes kanban create y',
        "sudo <<<x hermes kanban create y",
        "<<<x <<<y hermes kanban create y",
        "echo a | <<<x hermes kanban create y",
    ],
)
def test_a_here_string_before_the_command_word_never_hides_it(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban create y\r",
        "echo a\r\nhermes kanban create y",
        "hermes kanban create y\x1fz",
        "hermes kanban create y\x85z",
        "hermes kanban create y\u2028z",
        "hermes kanban create y\u3000z",
        "hermes kanban create y\u1680z",
        "hermes kanban create\ty\u00a0",
    ],
)
def test_any_odd_blank_in_a_text_that_names_kanban_is_unreadable_in_both_contexts(command):
    assert target(command) == hp.UNREADABLE
    assert refused(command)
    assert refused(command, SESSION)


def test_an_odd_blank_is_unreadable_also_when_a_read_only_action_follows():
    assert target("hermes kanban show t_1\u00a0") == hp.UNREADABLE
    assert refused("hermes kanban show t_1\u00a0")
    assert refused("hermes kanban show t_1\u00a0", SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "echo a\u00a0b >f",  # no `kanban` in the text
        "printf '\\r' >out; ls",
        "git log --format=%h\u2003%s",
        "hermes kanban show t_1\u200b",  # a zero-width space is not a blank for Python or for the shell
        "hermes status\r\n",
    ],
)
def test_an_odd_blank_without_the_word_kanban_or_a_zero_width_space_is_not_refused(command):
    assert not refused(command)
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "ls >1 2>&1",
        "ls 2>&1 >/dev/null",
        ">&2 hermes kanban show t_1",
        "2>&1 hermes kanban list",
        "hermes kanban list >& /dev/null",
        "hermes kanban show t_1 >& -",
        "hermes kanban show t_1 2>&1 | grep create",
        "echo hi 1>&2 | hermes kanban show t_1",
        "hermes kanban complete t_1 --summary done >&2",
        ">& -hermes kanban show t_1",
        "true >f 2>&1; hermes kanban show t_1 <<<create",
        '>"$(date +%F).log" 2>&1 hermes kanban show t_1',
    ],
)
def test_everyday_redirections_around_read_only_commands_stay_allowed(command):
    assert not refused(command)
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">& -- hermes kanban create y",  # bash: `>& -` closes stdout and `-` is the command word
        ">&-- hermes kanban create y",
        "<& -- hermes kanban create y",
        ">& -x hermes kanban create y",  # bash runs `x`
    ],
)
def test_a_dash_word_after_the_both_streams_operator_keeps_the_bash_reading(command):
    assert not refused(command)
    assert not refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        ">& -hermes kanban archive t_1",  # a session refuses hand-off actions only, a worker every non-worker action
        '>"$(true)" hermes kanban link t_1 t_2',
        "<<<x hermes kanban unblock t_1",
    ],
)
def test_a_redirected_action_that_is_no_hand_off_is_refused_for_a_worker_and_allowed_in_a_session(command):
    assert refused(command)
    assert not refused(command, SESSION)


def test_a_redirected_worker_action_is_allowed_for_a_worker_and_a_session():
    for command in (">& -hermes kanban complete t_1", "<<<x hermes kanban block t_1 --reason wait"):
        assert not refused(command)
        assert not refused(command, SESSION)


def test_the_refusal_names_a_redirected_hand_off_without_echoing_the_text():
    verdict = hp.decide("terminal", {"command": '>"$(hermes kanban create SECRET-TITLE)" true'}, WORKER)
    assert verdict.refuse
    assert "SECRET-TITLE" not in verdict.message
    assert verdict.target == "hermes kanban create"


# --------------------------------------------------------------------------------------------
# known gaps found by QA probing against bash 5.2 (strict: handling one makes its test fail on purpose).
# None of them is in the T1.221 delta; each runs `hermes kanban create` in bash and is allowed by the policy.
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban $'create' y",
        "hermes kanban $'\\x63reate' y",
        'hermes kanban $"create" y',
        "hermes $'kanban' create y",
    ],
)
def test_terminal_check_resolves_dollar_quotes(command):
    assert refused(command, SESSION)


@pytest.mark.xfail(strict=True, reason="known gap: `${IFS}` and brace expansion build words the match never splits")
@pytest.mark.parametrize("command", ["hermes${IFS}kanban${IFS}create${IFS}y", "hermes kanban {create,x} y"])
def test_terminal_check_does_not_expand_ifs_or_braces(command):
    assert refused(command, SESSION)
