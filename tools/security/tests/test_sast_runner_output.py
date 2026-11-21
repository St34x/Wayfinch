# SPDX-License-Identifier: Apache-2.0
"""What the runner prints (stub scanner): a failing scanner is explained even with an empty stderr, and a file name
with control characters cannot forge or split a report line (SEC r2 #4, #5)."""

import json
from pathlib import Path

import pytest
import sast

from test_sast_runner import IN_SCOPE, OUT_OF_SCOPE, TODAY, World

FORGED = "tools/b\nFAIL ERROR wayfinch.demo tools/forged.py:9\x1b[2K.py"


def test_a_failing_scanner_with_an_empty_stderr_quotes_its_report_errors(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    errors = [{"type": "Rule parse error", "message": "Rule parse error in rule bad:\n Invalid pattern"}]
    assert sast.run(world.repo, world.config(world.report(errors=errors), rc=2), TODAY) == 2
    err = capsys.readouterr().err
    assert err == "sast: opengrep exited 2: Rule parse error: Rule parse error in rule bad:\\n Invalid pattern\n"


@pytest.mark.parametrize("stdout", ["", "not json", "[]", json.dumps({"errors": "x"}), json.dumps({"errors": []})])
def test_a_failing_scanner_with_nothing_to_quote_says_so(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], stdout: str
) -> None:
    world = World(tmp_path)
    assert sast.run(world.repo, world.config(stdout, rc=7), TODAY) == 2
    assert capsys.readouterr().err == "sast: opengrep exited 7 with no message on stderr or in its report\n"


def test_a_file_name_with_control_characters_cannot_forge_a_report_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    names = (*IN_SCOPE, FORGED)
    world = World(tmp_path, names + OUT_OF_SCOPE)
    result = dict(world.result(), path=str(world.repo / FORGED))
    report = world.report((result,), paths={"scanned": world.files(names)})
    assert sast.run(world.repo, world.config(report), TODAY) == 1
    lines = capsys.readouterr().out.split("\n")
    assert [line for line in lines if line.startswith("FAIL")] == [
        "FAIL ERROR wayfinch.demo tools/b\\nFAIL ERROR wayfinch.demo tools/forged.py:9\\x1b[2K.py:2"
    ]
    assert all(line.isprintable() for line in lines)
