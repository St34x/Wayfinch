# SPDX-License-Identifier: Apache-2.0
"""sca.run with a stub osv-scanner that prints a canned JSON report: command line, environment, threshold, triage and
every way a scan must not be trusted (exit 2)."""

from datetime import timedelta
from pathlib import Path
from typing import Any

import common
import pytest
import sca
from sca_world import PINS, TODAY, World, group

CRITICAL = {"pyyaml==5.3.1": [group(["PYSEC-2021-142", "GHSA-8q59-q68h-6hv4"], "9.8", ["CVE-2020-14343"])]}
HIGH = {"urllib3==1.25.8": [group(["GHSA-high"], "7.0")]}
MEDIUM = {"urllib3==1.25.8": [group(["GHSA-medium"], "6.9")]}
UNRATED = {"urllib3==1.25.8": [group(["PYSEC-9999-1"], "")]}


def entry(
    ident: str, expires: str, package: str = "pyyaml==5.3.1", reason: str = "the call site never loads untrusted yaml"
) -> str:
    return (
        f'[[triage]]\ntool = "osv"\nid = "{ident}"\npath = "requirements.txt"\npackage = "{package}"\n'
        f'verdict = "accepted"\nreason = "{reason}"\nexpires = {expires}\n'
    )


def test_the_command_line_and_the_environment(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("GITHUB_TOKEN", "do-not-pass")
    world = World(tmp_path)
    assert world.run(world.config()) == 0
    argv = world.argv()
    flags = argv[: argv.index("--lockfile")]
    assert flags == [
        "scan",
        "source",
        "--offline",
        "--no-resolve",
        "--all-packages",
        "--format",
        "json",
        "--config",
        argv[8],
    ]
    assert Path(argv[8]).name == "empty.toml"  # a private config: an osv-scanner.toml in the tree is never read
    assert argv[-1].startswith("requirements.txt:") and argv[-1].endswith("/requirements.txt")
    assert not argv[-1].endswith(str(world.repo / "requirements.txt"))  # the private copy, not the tracked file
    text = " ".join(argv)
    assert not any(word in text for word in ("http", "--download-offline-databases", "--serve", "--data-source"))
    env = dict(
        line.split("=", 1) for line in (tmp_path / "env.txt").read_text(encoding="utf-8").split("\n") if "=" in line
    )
    assert env["PATH"] == common.SAFE_PATH
    assert env["OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY"] != str(world.db)  # a private copy of the database
    assert "GITHUB_TOKEN" not in env


@pytest.mark.parametrize(
    ("found", "ident"), [(CRITICAL, "PYSEC-2021-142"), (HIGH, "GHSA-high"), (UNRATED, "PYSEC-9999-1")]
)
def test_high_critical_and_unrated_fail_and_print_a_stanza(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], found: dict[str, list[dict[str, Any]]], ident: str
) -> None:
    world = World(tmp_path)
    assert world.run(world.config(world.report(found))) == 1
    out = capsys.readouterr().out
    assert "FAIL" in out and ident in out
    assert f'tool = "osv"\nid = "{ident}"\npath = "requirements.txt"\npackage = ' in out
    assert "1 untriaged" in out


def test_unrated_is_reported_as_unrated_and_medium_is_listed_and_passes(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    world.run(world.config(world.report(UNRATED)))
    assert "unrated" in capsys.readouterr().out
    assert world.run(world.config(world.report(MEDIUM))) == 0
    out = capsys.readouterr().out
    assert "info 6.9 GHSA-medium urllib3==1.25.8 requirements.txt" in out
    assert "0 untriaged" in out


def test_triage_by_the_id_or_by_any_alias_passes_and_a_wrong_package_does_not(tmp_path: Path) -> None:
    world = World(tmp_path)
    config = world.config(world.report(CRITICAL))
    for ident in ("PYSEC-2021-142", "GHSA-8q59-q68h-6hv4", "CVE-2020-14343"):
        world.triage.write_text(entry(ident, (TODAY + timedelta(days=30)).isoformat()), encoding="utf-8")
        assert world.run(config) == 0, ident
    world.triage.write_text(entry("CVE-2020-14343", "2026-12-01", package="urllib3==1.25.8"), encoding="utf-8")
    assert world.run(config) == 1  # the entry names another package: finding active, entry stale


def test_a_stale_and_an_expired_entry_fail(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    world.triage.write_text(entry("CVE-2020-14343", "2026-12-01"), encoding="utf-8")
    assert world.run(world.config()) == 1  # no finding any more
    assert "triage stale: CVE-2020-14343 requirements.txt" in capsys.readouterr().out
    world.triage.write_text(entry("CVE-2020-14343", TODAY.isoformat()), encoding="utf-8")
    assert world.run(world.config(world.report(CRITICAL))) == 1  # expired: the finding is active again
    assert "triage expired: CVE-2020-14343" in capsys.readouterr().out


def test_an_opengrep_entry_in_the_shared_file_is_not_stale_for_the_dependency_run(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    world.triage.write_text(
        '[[triage]]\ntool = "opengrep"\nid = "wayfinch.demo"\npath = "tools/a.py"\nsnippet = "0123456789ab"\n'
        'verdict = "accepted"\nreason = "the matched line only runs a constant command"\nexpires = 2026-12-01\n',
        encoding="utf-8",
    )
    assert world.run(world.config()) == 0
    assert "stale" not in capsys.readouterr().out


def test_a_structural_triage_error_is_exit_2_and_the_scanner_never_runs(tmp_path: Path) -> None:
    world = World(tmp_path)
    world.triage.write_text("[[triage]\n", encoding="utf-8")
    assert world.run(world.config()) == 2
    assert not world.marker.exists()


def test_exit_128_no_packages_found_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    assert world.run(world.config(rc=128)) == 2
    assert "no packages" in capsys.readouterr().err


@pytest.mark.parametrize("rc", [2, 3, 127])
def test_any_other_exit_code_is_exit_2(tmp_path: Path, rc: int) -> None:
    world = World(tmp_path)
    assert world.run(world.config(rc=rc)) == 2


def test_rc_and_the_parsed_findings_must_agree(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    assert world.run(world.config(rc=1)) == 2  # rc 1, nothing parsed
    assert "disagree" in capsys.readouterr().err
    assert world.run(world.config(world.report(CRITICAL), rc=0)) == 2  # rc 0, a finding parsed


def test_a_package_with_vulnerabilities_but_no_group_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    packages = world.packages()
    packages[0]["vulnerabilities"] = [{"id": "GHSA-x"}]
    report = world.raw_report(packages)
    assert world.run(world.config(report, rc=1)) == 2


def test_a_package_count_that_differs_from_the_pin_count_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    packages = world.packages()[:-1]
    report = world.raw_report(packages)
    assert world.run(world.config(report)) == 2
    assert f"listed {len(PINS) - 1} package(s), requirements.txt pins {len(PINS)}" in capsys.readouterr().err


@pytest.mark.parametrize("report", ["not json", "[]", "{}", '{"results": []}', '{"results": [{"packages": 1}]}'])
def test_an_unusable_report_is_exit_2(tmp_path: Path, report: str) -> None:
    world = World(tmp_path)
    assert world.run(world.config(report, rc=0)) == 2


def test_a_scanner_that_times_out_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    config = world.config(pause=30)
    assert world.run(sca.Config(config.triage_file, config.db, config.copy, 0.5)) == 2
    assert "timed out" in capsys.readouterr().err
