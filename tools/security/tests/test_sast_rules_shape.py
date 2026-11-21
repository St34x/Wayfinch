# SPDX-License-Identifier: Apache-2.0
"""The guard parses each rule file strictly and checks the tree: scope keys, anchors, aliases, merge keys, tags, a
second document, duplicate keys and control characters are refused; flow style is read as YAML reads it. The runner
refuses a report entry of a rule the guard did not see."""

from pathlib import Path

import pytest
import sast_rules
from common import SecurityError

from test_sast_rules import GOOD, make
from test_sast_runner import World, run

RULE = "  - id: wayfinch.demo\n    severity: ERROR\n    languages: [python]\n    message: m\n    pattern: $X == $Y\n"
HEAD = "# SPDX-License-Identifier: Apache-2.0\nrules:\n"


@pytest.mark.parametrize(
    ("extra", "message"),
    [
        ("    paths:\n      exclude:\n        - tools/*\n", "scope key"),
        ('    paths:\n      include: ["none/*"]\n', "scope key"),
        ("    include: x\n", "scope key"),
        ("    exclude: x\n", "scope key"),
        ("    options:\n      symbolic_propagation: true\n", "scope key"),
        ("    metadata: {a: {b: [{paths: x}]}}\n", "scope key"),
        ("  - {id: wayfinch.x, severity: ERROR, languages: [python], message: m, paths: {}}\n", "scope key"),
        ("  - {id: evil.hidden, severity: ERROR, languages: [python], message: m, pattern: $X}\n", "does not start"),
        ("---\n", "guard reads"),
        ("---\nrules: []\n", "guard reads"),
        ("    metadata: &p x\n", "anchor or alias"),
        ("    metadata: *p\n", "anchor or alias"),
        ("    metadata: !!str m\n", "explicit YAML tag"),
        ("    metadata: !custom m\n", "explicit YAML tag"),
        ("    <<: {paths: x}\n", "merge key"),
        ("    message: a\rb\n", "control character"),
        ("    message: again\n", "defined twice"),
        ("    ? [a]\n    : b\n", "must be a string|guard reads"),
        ("    on: x\n", "must be a string"),
    ],
)
def test_a_shape_the_guard_cannot_read_or_a_scope_key_is_refused(tmp_path: Path, extra: str, message: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": HEAD + RULE + extra})
    with pytest.raises(SecurityError, match=message):
        sast_rules.check_rules(rules, samples)


def test_flow_style_and_regex_braces_are_read_as_yaml_reads_them(tmp_path: Path) -> None:
    regex = (
        "    metadata: {a: [b, c]}\n    patterns:\n      - pattern: $X\n      - metavariable-regex:\n"
        '          metavariable: $X\n          regex: ^(?!a)[bB]{1,2} != f"{x}"\n'
    )
    rule = RULE.replace("    pattern: $X == $Y\n", "")
    rules, samples = make(tmp_path, {"a.yaml": HEAD + rule + regex, "b.yaml": GOOD.replace("demo", "demo2")})
    for kind in ("pos", "neg"):
        (samples / f"wayfinch.demo2.{kind}.py.txt").write_text("x = 1\n", encoding="utf-8")
    assert list(sast_rules.check_rules(rules, samples)) == ["wayfinch.demo", "wayfinch.demo2"]


@pytest.mark.parametrize(("rule", "severity"), [("evil.hidden", "ERROR"), ("wayfinch.demo", "CRITICAL")])
def test_a_report_entry_the_guard_did_not_see_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], rule: str, severity: str
) -> None:
    world = World(tmp_path)
    result = world.result(severity)
    result["check_id"] = rule
    assert run(world, world.config(world.report((result,)))) == 2
    assert "is not a guarded rule" in capsys.readouterr().err


def test_a_non_ascii_file_name_is_exit_2_with_its_reason_and_the_scanner_never_runs(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path, ("tools/a.py", "tools/\u00fc.py"))
    assert run(world, world.config()) == 2
    assert "non-ASCII file name; rename 'tools/\u00fc.py'" in capsys.readouterr().err
    assert not world.marker.exists()
