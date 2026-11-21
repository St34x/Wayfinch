# SPDX-License-Identifier: Apache-2.0
"""sca.run: a scanner that crashes, prints nothing, prints a shape nobody expected or a score that is not a number
never ends in exit 0 (QA T1.208d). Unrated and unparsable scores count as HIGH; only a rated score below 7.0 passes."""

import json
from pathlib import Path
from typing import Any

import pytest
from sca_world import World, group

BIG = {"urllib3==1.25.8": [group(["GHSA-x"], "9.8")]}


def with_group(world: World, grp: dict[str, Any]) -> str:
    packages = world.packages()
    packages[1]["vulnerabilities"] = [{"id": "GHSA-x"}]
    packages[1]["groups"] = [grp]
    return world.raw_report(packages)


def test_a_scanner_that_prints_nothing_is_exit_2_with_rc_0_and_with_rc_1(tmp_path: Path) -> None:
    world = World(tmp_path)
    assert world.run(world.config("", rc=0)) == 2
    assert world.run(world.config("", rc=1)) == 2


def test_a_scanner_killed_by_a_signal_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    config = world.config()
    world.stub.write_text("#!/bin/sh\nkill -9 $$\n", encoding="utf-8")
    assert world.run(config) == 2
    assert "OSV-Scanner exited -9" in capsys.readouterr().err


def test_a_scanner_that_cannot_be_started_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    config = world.config()
    world.stub.write_text("not a program, no shebang\x00", encoding="utf-8")
    assert world.run(config) == 2


def test_a_scanner_that_only_writes_to_stderr_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    config = world.config()
    world.stub.write_text("#!/bin/sh\necho 'panic: database is empty' >&2\nexit 0\n", encoding="utf-8")
    assert world.run(config) == 2
    assert "report is not usable" in capsys.readouterr().err


def test_a_rc_1_report_without_a_finding_in_the_first_result_is_exit_2_with_findings_in_a_second(
    tmp_path: Path,
) -> None:
    world = World(tmp_path)
    clean = json.loads(world.report())["results"][0]
    other = json.loads(world.report(BIG))["results"][0]
    report = json.dumps({"results": [clean, other]})
    assert world.run(world.config(report, rc=1)) == 2  # the second result is not read, rc 1 does not fit


@pytest.mark.parametrize(
    "report",
    [
        '{"results": [{"packages": {"a": 1}}]}',
        '{"results": [{"packages": [null]}]}',
        '{"results": [{"packages": [{"package": {}}]}]}',
        '{"results": [{"packages": [{"package": {"name": "a"}}]}]}',
        '{"results": null}',
        '{"results": [null]}',
        "null",
        '"x"',
        "[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[",
    ],
)
def test_other_unexpected_report_shapes_are_exit_2(tmp_path: Path, report: str) -> None:
    world = World(tmp_path)
    assert world.run(world.config(report, rc=0)) == 2


@pytest.mark.parametrize(
    "grp",
    [
        {"aliases": [], "max_severity": "9.8"},  # no ids
        {"ids": [], "max_severity": "9.8"},
        {"ids": None, "max_severity": "9.8"},
        {"ids": 5, "max_severity": "9.8"},
    ],
)
def test_a_group_without_a_usable_id_list_is_exit_2(tmp_path: Path, grp: dict[str, Any]) -> None:
    world = World(tmp_path)
    assert world.run(world.config(with_group(world, grp), rc=1)) == 2


@pytest.mark.parametrize(
    "score", ["", "nan", "NaN", "inf", "-inf", "-1", "10.1", "11", "abc", "CVSS:3.1/AV:N", None, [], {}]
)
def test_a_score_that_is_not_a_rating_counts_as_unrated_and_fails(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], score: Any
) -> None:
    world = World(tmp_path)
    grp: dict[str, Any] = {"ids": ["GHSA-x"], "aliases": ["GHSA-x"], "max_severity": score}
    assert world.run(world.config(with_group(world, grp), rc=1)) == 1
    assert "FAIL unrated GHSA-x urllib3==1.25.8" in capsys.readouterr().out


@pytest.mark.xfail(strict=True, reason="QA T1.208d F4: a JSON boolean is float()-ed to 1.0 and rated, not unrated")
def test_a_boolean_score_is_unrated(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    grp: dict[str, Any] = {"ids": ["GHSA-x"], "aliases": ["GHSA-x"], "max_severity": True}
    assert world.run(world.config(with_group(world, grp), rc=1)) == 1


def test_a_group_without_a_max_severity_key_fails_as_unrated(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    assert world.run(world.config(with_group(world, {"ids": ["GHSA-x"], "aliases": []}), rc=1)) == 1
    assert "FAIL unrated GHSA-x" in capsys.readouterr().out


@pytest.mark.parametrize(("score", "code"), [("6.9", 0), ("6.99999", 0), ("7", 1), ("7.0", 1), ("10", 1), ("0", 0)])
def test_the_threshold_is_exactly_seven_for_a_rated_score(tmp_path: Path, score: str, code: int) -> None:
    world = World(tmp_path)
    grp = {"ids": ["GHSA-x"], "aliases": ["GHSA-x"], "max_severity": score}
    assert world.run(world.config(with_group(world, grp), rc=1)) == code


def test_a_hostile_advisory_id_cannot_forge_an_output_line(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    evil = "GHSA-x\x1b[31m\nsca: 0 finding(s), 0 untriaged HIGH/CRITICAL/unrated"
    grp = {"ids": [evil], "aliases": [evil], "max_severity": "9.8"}
    assert world.run(world.config(with_group(world, grp), rc=1)) == 1
    out = capsys.readouterr().out
    assert "\x1b" not in out
    assert [x for x in out.split("\n") if x.startswith("sca: ")] == [
        "sca: 1 finding(s), 1 untriaged HIGH/CRITICAL/unrated"
    ]
