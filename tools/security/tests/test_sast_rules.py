# SPDX-License-Identifier: Apache-2.0
"""The rule guard (sast_rules.check_rules): every violation of the rules directory is a SecurityError (exit 2)."""

from pathlib import Path

import pytest
import sast_rules
from common import SecurityError

GOOD = (
    "# SPDX-License-Identifier: Apache-2.0\nrules:\n  - id: wayfinch.demo\n    languages: [python]\n"
    "    severity: ERROR\n    message: m\n    pattern: $X == $X\n"
)


def make(tmp_path: Path, files: dict[str, str], samples: tuple[str, ...] = ("wayfinch.demo",)) -> tuple[Path, Path]:
    rules = tmp_path / "rules"
    rules.mkdir()
    for name, text in files.items():
        (rules / name).write_text(text, encoding="utf-8")
    sample_dir = tmp_path / "samples"
    sample_dir.mkdir()
    for rule_id in samples:
        for kind in ("pos", "neg"):
            (sample_dir / f"{rule_id}.{kind}.py.txt").write_text("x = 1\n", encoding="utf-8")
    return rules, sample_dir


def test_a_good_rules_directory_returns_the_ids(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD})
    assert list(sast_rules.check_rules(rules, samples)) == ["wayfinch.demo"]


def test_a_missing_or_empty_rules_directory_is_refused(tmp_path: Path) -> None:
    with pytest.raises(SecurityError, match="not a directory"):
        sast_rules.check_rules(tmp_path / "none", tmp_path)
    rules, samples = make(tmp_path, {})
    with pytest.raises(SecurityError, match="holds no rule file"):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize(
    ("files", "message"),
    [
        ({"a.yaml": GOOD.replace("# SPDX-License-Identifier: Apache-2.0", "# nothing")}, "SPDX"),
        ({"a.yaml": GOOD + "# Commons Clause\n"}, "tripwire"),
        ({"a.yaml": GOOD + "# see semgrep.dev/r/python\n"}, "tripwire"),
        ({"a.yaml": GOOD, "LICENSE": "x"}, "only regular"),
        ({"a.yaml": GOOD, "b.yml": GOOD}, "only regular"),
        ({"a.yaml": GOOD.replace("wayfinch.demo", "other.demo")}, "does not start with"),
        ({"a.yaml": GOOD.replace("ERROR", "CRITICAL")}, "severity CRITICAL"),
        ({"a.yaml": GOOD.replace("    severity: ERROR\n", "")}, "severity is missing"),
        ({"a.yaml": "# SPDX-License-Identifier: Apache-2.0\nrules: []\n"}, "must be a non-empty list"),
        ({"a.yaml": GOOD, "b.yaml": GOOD}, "twice"),
    ],
)
def test_a_bad_rule_file_is_refused(tmp_path: Path, files: dict[str, str], message: str) -> None:
    rules, samples = make(tmp_path, files)
    with pytest.raises(SecurityError, match=message):
        sast_rules.check_rules(rules, samples)


def test_a_symlinked_rule_file_and_a_subdirectory_are_refused(tmp_path: Path) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD})
    (rules / "link.yaml").symlink_to(rules / "a.yaml")
    with pytest.raises(SecurityError, match="only regular"):
        sast_rules.check_rules(rules, samples)
    (rules / "link.yaml").unlink()
    (rules / "sub.yaml").mkdir()
    with pytest.raises(SecurityError, match="only regular"):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize("kind", ["pos", "neg"])
def test_a_rule_without_a_sample_is_refused(tmp_path: Path, kind: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD})
    (samples / f"wayfinch.demo.{kind}.py.txt").unlink()
    with pytest.raises(SecurityError, match=f"no {kind} sample"):
        sast_rules.check_rules(rules, samples)


def test_the_spdx_line_must_be_in_the_first_five_lines(tmp_path: Path) -> None:
    late = "\n" * 5 + GOOD
    rules, samples = make(tmp_path, {"a.yaml": late})
    with pytest.raises(SecurityError, match="SPDX"):
        sast_rules.check_rules(rules, samples)
