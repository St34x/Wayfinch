# SPDX-License-Identifier: Apache-2.0
"""Every rule against its samples with the real, pinned opengrep (skipped without the binary, a failure under
SCA_REAL_REQUIRED=1, see real_tools.py): the positive
sample fires exactly its rule, the negative sample fires none; the rule ids equal the sample pairs."""

import json
import tempfile
from pathlib import Path

import common
import pytest
import real_tools
import sast
import sast_rules

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

RULES = sast.HERE / "rules"
SAMPLES = sast.HERE / "tests" / "rule-samples"
IDS = sast_rules.check_rules(RULES, SAMPLES)


def canonical(directory: Path) -> Path:
    """What the runner hands opengrep: the guarded rules as one canonical JSON file, never a rule file."""
    return sast_rules.write_config(sast_rules.load_rules(RULES, SAMPLES).config, directory)


def fired(sample: Path) -> list[str]:
    """The rule ids that fire on a copy of `sample` named *.py in a private directory."""
    with (
        tempfile.TemporaryDirectory(prefix="sast-sample-") as tmp,
        common.verified_copy("opengrep") as binary,
    ):
        target = Path(tmp) / "sample.py"
        target.write_text(sample.read_text(encoding="utf-8"), encoding="utf-8")
        argv = sast.build_argv(binary, canonical(Path(tmp)), [str(target)])
        done = common.run_tool(argv, sast.scan_env(Path(tmp)), 120)
    assert done.returncode == 0, done.stderr
    report = json.loads(done.stdout)
    assert report["errors"] == []
    return sorted(item["check_id"] for item in report["results"])


def test_the_samples_are_exactly_the_rules() -> None:
    names = {path.name.split(".pos.py.txt")[0] for path in SAMPLES.glob("*.pos.py.txt")}
    names |= {path.name.split(".neg.py.txt")[0] for path in SAMPLES.glob("*.neg.py.txt")}
    assert names == set(IDS)


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("rule_id", IDS)
def test_the_positive_sample_fires_exactly_its_rule(rule_id: str) -> None:
    hits = fired(SAMPLES / f"{rule_id}.pos.py.txt")
    assert hits and set(hits) == {rule_id}


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize("rule_id", IDS)
def test_the_negative_sample_fires_nothing(rule_id: str) -> None:
    assert fired(SAMPLES / f"{rule_id}.neg.py.txt") == []


@pytest.mark.usefixtures("real_opengrep")
def test_the_real_tree_has_no_untriaged_error(capsys: pytest.CaptureFixture[str]) -> None:
    assert sast.run(common.REPO) == 0, capsys.readouterr().out
