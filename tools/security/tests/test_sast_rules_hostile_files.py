# SPDX-License-Identifier: Apache-2.0
"""The rule guard against hostile or sloppy rule directories, and the runner against a report that omits the keys an
honest scanner always writes."""

import os
from pathlib import Path
from typing import Any

import pytest
import sast_rules
from common import SecurityError

GOOD = (
    "# SPDX-License-Identifier: Apache-2.0\nrules:\n  - id: wayfinch.demo\n    severity: ERROR\n"
    "    languages: [python]\n    message: m\n    pattern: $X == $X\n"
)


def make(tmp_path: Path, files: dict[str, bytes], samples: tuple[str, ...] = ("wayfinch.demo",)) -> tuple[Path, Path]:
    rules, sample_dir = tmp_path / "rules", tmp_path / "samples"
    rules.mkdir()
    sample_dir.mkdir()
    for name, data in files.items():
        (rules / name).write_bytes(data)
    for rule_id in samples:
        for kind in ("pos", "neg"):
            (sample_dir / f"{rule_id}.{kind}.py.txt").write_text("x = 1\n", encoding="utf-8")
    return rules, sample_dir


@pytest.mark.parametrize(
    "data",
    [
        b"\xef\xbb\xbf" + GOOD.encode(),
        GOOD.replace("\n", "\r\n").encode(),
        GOOD.encode() + b"\xff\xfe",
        GOOD.replace("ERROR", "error").encode(),
        GOOD.replace("wayfinch.demo", "other.demo").encode(),
        GOOD.encode() + b"  - id: wayfinch.two\n",
        GOOD.encode() + b"# fetched from semgrep.dev/r/python\n",
        GOOD.encode() + b"# licence: Commons Clause\n",
        b"",
    ],
    ids=[
        "bom",
        "crlf",
        "bad-utf8",
        "lowercase-severity",
        "foreign-prefix",
        "id-no-severity",
        "registry-url",
        "commons-clause",
        "empty",
    ],
)
def test_a_hostile_rule_file_is_refused(tmp_path: Path, data: bytes) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": data})
    with pytest.raises(SecurityError):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize("spelling", ["wayfinch.demo # c", '"wayfinch.demo"', "'wayfinch.demo'"])
def test_a_comment_or_quotes_around_the_id_are_read_as_yaml_reads_them(tmp_path: Path, spelling: str) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.replace("wayfinch.demo", spelling).encode()})
    assert list(sast_rules.check_rules(rules, samples)) == ["wayfinch.demo"]


def test_a_fifo_with_a_yaml_name_is_refused_without_blocking(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.encode()})
    os.mkfifo(rules / "pipe.yaml")
    with pytest.raises(SecurityError, match="regular"):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize("name", ["demo.yml", "demo.YAML", "demo.yaml.bak", "README.md", ".hidden"])
def test_a_file_with_another_name_in_the_rules_directory_is_refused(tmp_path: Path, name: str) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.encode(), name: b"x"})
    with pytest.raises(SecurityError, match="only regular"):
        sast_rules.check_rules(rules, samples)


def test_the_same_id_in_two_files_is_refused(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD.encode(), "b.yaml": GOOD.encode()})
    with pytest.raises(SecurityError, match="twice"):
        sast_rules.check_rules(rules, samples)


def test_a_rule_without_any_sample_file_is_refused(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.encode()}, samples=())
    with pytest.raises(SecurityError, match="no pos sample"):
        sast_rules.check_rules(rules, samples)


def test_a_sample_that_is_a_directory_is_refused(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.encode()})
    (samples / "wayfinch.demo.neg.py.txt").unlink()
    (samples / "wayfinch.demo.neg.py.txt").mkdir()
    with pytest.raises(SecurityError, match="no neg sample"):
        sast_rules.check_rules(rules, samples)


def test_a_nul_byte_in_a_rule_file_is_refused(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.encode() + b"\x00"})
    with pytest.raises(SecurityError):
        sast_rules.check_rules(rules, samples)


def test_a_lowercase_licence_tripwire_is_not_caught_known_gap(tmp_path: Path) -> None:
    """Documents the case-sensitive tripwire: 'agpl' in lower case passes the guard (it is a tripwire, not a proof)."""
    rules, samples = make(tmp_path, {"demo.yaml": GOOD.encode() + b"# derived from an agpl rule\n"})
    assert list(sast_rules.check_rules(rules, samples)) == ["wayfinch.demo"]


def test_a_report_without_an_errors_key_is_not_trusted() -> None:
    import sast

    top = Path("/r")
    report: dict[str, Any] = {"results": [], "paths": {"scanned": ["/r/tools/a.py"]}}
    import json

    with pytest.raises(SecurityError):
        sast.parse_report(json.dumps(report), top, ["tools/a.py"])


def test_a_report_without_a_skipped_key_is_the_real_clean_shape_and_skipped_rules_are_not_trusted() -> None:
    """The pinned opengrep writes `paths.skipped` only when it skipped a file (probe 2026-10-30: a clean run has
    `paths == {"scanned": [...]}`), so its absence is accepted; a non-empty `skipped_rules` is exit 2."""
    import json

    import sast

    report: dict[str, Any] = {"results": [], "errors": [], "paths": {"scanned": ["/r/tools/a.py"]}}
    assert sast.parse_report(json.dumps(report), Path("/r"), ["tools/a.py"]) == []
    for bad in ({"paths": {"scanned": ["/r/tools/a.py"], "skipped": None}}, {"skipped_rules": [{"id": "x"}]}):
        with pytest.raises(SecurityError):
            sast.parse_report(json.dumps({**report, **bad}), Path("/r"), ["tools/a.py"])
