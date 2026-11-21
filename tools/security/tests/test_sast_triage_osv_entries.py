# SPDX-License-Identifier: Apache-2.0
"""sast.run applies only the `opengrep` entries of the shared triage.toml (T1.208e item 2, review T1.208d I1): the
stanza `sca.py` prints for an advisory is an `osv` entry, and it is neither stale nor a match for a SAST finding."""

from datetime import timedelta
from pathlib import Path

import pytest
import triage
from triage_text import OSV, entry_text

from test_sast_runner import LINE, TODAY, World, entry, run


def test_an_osv_entry_in_the_shared_file_is_not_stale_for_the_sast_run(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    world.triage.write_text(entry_text(OSV), encoding="utf-8")
    assert run(world, world.config()) == 0
    out = capsys.readouterr().out
    assert "triage stale" not in out
    assert "sast: 0 finding(s), 0 untriaged ERROR" in out


def test_a_stale_opengrep_entry_still_fails_next_to_an_osv_entry_and_only_it_is_named(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    stale = entry("0123456789ab", TODAY + timedelta(days=30))
    world.triage.write_text(entry_text(OSV) + stale, encoding="utf-8")
    assert run(world, world.config()) == 1
    out = capsys.readouterr().out
    assert "triage stale: wayfinch.demo tools/a.py" in out
    assert OSV["id"] not in out


def test_a_triaged_finding_passes_with_an_osv_entry_in_the_file(tmp_path: Path) -> None:
    world = World(tmp_path)
    live = entry(triage.snippet_hash([LINE]), TODAY + timedelta(days=30))
    world.triage.write_text(entry_text(OSV) + live, encoding="utf-8")
    assert run(world, world.config(world.report((world.result(),)))) == 0


def test_an_osv_entry_does_not_triage_a_sast_finding_of_the_same_id_and_path(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    lookalike = {**OSV, "id": "wayfinch.demo", "path": "tools/a.py", "package": "tools==1.0"}
    world.triage.write_text(entry_text(lookalike), encoding="utf-8")
    assert run(world, world.config(world.report((world.result(),)))) == 1
    assert "FAIL ERROR wayfinch.demo tools/a.py:2" in capsys.readouterr().out
