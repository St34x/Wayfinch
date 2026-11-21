# SPDX-License-Identifier: Apache-2.0
"""What the runner prints when opengrep's messages and the repository's file names are hostile (stub scanner, plus the
real binary for names): a control character, a Unicode line break or a huge message can neither split an output line,
forge a `FAIL` line nor flood the terminal."""

import json
from pathlib import Path

import common
import pytest
import real_tools
import sast

from test_sast_real_binary_edges import POSITIVE, RULE, config, make_repo
from test_sast_runner import TODAY, World

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

HOSTILE = ["\x1b[2KFAIL", "a\rFAIL ERROR x", "a\u2028b\u2029c", "a\x85b", "a\x00b", "a\x7fb", "a\x0bb\x0cb", "a\\nb"]


def stub(world: World, stdout: str, stderr: str, rc: int) -> sast.Config:
    cfg = world.config(stdout, rc=rc)
    (world.tmp / "err.txt").write_text(stderr, encoding="utf-8")
    world.stub.write_text(
        f"#!/bin/sh\ncat '{world.tmp}/err.txt' >&2\ncat '{world.tmp}/report.json'\nexit {rc}\n", encoding="utf-8"
    )
    return cfg


def one_printable_line(text: str) -> str:
    """The single line of `text` (a trailing newline allowed) with no control or line-break character in it."""
    assert text.endswith("\n")
    line = text[:-1]
    assert len(text.splitlines()) == 1
    assert line.isprintable()
    return line


@pytest.mark.parametrize("message", HOSTILE)
def test_a_stderr_with_control_characters_is_one_printable_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], message: str
) -> None:
    world = World(tmp_path)
    assert sast.run(world.repo, stub(world, "", message + "\nsecond line\n", 2), TODAY) == 2
    assert one_printable_line(capsys.readouterr().err).startswith("sast: opengrep exited 2: ")


@pytest.mark.parametrize("message", HOSTILE)
def test_a_report_error_with_control_characters_is_one_printable_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], message: str
) -> None:
    world = World(tmp_path)
    report = json.dumps({"errors": [{"type": message, "message": message}, {"type": "t", "message": message}]})
    assert sast.run(world.repo, stub(world, report, "", 2), TODAY) == 2
    assert one_printable_line(capsys.readouterr().err).startswith("sast: opengrep exited 2: ")


@pytest.mark.parametrize("where", ["stderr", "report"])
def test_a_very_long_message_is_cut_before_it_is_printed(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], where: str
) -> None:
    world = World(tmp_path)
    huge = "\x1b\u2028" * 200_000
    cfg = (
        stub(world, "", huge, 2)
        if where == "stderr"
        else stub(world, json.dumps({"errors": [{"type": "t", "message": huge}]}), "", 2)
    )
    assert sast.run(world.repo, cfg, TODAY) == 2
    assert len(one_printable_line(capsys.readouterr().err)) < 4000


@pytest.mark.parametrize("errors", [[None], ["text"], [{"type": "t"}], [{"message": "m"}], [1, 2], {"a": 1}])
def test_malformed_report_errors_are_the_no_message_line_not_a_traceback(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], errors: object
) -> None:
    world = World(tmp_path)
    assert sast.run(world.repo, stub(world, json.dumps({"errors": errors}), "", 2), TODAY) == 2
    assert capsys.readouterr().err == "sast: opengrep exited 2 with no message on stderr or in its report\n"


@pytest.mark.parametrize("rc", [0, 2])
def test_a_deeply_nested_report_is_exit_2_not_a_traceback(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], rc: int
) -> None:
    """json.loads raises RecursionError on `[` * 200000; it is exit 2 with one line, never a traceback."""
    world = World(tmp_path)
    assert sast.run(world.repo, stub(world, "[" * 200_000, "", rc), TODAY) == 2
    line = one_printable_line(capsys.readouterr().err)
    assert line.startswith("sast: opengrep report is not JSON: " if rc == 0 else "sast: opengrep exited 2 with no")


def test_a_non_ascii_name_with_a_line_separator_is_one_printable_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    repo = make_repo(tmp_path, {"tools/a\u2028FAIL.py": POSITIVE, "tools/ok.py": "x = 1\n"})
    assert sast.run(repo, config(tmp_path), TODAY) == 2
    assert "non-ASCII file name" in one_printable_line(capsys.readouterr().err)


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("name", ["tools/a\x1bb.py", "tools/a\x7fb.py", "tools/a\tb.py", "tools/a\\b.py"])
def test_a_scanned_file_name_with_a_control_character_is_one_escaped_fail_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], name: str
) -> None:
    repo = make_repo(tmp_path, {name: POSITIVE, "tools/ok.py": "x = 1\n"})
    assert sast.run(repo, config(tmp_path), TODAY) == 1
    lines = capsys.readouterr().out.split("\n")
    assert all(line.isprintable() for line in lines)
    fails = [line for line in lines if line.startswith("FAIL")]
    assert len(fails) == 1
    assert fails[0].startswith(f"FAIL ERROR {RULE} {common.printable(name)}:")


def test_a_triage_line_for_a_name_with_an_escape_character_is_printable(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    world.triage.write_text(
        f'[[triage]]\ntool = "opengrep"\nid = "{RULE}"\npath = "tools/x\\u001b[2Kb.py"\nsnippet = "0123456789ab"\n'
        'verdict = "accepted"\nreason = "stale entry whose path holds an escape character"\nexpires = 2026-12-01\n',
        encoding="utf-8",
    )
    assert sast.run(world.repo, world.config(world.report(), rc=0), TODAY) == 1
    out = capsys.readouterr().out
    assert all(line.isprintable() for line in out.split("\n")) and "\x1b" not in out


@pytest.mark.usefixtures("real_opengrep")
def test_a_file_name_with_a_carriage_return_is_exit_2_with_one_printable_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    """opengrep 1.31 turns the \\r into a newline and reports File not found: the run fails closed."""
    repo = make_repo(tmp_path, {"tools/a\rb.py": POSITIVE, "tools/ok.py": "x = 1\n"})
    assert sast.run(repo, config(tmp_path), TODAY) == 2
    assert one_printable_line(capsys.readouterr().err).startswith("sast: opengrep exited 2")
