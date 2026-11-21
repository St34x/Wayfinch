# SPDX-License-Identifier: Apache-2.0
"""Report cross-checks of the runner and the control-character edge of the rule guard, with the stub scanner: every
report shape that is not what a complete opengrep scan writes is exit 2 with a named reason, and a non-ASCII name
outside the scanned scope does not stop the run."""

from pathlib import Path
from typing import Any

import pytest
import sast_rules
from common import SecurityError

from test_sast_rules import GOOD, make
from test_sast_runner import World, run


@pytest.mark.parametrize("value", [None, {}, "x", 0])
def test_an_errors_entry_that_is_not_a_list_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], value: object
) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report(errors=value))) == 2
    assert "errors is missing or not a list" in capsys.readouterr().err


@pytest.mark.parametrize("key", ["results", "errors"])
def test_a_report_without_a_results_or_errors_list_is_exit_2(tmp_path: Path, key: str) -> None:
    world = World(tmp_path)
    report = world.report()
    del report[key]
    assert run(world, world.config(report)) == 2


@pytest.mark.parametrize("severity", ["error", "Error", "CRITICAL", "", "ERROR "])
def test_a_report_severity_outside_the_three_known_ones_is_exit_2(tmp_path: Path, severity: str) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report((world.result(severity),)))) == 2


def malformed(world: World, kind: str) -> Any:
    entry = world.result()
    if kind == "outside the repo":
        entry["path"] = "/etc/passwd"
    elif kind == "no lines":
        del entry["extra"]["lines"]  # type: ignore[attr-defined]
    elif kind == "text line number":
        entry["start"] = {"line": "two"}
    elif kind == "no check id":
        del entry["check_id"]
    else:
        return {"not a mapping": "x", "null": None, "list": [], "only an id": {"check_id": "wayfinch.demo"}}[kind]
    return entry


@pytest.mark.parametrize(
    "kind",
    ["outside the repo", "no lines", "text line number", "no check id", "not a mapping", "null", "list", "only an id"],
)
def test_a_malformed_result_entry_is_exit_2_never_a_crash(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], kind: str
) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report((malformed(world, kind),)))) == 2
    assert "a result is malformed" in capsys.readouterr().err


def test_a_report_severity_that_differs_from_the_rule_files_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report((world.result("INFO"),)))) == 2


def test_a_non_ascii_name_outside_the_scanned_scope_is_not_refused(tmp_path: Path) -> None:
    world = World(tmp_path, ("tools/a.py", "tools/tests/\u00fc.py", "docs/\u00fc.py", "tools/\u00fc.txt"))
    assert run(world, world.config(world.report(paths={"scanned": world.files(("tools/a.py",))}))) == 0


@pytest.mark.parametrize("char", ["\x00", "\x01", "\x08", "\x0b", "\x0c", "\x1b", "\x1f", "\x7f"])
def test_a_control_character_anywhere_in_a_rule_file_is_refused(tmp_path: Path, char: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD + f"# note{char}end\n"})
    with pytest.raises(SecurityError, match="control character"):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize("tail", ["---\n", "--- \n", "---\nrules: []\n", "...\n---\nrules: []\n"])
def test_a_second_yaml_document_is_refused(tmp_path: Path, tail: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD + tail})
    with pytest.raises(SecurityError, match="guard reads"):
        sast_rules.check_rules(rules, samples)


def test_a_tab_and_non_ascii_text_in_a_comment_or_message_are_accepted(tmp_path: Path) -> None:
    """A tab in a quoted message (PyYAML refuses one inside a plain scalar: fail closed) and in a comment."""
    text = GOOD.replace("message: m", 'message: "caf\u00e9 \u2014 stop!\t(a != b, c * d)"') + "# \u00fc\ttab\n"
    rules, samples = make(tmp_path, {"a.yaml": text})
    assert list(sast_rules.check_rules(rules, samples)) == ["wayfinch.demo"]
