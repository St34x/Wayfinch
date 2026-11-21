# SPDX-License-Identifier: Apache-2.0
"""The hand-off guard docs name terminal forms the rule does not read, and forms it does read: every launcher a doc or
the policy docstring lists as unread is run through the rule, every form listed as read is refused, and the wording
that makes a claim exact (a count, a negation) is pinned. Text and policy checks, no Hermes."""

from __future__ import annotations

import logging
import re
from pathlib import Path

import pytest

from glasses import handoff_guard as guard
from glasses import handoff_policy as hp

ROOT = Path(__file__).resolve().parents[2]
GUARD_DOC = ROOT / "docs" / "handoff-guard.md"
TROUBLESHOOTING = ROOT / "docs" / "troubleshooting" / "hermes-handoff-refused-loop-guard.md"
WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
HK = "hermes kanban create y"
LAUNCHER_COMMANDS = {
    "su -c": "su -c 'hermes kanban create y' user",
    "busybox": "busybox hermes kanban create y",
    "find -exec": "find . -exec hermes kanban create y \\;",
    "parallel": "parallel hermes kanban create ::: y",
}
READ_FORMS = [
    HK,
    "sudo -u x " + HK,
    "env A=1 " + HK,
    "xargs " + HK,
    "nohup " + HK,
    "timeout 5 " + HK,
    "python -m hermes_cli.main kanban create y",
    'bash -c "' + HK + '"',
    'echo "$(' + HK + ')"',
    'echo "`' + HK + '`"',
    "A=1 " + HK,
    "x=hermes; $x kanban create y",
    "hermes kan''ban create y",
    "hermes $'kanban' $'create' y",
    "hermes kanban --b x create y",
    "hermes kanban \\\ncreate y",
    "# note\n" + HK,
    ">f " + HK,
    "2>f " + HK,
    "<<<x " + HK,
    "ls; " + HK,
    "{ " + HK + "; }",
    "(" + HK + ")",
]


def flat(text: str) -> str:
    return " ".join(text.replace("`", "").split())


PLACES = {
    "architecture": flat(GUARD_DOC.read_text(encoding="utf-8")),
    "troubleshooting": flat(TROUBLESHOOTING.read_text(encoding="utf-8")),
    "policy": flat(hp.__doc__ or ""),
}


def launchers(place: str) -> list[str]:
    found = re.search(r"launchers outside the wrapper list \(([^)]*)\)", PLACES[place])
    assert found, place
    return [name.strip() for name in found.group(1).split(",")]


@pytest.mark.parametrize("place", PLACES)
def test_every_launcher_a_doc_names_as_unread_is_one_the_rule_does_not_read(place):
    names = launchers(place)
    assert names, place
    for name in names:
        assert name in LAUNCHER_COMMANDS, (place, name, "named as unread, but not one of the probed launchers")
        for ctx in (WORKER, SESSION):
            assert not hp.decide("terminal", {"command": LAUNCHER_COMMANDS[name]}, ctx).refuse, (place, name)


@pytest.mark.parametrize("name", LAUNCHER_COMMANDS)
def test_the_architecture_page_names_each_probed_launcher(name):
    assert name in launchers("architecture")


@pytest.mark.parametrize("command", READ_FORMS)
def test_the_forms_the_docs_say_are_read_are_refused_in_a_worker_and_a_glasses_session(command):
    for ctx in (WORKER, SESSION):
        assert hp.decide("terminal", {"command": command}, ctx).refuse, (command, ctx)


@pytest.mark.parametrize("place", PLACES)
def test_the_over_refusal_names_a_heredoc_body_and_a_comment_with_an_odd_quote_mark(place):
    assert "heredoc body or a # comment with an odd quote mark" in PLACES[place], place


def test_a_command_that_only_mentions_kanban_is_not_refused():
    for command in ("grep 'hermes kanban create' notes.md", "git commit -m 'hermes kanban create'", "echo hi"):
        for ctx in (WORKER, SESSION):
            assert not hp.decide("terminal", {"command": command}, ctx).refuse, command


def test_a_heredoc_body_with_a_paired_quote_mark_is_read_not_refused():
    command = "cat <<'EOF' > n.md\nthe workers note on kanban\nEOF"
    for ctx in (WORKER, SESSION):
        assert not hp.decide("terminal", {"command": command}, ctx).refuse


@pytest.mark.parametrize("place", ["architecture", "troubleshooting"])
def test_the_docs_say_today_it_can_and_never_today_it_cannot(place):
    assert re.search(r"today it can(?!not|'t)", PLACES[place].lower()), place
    assert "today it cannot" not in PLACES[place].lower()


def test_the_dispatch_reader_warning_is_logged_on_every_checked_session_hand_off(caplog):
    with caplog.at_level(logging.WARNING, logger=guard.__name__):  # unit tests import no Hermes: the import fails
        assert guard._dispatch_list(str) is None
        assert guard._dispatch_list(str) is None
    assert len(caplog.records) == 2
    assert "one per checked session hand-off" in PLACES["architecture"]
