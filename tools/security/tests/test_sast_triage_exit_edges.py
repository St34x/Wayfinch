# SPDX-License-Identifier: Apache-2.0
"""Exit codes of the triage path that an untriaged ERROR does not already decide: a WARNING finding whose entry has
expired, and a triage policy problem next to findings that are all triaged."""

from datetime import timedelta
from pathlib import Path

import pytest
import triage

from test_sast_runner import GOOD_RULE, LINE, TODAY, World, entry, run


def test_an_expired_entry_of_a_warning_finding_is_exit_1(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    (world.rules / "demo.yaml").write_text(GOOD_RULE.replace("ERROR", "WARNING"), encoding="utf-8")
    world.triage.write_text(entry(triage.snippet_hash([LINE]), TODAY), encoding="utf-8")
    assert run(world, world.config(world.report((world.result("WARNING"),)))) == 1
    assert "triage expired" in capsys.readouterr().out


def test_a_policy_problem_with_every_finding_triaged_or_no_finding_is_exit_1(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    (world.rules / "demo.yaml").write_text(GOOD_RULE.replace("ERROR", "WARNING"), encoding="utf-8")
    snippet = triage.snippet_hash([LINE])
    world.triage.write_text(entry(snippet, TODAY + timedelta(days=30), reason="short"), encoding="utf-8")
    assert run(world, world.config(world.report((world.result("WARNING"),)))) == 1
    assert "triage problem" in capsys.readouterr().out
