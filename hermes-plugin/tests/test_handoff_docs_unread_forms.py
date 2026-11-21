# SPDX-License-Identifier: Apache-2.0
"""T1.223: the public hand-off guard docs name what the terminal rule does not read (and the exceptions of the forms it
does), the one exception to "fails closed", the silent removal of the plugin and the recovery step, each checked against
the code. Text and policy checks, no Hermes."""

from __future__ import annotations

import logging
import subprocess
from pathlib import Path

import pytest

from glasses import handoff_guard as guard
from glasses import handoff_policy as hp
from glasses import handoff_scope as hs

ROOT = Path(__file__).resolve().parents[2]
GUARD_DOC = ROOT / "docs" / "handoff-guard.md"
TROUBLESHOOTING = ROOT / "docs" / "troubleshooting" / "hermes-handoff-refused-loop-guard.md"
README = ROOT / "hermes-plugin" / "glasses" / "README.md"
DEPLOY = ROOT / ("." + "team") / "design" / "deploy.md"  # private tree: built at run time, absent from a public export
TESTS = ROOT / "hermes-plugin" / "tests"
WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
HK = "hermes kanban create y"


def flat(text: str) -> str:
    return " ".join(text.replace("`", "").split())


def doc(path: Path) -> str:
    return flat(path.read_text(encoding="utf-8"))


PLACES = {"architecture": doc(GUARD_DOC), "troubleshooting": doc(TROUBLESHOOTING), "policy": flat(hp.__doc__ or "")}
NOT_READ = [
    "launchers outside the wrapper list",
    "$(which hermes)",
    "$(command -v hermes)",
    "text piped into a shell",
    "python -c",
    "shell functions",
    "aliases",
    "renamed links or copies of the executable",
]
UNREAD_COMMANDS = [
    "su -c 'hermes kanban create y' user",
    "find . -exec hermes kanban create y \\;",
    "$(which hermes) kanban create y",
    "$(command -v hermes) kanban create y",
    "echo 'hermes kanban create y' | sh",
    "python -c \"import os; os.system('hermes kanban create y')\"",
    'h() { command hermes "$@"; }; h kanban create y',
    "alias h=hermes; h kanban create y",
    "ln -s /usr/bin/hermes /tmp/hh; /tmp/hh kanban create y",
]


@pytest.mark.parametrize("place", PLACES)
@pytest.mark.parametrize("name", NOT_READ)
def test_every_unread_form_is_named_in_the_docs_and_the_policy_docstring(place, name):
    assert name in PLACES[place], (place, name)
    assert "not a closed list" in PLACES["architecture"]


@pytest.mark.parametrize("command", UNREAD_COMMANDS)
def test_the_named_unread_forms_are_not_refused_today(command):
    assert not hp.decide("terminal", {"command": command}, WORKER).refuse
    assert not hp.decide("terminal", {"command": command}, SESSION).refuse


@pytest.mark.parametrize("place", PLACES)
def test_leading_redirections_name_their_unread_exceptions(place):
    text = PLACES[place]
    assert "leading redirections" in text and "{fd}>" in text and "coproc" in text, place


@pytest.mark.parametrize("command", [f"{{fd}}>f {HK}", f"coproc {HK}"])
def test_a_named_descriptor_and_coproc_before_hermes_are_not_read(command):
    # T1.224 reads these forms: it flips this test and removes the exception from the three places above
    assert not hp.decide("terminal", {"command": command}, WORKER).refuse


@pytest.mark.parametrize("command", [f"<<<x {HK}", f"<<< x {HK}", f">f {HK}", f"2>f {HK}"])
def test_a_here_string_word_and_plain_redirections_are_read_so_they_are_no_exception(command):
    assert hp.decide("terminal", {"command": command}, WORKER).refuse
    assert "<<<x" not in PLACES["architecture"] and "<<<x" not in PLACES["troubleshooting"]


@pytest.mark.parametrize(
    "command", ["cat <<'EOF' > n.md\nthe worker's note on kanban\nEOF", "grep -n kanban README.md # it's here"]
)
def test_an_odd_quote_in_a_heredoc_body_or_comment_that_names_kanban_is_refused_as_unreadable(command):
    for ctx in (WORKER, SESSION):
        assert "could not be read" in hp.decide("terminal", {"command": command}, ctx).message
    for place in ("architecture", "troubleshooting"):
        text = PLACES[place]
        assert "heredoc body" in text and "odd quote mark" in text and "T1.224" in text, place
    assert "heredoc body" in PLACES["policy"] and "odd quote mark" in PLACES["policy"]


def test_the_policy_docstring_has_no_orphan_line_after_the_prior_reviewer():
    lines = (hp.__doc__ or "").splitlines()
    assert not any(line.strip().startswith("(Hermes), which") for line in lines)


def test_the_recovery_step_re_creates_the_card_outside_a_worker():
    text = PLACES["troubleshooting"]
    want = (
        "re-create the card outside a worker, from the CLI or a session that is not a glasses session "
        "(the new card starts its own creator chain)"
    )
    assert want in text and "from a guarded session or worker" not in text


@pytest.mark.parametrize("place", ["architecture", "troubleshooting"])
def test_the_guard_files_are_a_condition_not_a_must_and_today_it_does_not_hold(place):
    text = PLACES[place]
    assert "the guard holds only if the worker's user cannot replace or remove them" in text
    assert "must not be able to" not in text and "today it can" in text.lower()


def test_deploy_step_5_uses_the_same_condition():
    if not DEPLOY.exists():
        pytest.skip("private design docs are not in the public tree")
    text = flat(DEPLOY.read_text(encoding="utf-8"))
    assert "the guard holds only if the worker's user cannot replace or remove them" in text
    assert "the worker's user must not be able to" not in text and "T1.227" in text and "T1.228" in text


@pytest.mark.parametrize("place", ["architecture", "troubleshooting"])
def test_removing_the_plugin_is_silent(place):
    text = PLACES[place]
    assert "silent" in text and "no refusal and no ERROR" in text
    assert "cannot log its own absence" in text and "tool-name canary" in text


def test_the_canary_runs_inside_the_hook_so_a_removed_plugin_logs_nothing():
    source = Path(guard.__file__).read_text(encoding="utf-8")
    assert source.count("_canary()") == 2 and "def pre_tool_call" in source  # the definition and the one call


def test_fails_closed_names_its_one_exception_in_the_docs_and_the_readme():
    for place in ("architecture",):
        text = PLACES[place]
        assert "fails closed when its context cannot be read" in text
        assert "One exception" in text and "dispatch-profile allowlist function" in text
        assert "the own-profile rule still applies" in text
        assert "the dispatcher's own list, but only while that Hermes keeps one" in text
        assert "dispatcher's own list still apply" not in text
    assert "docs/handoff-guard.md" in flat(README.read_text(encoding="utf-8").split("\n")[30])
    assert len(README.read_text(encoding="utf-8").splitlines()) <= 40


def test_without_the_allowlist_function_the_list_rule_is_off_with_a_warning_the_own_profile_rule_stays(caplog):
    with caplog.at_level(logging.WARNING, logger=guard.__name__):
        assert guard._dispatch_list(str) is None
    warning = "loop-guard: Hermes has no dispatch-profile reader; the dispatch_profiles rule is off"
    assert [r.getMessage() for r in caplog.records] == [warning]
    assert flat(warning) in PLACES["architecture"] and flat(warning) in PLACES["troubleshooting"]
    own = hp.decide("kanban_create", {"assignee": "assistant"}, SESSION)
    assert own.refuse and "your own profile" in own.message


def test_the_troubleshooting_page_lists_the_four_live_files_and_an_unreadable_config():
    text = PLACES["troubleshooting"]
    for name in ("live", "live_edges", "live_scope", "live_board"):
        assert f"test_handoff_guard_{name}.py" in text, name
        assert (TESTS / f"test_handoff_guard_{name}.py").exists()
    assert "config.yaml cannot be read" in text and "kanban.dispatch_profiles" in text


def test_the_scope_docstring_does_not_say_the_board_is_only_read():
    doc_text = " ".join((hs.__doc__ or "").split())
    assert "only read" not in doc_text and "connect()" in doc_text and "initialise" in doc_text


NL = "\\\n"  # backslash-newline
MISREAD_FORMS = [
    "(1) a # right after a close form such as >&-, followed by a line continuation",
    "(2) a backslash-newline in single quotes inside backticks",
    "(3) an ANSI-C escape in the command word inside double quotes",
    "(4) an ANSI-C or locale quote in a nested command inside double quotes",
    '(5) a double quote inside "$(...)" before a comment that ends in a backslash',
]
MISREAD_COMMANDS = [  # one row per form above; the strict xfails in test_handoff_policy_shell_comment_and_quote_edges
    ">&-#" + NL + HK,
    "`hermes 'kan" + NL + "ban' create y`",
    "bash -c \"$'\\x68ermes' kanban create y\"",
    "bash -c \"hermes kanban $'\\143reate' y\"",
    'echo "$(>"$(true)" true # x' + NL + 'hermes kanban create y)"',
]
KNOWN_GAPS = [  # strict xfails in test_handoff_policy_{redirection_forms,shell_forms,shell_literals}
    ("words built by ${IFS} or brace expansion", "hermes${IFS}kanban${IFS}create${IFS}y"),
    ("glob or brace spellings of hermes", "herm*s kanban create x"),
    ("the elif and function keywords before the command", "if false; then :; elif hermes kanban create x; then :; fi"),
    ("a here-string between the words", "hermes kanban <<<y create"),
    ("hermes -z", "hermes -z 'do it'"),
]


@pytest.mark.parametrize("place", PLACES)
def test_the_accepted_misreads_are_named_plainly_in_every_place(place):
    text = PLACES[place]
    assert "Known misreads, an accepted residual" in text and "in five forms" in text, place
    assert "can use them to hide a hand-off" in text and "a strict xfail test pins each" in text, place
    for form in MISREAD_FORMS:
        assert form in text, (place, form)
    sentence = text[text.index("Known misreads") : text.index("no fix is scheduled")]
    assert ("." + "team") not in sentence and "ADR" not in sentence and "T1.221" not in sentence, place


@pytest.mark.parametrize("command", MISREAD_COMMANDS)
def test_the_named_misreads_are_allowed_in_a_session_today(command):
    assert not hp.decide("terminal", {"command": command}, SESSION).refuse


@pytest.mark.parametrize("place", PLACES)
@pytest.mark.parametrize(("name", "command"), KNOWN_GAPS)
def test_the_known_gaps_are_named_and_allowed_in_a_session_today(place, name, command):
    assert not hp.decide("terminal", {"command": command}, SESSION).refuse
    text = PLACES[place]
    assert "Also allowed in a glasses session today" in text and "strict xfail" in text, place
    assert name in text, (place, name)


@pytest.mark.parametrize("command", ["sudo $(which hermes) kanban create y", "sudo `which hermes` kanban create y"])
def test_an_unquoted_substitution_as_the_command_word_after_a_wrapper_is_not_read(command):
    assert not hp.decide("terminal", {"command": command}, WORKER).refuse
    assert not hp.decide("terminal", {"command": command}, SESSION).refuse
    for place in PLACES:
        assert "unquoted or in backticks as the command word, also after a wrapper" in PLACES[place], place


@pytest.mark.parametrize(
    "command", ["sudo $h kanban create y", "sudo ${h} kanban create y", 'sudo "$(which hermes)" kanban create y']
)
def test_a_dollar_word_or_a_quoted_substitution_after_a_wrapper_counts_as_hermes(command):
    assert hp.decide("terminal", {"command": command}, SESSION).refuse
    assert 'A word with $ after a wrapper ($h, ${h}, "$(which hermes)") counts as hermes' in PLACES["architecture"]


def test_only_a_worker_refusal_logs_a_warning_and_the_docs_say_so(caplog, monkeypatch):
    monkeypatch.setattr(guard, "_session_context", lambda: SESSION)
    monkeypatch.setattr(guard.scope, "task_in_scope", lambda _task: True)
    target = hp.handoff_target("terminal", {"command": HK})
    with caplog.at_level(logging.WARNING, logger=guard.__name__):
        assert guard._decide("terminal", str(target), "").refuse
        assert caplog.records == []
        assert guard._decide("terminal", str(target), "t_1").refuse
    assert [r.levelno for r in caplog.records] == [logging.WARNING]
    text = PLACES["architecture"]
    assert "Each refusal in a worker logs one WARNING" in text
    assert "a session call refused by the rules logs nothing" in text
    assert "Each refusal logs one WARNING" not in text and "a refused session call logs nothing" not in text


def test_a_call_refused_because_the_check_failed_logs_a_warning_in_a_session_too(caplog, monkeypatch):
    def broken() -> hp.Context:
        raise RuntimeError("boom")

    monkeypatch.setattr(guard, "_canary", lambda: None)
    monkeypatch.setattr(guard, "_session_context", broken)
    with caplog.at_level(logging.WARNING, logger=guard.__name__):
        directive = guard.pre_tool_call("terminal", {"command": HK})
    assert directive is not None and directive["action"] == "block"
    assert [r.levelno for r in caplog.records] == [logging.WARNING]
    assert "check failed for terminal (RuntimeError)" in caplog.text and "boom" not in caplog.text
    claim = "a call refused because the check itself failed (in a worker or a session) logs one WARNING"
    assert claim in PLACES["architecture"]


def test_the_residual_names_the_operator_acceptance_and_the_prompt_injected_agent_everywhere():
    for place in PLACES.values():
        assert "the operator accepted it on 2026-11-01" in place, place[:60]
        assert "A prompt-injected agent in a glasses session can use them to hide a hand-off" in place
        assert "no fix is scheduled" in place


def test_the_brace_spelling_example_starts_nothing_wrong_and_the_match_allows_it(tmp_path):
    stub = tmp_path / "hermes"
    stub.write_text('#!/bin/sh\nprintf "ARGS:%s\\n" "$*"\n', encoding="utf-8")
    stub.chmod(0o755)
    env = {"PATH": f"{tmp_path}:/usr/bin:/bin"}
    command = "{hermes,} kanban create x"
    ran = subprocess.run(["bash", "-c", command], env=env, capture_output=True, text=True, check=True)
    assert ran.stdout == "ARGS:kanban create x\n"  # bash starts hermes with the arguments written after the braces
    misspelt = subprocess.run(["bash", "-c", "h{er,}mes kanban create x"], env=env, capture_output=True, text=True)
    assert misspelt.stdout == "ARGS:hmes kanban create x\n"  # the old example expands to `hermes hmes`: not a hand-off
    for context in (SESSION, WORKER):
        assert not hp.decide("terminal", {"command": command}, context).refuse
    for name, place in PLACES.items():
        assert "{hermes,}" in place and "h{er,}mes" not in place, name
