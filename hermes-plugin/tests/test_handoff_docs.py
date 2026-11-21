# SPDX-License-Identifier: Apache-2.0
"""T1.154: the public hand-off guard docs state the residuals the code has (direct-lane cards, unguarded routes,
writable plugin directory) and point at the test that pins the first one. Text checks, no Hermes."""

from __future__ import annotations

from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
DOCS = [ROOT / "docs" / "handoff-guard.md", ROOT / "docs" / "troubleshooting" / "hermes-handoff-refused-loop-guard.md"]
PINNED = "test_a_lane_card_whose_worker_removed_the_subscription_is_still_guarded"
GENERIC_CONTROL = (
    "a hook outside the Hermes home, installed by root, that the worker's user cannot change "
    "(planned: T1.227-T1.228; it needs a root-managed hook mechanism that the pinned Hermes does not have)"
)


@pytest.mark.parametrize("doc", DOCS, ids=lambda p: p.name)
def test_the_doc_names_the_direct_lane_residual_and_the_real_control(doc):
    text = " ".join(doc.read_text(encoding="utf-8").split())
    assert "direct lane" in text.lower() or "direct-lane" in text.lower()
    assert "`glasses:work`" in text and "unguarded" in text and "T1.218-T1.220" in text
    for route in ("cronjob_manage", "hermes cron", "execute_code"):
        assert route in text


def test_the_architecture_points_at_the_pinned_test_and_the_replaceable_plugin_residual():
    text = " ".join(DOCS[0].read_text(encoding="utf-8").split())
    assert PINNED in text and "replace or remove them" in text and "is **not enough**" in text
    assert GENERIC_CONTROL in text and "not writable by the worker's user" not in text
    assert PINNED in (ROOT / "hermes-plugin" / "tests" / "test_handoff_guard_live_scope.py").read_text(encoding="utf-8")


@pytest.mark.parametrize("doc", DOCS, ids=lambda p: p.name)
def test_the_planned_control_is_named_in_generic_words_with_its_task_ids(doc):
    text = " ".join(doc.read_text(encoding="utf-8").split())
    assert GENERIC_CONTROL in text


def test_no_public_file_names_the_host_file_of_the_planned_control():
    needle = "managed-" + "hooks"  # built at run time so this file does not name it
    public = [*(ROOT / "docs").rglob("*.md"), *(ROOT / "deploy" / "examples").rglob("*")]
    public += [*(ROOT / "hermes-plugin").rglob("*.py"), ROOT / "hermes-plugin/glasses/README.md", ROOT / "README.md"]
    hits = [p.name for p in public if p.is_file() and needle in p.read_text(encoding="utf-8", errors="replace")]
    assert hits == []


def test_no_doc_says_the_dropped_subscription_never_lifts_the_guard():
    for doc in DOCS:
        assert "does not lift the guard." not in " ".join(doc.read_text(encoding="utf-8").split())
