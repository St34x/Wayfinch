# SPDX-License-Identifier: Apache-2.0
"""A block scalar never hides a sibling key: the guard parses the file, so a `paths:` after a block scalar is a key of
the tree and refused, and text inside one is text. With the real binary such a run is exit 2, never a clean 0. Rule ids
are `wayfinch.` and `a-z0-9-` only, so a report line cannot carry a bidi control."""

import json
from pathlib import Path

import pytest
import real_tools
import sast
import sast_rules
from common import SecurityError

from test_sast_real_binary_edges import make_repo
from test_sast_rules import GOOD, make
from test_sast_rules_scope_keys import RULE, RULE_ID, SKIP, SOURCE, TODAY, config
from test_sast_rules_shape import HEAD
from test_sast_runner import World

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

TAIL = RULE.replace("  - id:", "    id:").replace("    message: m\n", "")
EXCLUDE = f"    paths:\n      exclude:\n        - {SKIP}\n"
# A rule whose first key opens a block scalar, then a sibling scope key at the rule's key column (column 4).
FIRST = {
    "literal on a dash line": f"  - message: |\n      m\n{EXCLUDE}",
    "folded strip on a dash line": "  - message: >-\n      m\n    options:\n      symbolic_propagation: true\n",
    "plain value ending in :>": f"  - message: a :>\n{EXCLUDE}",
    "plain value ending in :|": f"  - message: a :|\n{EXCLUDE}",
    "tab after the dash": f"  -\tmessage: |\n      m\n{EXCLUDE}",
}
# Lines after the complete TLS rule (its keys at column 4).
AFTER = {
    "empty block, sibling at the key column": f"    metadata: |\n{EXCLUDE}",
    "blank line, then the sibling": f"    metadata: |\n      a\n\n{EXCLUDE}",
    "a line less indented than the first content line": "    metadata: |\n          deep\n"
    f"      paths:\n        exclude:\n          - {SKIP}\n",
    "an indentation indicator": f"    metadata: |2\n      a\n{EXCLUDE}",
    "a comment after the header": f"    metadata: | # c\n      a\n{EXCLUDE}",
    "a block scalar as a list item": f"    metadata:\n      - |\n        a\n{EXCLUDE}",
    "a nested dash": f"    metadata:\n      - - pattern: |\n          a\n{EXCLUDE}",
}
REAL = ["literal on a dash line", "plain value ending in :>", "folded strip on a dash line"]


def rule_text(case: str) -> str:
    return FIRST[case] + TAIL if case in FIRST else RULE + AFTER[case]


def write(cfg: sast.Config, case: str) -> sast.Config:
    (cfg.rules / "tls.yaml").write_text(HEAD + rule_text(case), encoding="utf-8")
    return cfg


@pytest.mark.parametrize("case", sorted(FIRST) + sorted(AFTER))
def test_the_guard_refuses_a_block_scalar_it_cannot_place_or_the_sibling_after_it(tmp_path: Path, case: str) -> None:
    cfg = write(config(tmp_path, ""), case)
    with pytest.raises(SecurityError, match="scope key|guard reads"):
        sast_rules.check_rules(cfg.rules, cfg.samples)


@pytest.mark.parametrize("case", REAL)
def test_a_sibling_scope_key_after_a_block_scalar_is_exit_2_with_the_real_binary(tmp_path: Path, case: str) -> None:
    repo = make_repo(tmp_path, {"tools/x.py": SOURCE})
    assert sast.run(repo, write(config(tmp_path, ""), case), TODAY) == 2


@pytest.mark.parametrize(
    ("text", "value"),
    [
        ("  - message: |\n      m\n" + TAIL, "m\n"),
        (RULE.replace("    message: m\n", "    message: |2\n       a\n"), " a\n"),
        (RULE.replace("    message: m\n", "    message: | # c\n      a\n"), "a\n"),
        (RULE.replace("    message: m\n", "    message: >-\n      a\n      b\n"), "a b"),
    ],
)
def test_a_block_scalar_is_read_as_yaml_reads_it_and_only_its_value_reaches_opengrep(
    tmp_path: Path, text: str, value: str
) -> None:
    """The headers the old line guard refused are plain YAML to the parser; the canonical config holds the value."""
    cfg = config(tmp_path, "")
    (cfg.rules / "tls.yaml").write_text(HEAD + text, encoding="utf-8")
    tree = json.loads(sast_rules.load_rules(cfg.rules, cfg.samples).config)
    assert [rule["message"] for rule in tree["rules"] if rule["id"] == RULE_ID] == [value]


@pytest.mark.parametrize("header", ["|", "|-", "|+", ">", ">-", ">+"])
def test_lines_indented_past_the_key_are_block_content_and_the_finding_stays(tmp_path: Path, header: str) -> None:
    """The boundary from the other side: `paths:` inside the block is text, so the guard passes it and the rule runs."""
    message = f"    message: {header}\n      paths:\n\n        exclude: [{SKIP}]\n"
    cfg = config(tmp_path, "")
    (cfg.rules / "tls.yaml").write_text(HEAD + RULE.replace("    message: m\n", message), encoding="utf-8")
    assert sast_rules.check_rules(cfg.rules, cfg.samples)[RULE_ID] == "ERROR"


@pytest.mark.usefixtures("real_opengrep")
def test_a_literal_block_holding_paths_text_still_reports_the_finding_with_the_real_binary(tmp_path: Path) -> None:
    message = "    message: |\n      paths:\n\n        exclude: [" + SKIP + "]\n"
    cfg = config(tmp_path, "")
    (cfg.rules / "tls.yaml").write_text(HEAD + RULE.replace("    message: m\n", message), encoding="utf-8")
    assert sast.run(make_repo(tmp_path, {"tools/x.py": SOURCE}), cfg, TODAY) == 1


@pytest.mark.parametrize(
    "rule_id", ["wayfinch.a\u202eb", "wayfinch.a\u200bb", "wayfinch.Demo", "wayfinch.a_b", "wayfinch."]
)
def test_a_rule_id_outside_lower_case_letters_digits_and_dashes_is_refused(tmp_path: Path, rule_id: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": GOOD.replace("wayfinch.demo", rule_id)})
    with pytest.raises(SecurityError, match="a-z, 0-9 and -"):
        sast_rules.check_rules(rules, samples)


def test_a_report_line_escapes_a_control_character_in_the_rule_id(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], monkeypatch: pytest.MonkeyPatch
) -> None:
    """Defence in depth behind the id shape: the guard is stubbed to accept the id, the line is still printable."""
    odd = "wayfinch.a\u202eb"
    monkeypatch.setattr(sast_rules, "load_rules", lambda rules, samples: sast_rules.Guarded({odd: "ERROR"}, "{}"))
    world = World(tmp_path)
    result = {**world.result(), "check_id": odd}
    assert sast.run(world.repo, world.config(world.report((result,))), TODAY) == 1
    assert capsys.readouterr().out.split("\n")[0] == "FAIL ERROR wayfinch.a\\u202eb tools/a.py:2"
