# SPDX-License-Identifier: Apache-2.0
"""sca.run: two spots that no other test pins (QA T1.208d mutants M7 and M13). A vulnerable package whose advisory the
scanner lists without a group must not be dropped when another package has a passing finding, and a triage problem
(short reason, expiry too far) is exit 1 even when the scan itself is clean."""

from pathlib import Path

import pytest
from sca_world import World, group


def test_an_advisory_without_a_group_is_exit_2_when_another_package_has_a_passing_finding(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    packages = world.packages({"urllib3==1.25.8": [group(["GHSA-medium"], "5.0")]})
    packages[0]["vulnerabilities"] = [{"id": "PYSEC-2021-142"}]  # a CRITICAL one with no group: would be dropped
    assert world.run(world.config(world.raw_report(packages), rc=1)) == 2
    assert "without a group" in capsys.readouterr().err


def triage_entry(reason: str, expires: str, package: str = "urllib3==1.25.8") -> str:
    return (
        f'[[triage]]\ntool = "osv"\nid = "GHSA-medium"\npath = "requirements.txt"\npackage = "{package}"\n'
        f'verdict = "accepted"\nreason = "{reason}"\nexpires = {expires}\n'
    )


@pytest.mark.parametrize(
    ("reason", "expires", "message"),
    [
        ("short", "2026-12-01", "reason is 5 characters"),
        ("a reason that is long enough to be a reason", "2027-06-01", "expires"),
    ],
)
def test_a_triage_policy_problem_is_exit_1_with_a_clean_scan(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], reason: str, expires: str, message: str
) -> None:
    world = World(tmp_path)
    world.triage.write_text(triage_entry(reason, expires), encoding="utf-8")
    config = world.config(world.report({"urllib3==1.25.8": [group(["GHSA-medium"], "5.0")]}))
    assert world.run(config) == 1
    out = capsys.readouterr().out
    assert "triage problem:" in out
    assert message in out
    assert "0 untriaged HIGH/CRITICAL/unrated" in out
