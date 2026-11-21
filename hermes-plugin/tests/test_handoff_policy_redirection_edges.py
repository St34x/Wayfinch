# SPDX-License-Identifier: Apache-2.0
"""T1.221 QA: redirection forms beyond the Developer's rows (descriptors of two digits, `&>file`, `>&-`, here-strings,
quoted operands, a redirection after the command, tab/newline separators, Unicode digits, very long inputs). No Hermes.

Every expected value below was first checked against GNU bash 5.2 with a fake `hermes` on PATH (the row either
runs `hermes kanban create y` or it does not); `HK` stands for `hermes kanban create y`.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
HK = "hermes kanban create y"


def refused(form: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": form.replace("HK", HK)}, ctx).refuse


# bash runs `hermes kanban create y` in every row
RUNS_HERMES = [
    # descriptor numbers of two or more digits
    "10>f HK",
    "12>&1 HK",
    "99>f HK",
    "10<f HK",
    "10<>f HK",
    "10>&2 HK",
    ">10 HK",
    "2>10 HK",
    "10>&- HK",
    "10>&2- HK",
    "10>| f HK",
    "10>&1- HK",
    "10>>f HK",
    "100>&2 HK",
    "HK 10>f",
    "exec 10>f; >&10 HK",
    # `&>file` writes both streams: the `&` is a separator for the lexer, the rest is `>file`
    "&>f HK",
    "&> f HK",
    "&>>f HK",
    "&>1 HK",
    "&>f >g HK",
    "&>f&>g HK",
    "HK &>f",
    "HK&>f",
    "echo a &>f; HK",
    # close forms
    "2>&- HK",
    "<&- HK",
    "HK >&-",
    "HK 2>&-",
    "HK 1>&-",
    ">&- >&- HK",
    ">&-; HK",
    "3>&- 4>&- HK",
    ">&-\tHK",
    ">&-\nHK",
    ">& - HK",
    # here-string after the command or before a separator
    "HK <<<x",
    "HK <<< x >f",
    "<<<x; HK",
    "<<EOF HK\nEOF",
    "<<-1 HK",
    # quoted or escaped operands
    ">'1' HK",
    '>"1" HK',
    ">\\1 HK",
    '2>"1" HK',
    ">'-' HK",
    '>"-" HK',
    '>&"2" HK',
    ">&'2' HK",
    '>&"-" HK',
    '>"f g" HK',
    ">'f'>'g' HK",
    '>"a>b" HK',
    ">'$(x)' HK",
    '>&"2"f HK',
    ">&'2'x HK",
    ">''1 HK",
    ">1'' HK",
    ">&2'' HK",
    ">&''2 HK",
    # a redirection after the command or between its words
    "HK >1",
    "HK 2>1",
    "HK >&2file",
    "HK >&2-",
    "HK > f",
    "HK 2>&1",
    "HK >|f",
    "hermes kanban create >1 y",
    "hermes kanban create y >1 --assignee beta",
    "hermes kanban create y >&2 --assignee beta",
    "hermes kanban >&2file create y",
    "hermes kanban >&2- create y",
    "hermes >&2file kanban create y",
    # separators: tab, newline, carriage return + newline
    ">1\tHK",
    ">1\nHK",
    ">1\n\n\tHK",
    ">\tf\tHK",
    ">&2\nHK",
    ">1\r\nHK",
    "hermes\tkanban\tcreate\ty",
    "x;\t>1\tHK",
    ">1\t;\tHK",
    "\t>1 HK",
    ">1 HK\n",
    # Unicode digits are plain characters for bash: a file name, or the target of `>&` (a file, not a descriptor)
    ">&\u0662 HK",
    ">\u0662 HK",
    ">&\u0662file HK",
    ">&\u0662-x HK",
    "<\u0662 HK",
    ">-\u0662 HK",
    ">&2\u0662 HK",
    ">&\uff12 HK",
    ">&\u00b2 HK",
    # mixed
    ">1 >2 HK",
    "<>1 HK",
    ">|1 HK",
    "<<1 HK",
    ">&2>f HK",
    "2>&1>f HK",
    ">f1 HK",
    ">1f HK",
    ">0 HK",
    "0>&0 HK",
    ">&0 HK",
    "<&0 HK",
    ">&2 >&1 HK",
    ">&2-x HK",
    ">&2.5 HK",
    ">&2+ HK",
    ">1 >&2file HK",
    ">&2file >1 HK",
    ">>1 HK",
    ">&1-file HK",
    ">&1- >&2- HK",
    "2>&1- HK",
    "<&2- HK",
    ">&2file; HK",
    ">&2file&& HK",
    ">&2file| HK",
    "( >&2file HK )",
    "{ >&2file HK; }",
    "$(>&2file HK)",
    "`>&2file HK`",
    "FOO=1 >&2file HK",
    ">&2file FOO=1 HK",
    "env >1 HK",
    "time >1 HK",
    ">1 timeout 1 HK",
    ">1 bash -c 'HK'",
    ">&2file bash -c 'HK'",
    ">&2- bash -c 'HK'",
    "echo >1 | HK",
    "echo >&2file | HK",
    "cat <(HK)",
    "tee >(HK) x",
    ">&$((2)) HK",
    ">&${x:-2} HK",
    "!>1 HK",
    "{ HK; } >1",
    "(HK) >&2file",
    "if true; then HK; fi >1",
    "exec >&2file; HK",
]


@pytest.mark.parametrize("form", RUNS_HERMES)
def test_a_redirection_form_does_not_hide_a_hand_off_bash_runs(form):
    assert refused(form)
    assert refused(form, SESSION)


# bash does not run hermes here: `x` is the command, the redirection or quote makes `>` a plain word, or it is a
# syntax error; the lexer reads the same
NOT_HERMES = [
    ">&-x HK",
    "2>&-x HK",
    "<&-x HK",
    ">&-1 HK",
    ">&-- HK",  # the word glued to `>&-` is the command
    "'>' f HK",
    '">" f HK',
    "\\>f HK",
    "2'>'f HK",
    "'2'>f HK",
    '"2">f HK',  # a quoted or escaped `>` is a word
    "a2>f HK",
    "\u00b2>f HK",
    ">&2 file HK",  # `a2` and `file` are commands
    "hermes kanban show t_1 &>f create y",
    "hermes kanban show t_1 >1 create y",
    "hermes kanban show t_1 >&2file create y",
    "cat <<< HK",
    "cat <<<hermes kanban create y",
    "hermes kanban show t_1 <<< x create y",
    ">| HK",
    "2>| HK",
    ">\n1 HK",
    "hermes kanban >1\ncreate y",
    "hermes kanban\n>1 create y",
]


@pytest.mark.parametrize("form", NOT_HERMES)
def test_a_redirection_form_that_does_not_run_hermes_is_not_refused(form):
    assert not refused(form)
    assert not refused(form, SESSION)


@pytest.mark.parametrize(
    "form",
    [
        "<<< x HK",  # bash: `x` is the here-string, `hermes kanban create y` runs
        '<<<"a b" HK',
        "<<<'a b' HK",
        "0<<<x HK",
        "<<<x >f HK",
        "<<<1 HK",
    ],
)
def test_a_here_string_word_before_the_command_does_not_hide_it(form):
    assert refused(form)
    assert refused(form, SESSION)


@pytest.mark.parametrize(
    "form", ["\u0662>f HK", "\u0662\u0663>f HK", "\uff12>f HK", "\u0662<f HK", "\u0662>&\u0661 HK"]
)
@pytest.mark.xfail(
    strict=True,
    reason="IMPROVEMENT: `\\d` in `_REDIRECT` matches Unicode digits; bash reads `\u0662>f` as the word `\u0662`"
    " plus `>f`, so `\u0662` is the command, hermes only an argument. Over-refusal (fails closed); `[0-9]` fixes it",
)
def test_a_unicode_digit_before_the_operator_is_not_a_descriptor_number(form):
    assert not refused(form)


@pytest.mark.parametrize("form", ["hermes\x0bkanban create y", "hermes\u00a0kanban create y", ">1\rHK", ">1\x0cHK"])
@pytest.mark.xfail(
    strict=True,
    reason="IMPROVEMENT: the lexer splits words at every Unicode space; bash splits only at space and tab, so these "
    "run one word (not hermes). Over-refusal, fails closed",
)
def test_only_space_and_tab_split_words_like_bash(form):
    assert not refused(form)
