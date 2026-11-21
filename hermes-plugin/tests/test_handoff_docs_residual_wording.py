# SPDX-License-Identifier: Apache-2.0
"""T1.154: the public hand-off guard docs describe the in-home plugin guard as replaceable today, name the managed
hook as planned, and quote the refusal texts the code returns. Text and policy checks, no Hermes."""

from __future__ import annotations

import re
from pathlib import Path

import pytest

from glasses import handoff_policy as hp

ROOT = Path(__file__).resolve().parents[2]
ARCHITECTURE = ROOT / "docs" / "handoff-guard.md"
TROUBLESHOOTING = ROOT / "docs" / "troubleshooting" / "hermes-handoff-refused-loop-guard.md"
EXAMPLE_CONFIG = ROOT / "deploy" / "examples" / "config.example.yaml"
README = ROOT / "hermes-plugin" / "glasses" / "README.md"
HOME_GUARD_DOCS = [ARCHITECTURE, TROUBLESHOOTING, EXAMPLE_CONFIG]
WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def flat(path: Path) -> str:
    return " ".join(path.read_text(encoding="utf-8").split())


@pytest.mark.parametrize("path", HOME_GUARD_DOCS, ids=lambda p: p.name)
def test_no_doc_offers_a_write_check_or_an_immutable_file_as_the_protection(path):
    text = flat(path).lower()
    for phrase in ("not writable by the worker", "must not be writable", "owner root", "0644", "test -w", "chattr"):
        assert phrase not in text, phrase


@pytest.mark.parametrize("path", [ARCHITECTURE, TROUBLESHOOTING], ids=lambda p: p.name)
def test_the_docs_say_the_guard_holds_only_if_the_worker_user_cannot_replace_or_remove_the_guard_files(path):
    text = flat(path)
    assert "replace or remove them" in text and "a write check on the file is not enough" in text
    assert "must not be able to" not in text
    assert "can remove or replace this in-home guard" in text


@pytest.mark.parametrize("path", HOME_GUARD_DOCS, ids=lambda p: p.name)
def test_the_managed_hook_is_always_called_planned_in_the_same_sentence(path):
    text = flat(path)
    hits = [m.start() for m in re.finditer(r"managed[- ]hook", text)]
    assert hits, path.name
    for start in hits:
        sentence = re.split(r"(?<=[.!?])\s", text[max(0, start - 300) : start + 120])
        window = " ".join(s for s in sentence if "managed" in s or "planned" in s)
        assert "planned" in window.lower(), text[max(0, start - 120) : start + 60]


def test_the_docs_do_not_say_the_out_of_process_guard_covers_the_unguarded_routes():
    for path in (ARCHITECTURE, TROUBLESHOOTING, README):
        text = flat(path)
        assert "guard covers them" not in text and "covers them" not in text, path.name
    assert "not verified by this project" in flat(ARCHITECTURE)


def test_the_recovery_step_for_a_pruned_ancestor_does_not_promise_a_restore():
    text = flat(TROUBLESHOOTING)
    assert "a longer retention cannot restore it" in text and "--event-retention-days 0" in text
    assert "with a longer `--event-retention-days`" not in text


def test_both_send_failure_and_idle_day_drops_are_named_for_a_direct_lane_card():
    for path in (ARCHITECTURE, TROUBLESHOOTING):
        text = flat(path)
        assert "30 idle days" in text and "repeated send failures" in text, path.name


def test_the_session_refusal_text_in_the_troubleshooting_page_is_the_text_the_code_returns():
    doc = flat(TROUBLESHOOTING)
    tail = "hand off with the kanban_create tool in a glasses session"
    assert f"loop-guard: refused <what>; {tail}" in doc
    plain = hp.decide("terminal", {"command": "hermes kanban create x"}, SESSION).message
    unread = hp.decide("terminal", {"command": "echo 'kanban"}, SESSION).message
    assert plain == f"loop-guard: refused hermes kanban create; {tail}"
    assert unread == f"loop-guard: refused a terminal call whose command could not be read; {tail}"
    assert "<what>` is `hermes kanban <action>` or says the command could not be read" in doc


def test_the_dollar_word_over_refusal_the_architecture_names_is_a_worker_only_plain_error():
    command = 'sudo -u "$USER" grep kanban create.log'
    assert '`sudo -u "$USER" grep kanban create.log` (known over-refusal)' in flat(ARCHITECTURE)
    verdict = hp.decide("terminal", {"command": command}, WORKER)
    assert verdict.refuse and not verdict.stop_task
    assert not hp.decide("terminal", {"command": command}, SESSION).refuse
