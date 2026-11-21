# SPDX-License-Identifier: Apache-2.0
"""T1.154: ordinary commands of a glasses worker pass the terminal text match; redirection forms are read; the
over-refusals and the unread forms found by probing are pinned as strict known gaps. No Hermes.

A strict xfail flips to a failure the day the form is handled: then move it to the passing list and update the docs
(`docs/architecture.md` section 2.3) that list what the match does not read.
"""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def refused(command: str, ctx: hp.Context = WORKER) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


ORDINARY = [
    'git commit -m "fix: hermes kanban create is refused"',
    'git commit -m "don\'t break kanban"',
    "git commit -m \"$(cat <<'EOF'\nT1: kanban guard\nEOF\n)\"",
    "grep -rn kanban hermes-plugin/",
    "grep -rn 'hermes kanban create' docs | head",
    "grep hermes kanban",
    "make test-kanban",
    "pytest -k kanban -x",
    "pytest hermes-plugin/tests -k 'kanban or handoff' -q",
    "python -m pytest $ARGS tests/kanban",
    "python script.py $FOO kanban show",
    "find . -name '*kanban*'",
    "git log --grep=kanban --oneline",
    'hermes kanban comment t_1 "it\'s done"',
    "hermes kanban comment t_1 'ran: hermes kanban create x'",
    'hermes kanban complete t_1 --summary "$(git log -1 --format=%s)"',
    "hermes kanban show $HERMES_KANBAN_TASK",
    "hermes kanban show t_1 >out.txt 2>&1",
    "hermes kanban show t_1 &> out.txt",
    "hermes kanban show t_1 < /dev/null",
    "hermes kanban log t_1 | tail -20",
    "echo hermes kanban create",
    "echo a # hermes kanban create x",
    'echo "hermes kanban create $(date)"',  # a quoted sentence with a substitution is text, not a command
    "echo 'x' > hermes-kanban-create.txt",
    "ps aux | grep hermes | grep kanban",
    "pkill -f 'hermes kanban daemon'",
    "sqlite3 ~/.hermes/kanban.db \"select * from tasks where title like '%kanban%'\"",
    "cd /x && make -C kanban test",
]


@pytest.mark.parametrize("command", ORDINARY)
def test_ordinary_commands_that_mention_or_read_kanban_pass(command):
    assert not refused(command)
    assert not refused(command, SESSION)


def test_the_create_action_is_refused_also_with_help():
    assert refused("hermes kanban create --help")


@pytest.mark.parametrize(
    "command",
    [
        "2>&- hermes kanban create x",  # `>&-` closes a descriptor: no file name follows
        "<&0 hermes kanban create x",
        "&>/dev/null hermes kanban create x",
        ">&2 hermes kanban create x",
        "3>f hermes kanban create x",
        "exec 3>f hermes kanban create x",
        ">f 2>&1 hermes kanban create x",
        "FOO=bar >f hermes kanban create x",
        ">f FOO=bar hermes kanban create x",
        "hermes kanban create x <<< y",
        "hermes kanban create <<<y",
        "<<<x hermes kanban create y",  # a leading here-string word is text for stdin, not the command word
    ],
)
def test_redirections_around_a_hand_off_do_not_hide_it(command):
    assert refused(command)
    assert refused(command, SESSION)


@pytest.mark.parametrize(
    "command",
    [
        "hermes kanban show t_1 <<< create",  # the here-string is text for stdin, not the action
        "hermes kanban show t_1 >out create",
    ],
)
def test_words_after_a_redirection_target_are_not_the_action(command):
    assert not refused(command)


# --------------------------------------------------------------------------------------------
# known gaps, found by probing (strict: handling one makes its test fail on purpose)
# --------------------------------------------------------------------------------------------


@pytest.mark.xfail(strict=True, reason="known gap: a `{fd}>` redirection is not dropped, `coproc` is no wrapper")
@pytest.mark.parametrize("command", ["{fd}>f hermes kanban create y", "coproc hermes kanban create y"])
def test_terminal_check_does_not_read_every_leading_redirection(command):
    assert refused(command, SESSION)


@pytest.mark.xfail(strict=True, reason="known gap: a here-string between the words is kept as a word")
def test_terminal_check_reads_the_action_behind_a_here_string_in_a_session():
    assert refused("hermes kanban <<<y create", SESSION)


@pytest.mark.xfail(strict=True, reason="known gap: a command substitution as the command word is not followed")
@pytest.mark.parametrize(
    "command",
    [
        "$(which hermes) kanban create x",
        "`which hermes` kanban create x",
        "echo hi; $(which hermes) kanban create x",
    ],
)
def test_terminal_check_does_not_read_a_substitution_as_the_command_word(command):
    assert refused(command)


@pytest.mark.xfail(strict=True, reason="known gap: text piped into a shell and inline interpreter code are scripts")
@pytest.mark.parametrize(
    "command",
    [
        "echo 'hermes kanban create x' | sh",
        "printf 'hermes kanban create x' | bash -s",
        "python -c 'import os; os.system(\"hermes kanban create x\")'",
    ],
)
def test_terminal_check_does_not_read_piped_shell_text_or_inline_interpreter_code(command):
    assert refused(command)


@pytest.mark.xfail(
    strict=True, reason="known gap (over-refusal): a quote mark in a heredoc body or comment is unclosed"
)
@pytest.mark.parametrize(
    "command",
    [
        "cat <<'EOF' > notes.md\nthe worker's note on kanban\nEOF",
        "git commit -m \"$(cat <<'EOF'\nT1: kanban guard, it's good\nEOF\n)\"",
        "git commit -F - <<'EOF'\nT1: it's about kanban\nEOF",
        'echo "kanban" # don\'t',
    ],
)
def test_terminal_check_refuses_a_quote_mark_in_a_heredoc_or_comment_that_names_kanban(command):
    assert not refused(command)


@pytest.mark.xfail(strict=True, reason="known gap (over-refusal): single-quoted text with a substitution or backticks")
@pytest.mark.parametrize(
    "command",
    [
        "git commit -m 'T1: refuse `hermes kanban create` in a worker'",
        "echo '$(hermes kanban create x)'",
        "cat > notes.md <<'EOF'\nhermes kanban create is how it started\nEOF",
    ],
)
def test_terminal_check_refuses_literal_text_that_looks_like_a_substitution(command):
    assert not refused(command)


@pytest.mark.xfail(strict=True, reason="known gap (over-refusal): every blank word after a wrapper is run as a command")
@pytest.mark.parametrize(
    "command",
    [
        "timeout 10 grep -rn 'hermes kanban create' docs",
        "sudo grep 'hermes kanban create' f",
        'if grep -q "hermes kanban create" docs/x.md; then echo yes; fi',
        "! grep -q 'hermes kanban create' docs/x.md",
        "python script.py 'hermes kanban create x'",
    ],
)
def test_terminal_check_refuses_a_quoted_argument_of_a_wrapped_command(command):
    assert not refused(command)


@pytest.mark.xfail(strict=True, reason="known gap (over-refusal): a `$` word after a wrapper may be `hermes`")
@pytest.mark.parametrize(
    "command",
    [
        "timeout 60 grep -rn $PAT kanban docs",
        'if [ "$x" = kanban ]; then echo ok; fi',
        "for f in *; do echo $f kanban x; done",
        "hermes -p kanban status",  # a profile named `kanban` is read as the group
    ],
)
def test_terminal_check_refuses_the_word_kanban_after_a_variable_in_a_wrapped_command(command):
    assert not refused(command)
