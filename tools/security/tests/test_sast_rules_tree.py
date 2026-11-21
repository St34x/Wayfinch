# SPDX-License-Identifier: Apache-2.0
"""The guard parses, validates the tree and re-serialises it; opengrep gets only that canonical file. A key that a
line reading could miss (a fake block scalar header inside a multi-line quoted scalar) is a key of the tree, so the
whole class of hidden scope keys ends at the guard (exit 2). The planted `ssl=False` finding still fails the run."""

import json
import shutil
import stat
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import date
from pathlib import Path

import pytest
import real_tools
import sast
import sast_rules
from common import SecurityError

from test_sast_real_binary_edges import make_repo
from test_sast_rules import make
from test_sast_rules_scope_keys import RULE_ID, SKIP, SOURCE, TODAY, config
from test_sast_rules_shape import HEAD, RULE
from test_sast_runner import World

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

EXCLUDE = f"    paths:\n      exclude:\n        - {SKIP}\n"
TAIL = "    pattern: $X.check_hostname = False\n"
TOP = f"  - id: {RULE_ID}\n    languages: [python]\n    severity: ERROR\n"


def hidden(opening: str, fake: str, closing: str, scope: str = EXCLUDE) -> str:
    """A multi-line quoted message whose middle line looks like a block scalar header, then a real scope key."""
    return f"{TOP}    message: {opening}abc\n{fake}\n    def{closing}\n{scope}{TAIL}"


REPRODUCERS = {
    # the rule keys at column 4, the fake header at column 2 or 3 or on the `- ` line of the rule
    "rev dq col2": TOP + '    message: "m\n  regex: |\n    "\n' + EXCLUDE + TAIL,
    "rev dq col3": TOP + '    message: "m\n   regex: |\n    "\n' + EXCLUDE + TAIL,
    "rev sq col2": TOP + "    message: 'm\n  regex: |\n    '\n" + EXCLUDE + TAIL,
    "rev sq col3": TOP + "    message: 'm\n   message: >-\n    '\n" + EXCLUDE + TAIL,
    "rev dq on dash line": f'  - message: "m\n  regex: |\n    "\n    id: {RULE_ID}\n    languages: [python]\n'
    "    severity: ERROR\n" + EXCLUDE + TAIL,
    # the fake header at column 0, folded or literal, single or double quotes, exclude or include
    "sec dq literal": hidden('"', "message: |", '"'),
    "sec sq literal": hidden("'", "message: |", "'"),
    "sec dq folded strip": hidden('"', "message: >-", '"'),
    "sec dq include nomatch": hidden('"', "message: |", '"', "    paths:\n      include:\n        - nomatch\n"),
    "sec sq include flow": hidden("'", "message: >-", "'", "    paths:\n      include: [nomatch]\n"),
}


def write(cfg: sast.Config, text: str) -> sast.Config:
    (cfg.rules / "tls.yaml").write_text(HEAD + text, encoding="utf-8")
    return cfg


@pytest.mark.parametrize("case", sorted(REPRODUCERS))
def test_every_hidden_scope_key_reproducer_is_refused_at_the_guard(tmp_path: Path, case: str) -> None:
    cfg = write(config(tmp_path, ""), REPRODUCERS[case])
    with pytest.raises(SecurityError, match=r"tls.yaml: rules\[0\]: a scope key \(paths\)"):
        sast_rules.check_rules(cfg.rules, cfg.samples)


@pytest.mark.parametrize("case", sorted(REPRODUCERS))
def test_every_reproducer_is_exit_2_with_the_real_binary_and_the_binary_never_runs(tmp_path: Path, case: str) -> None:
    cfg = write(config(tmp_path, ""), REPRODUCERS[case])
    ran: list[int] = []

    @contextmanager
    def copy() -> Iterator[Path]:
        ran.append(1)
        raise AssertionError("the scanner must not start")
        yield Path("/nonexistent")

    repo = make_repo(tmp_path, {"tools/x.py": SOURCE})
    guarded_only = sast.Config(cfg.rules, cfg.samples, cfg.triage_file, copy, 120)
    assert sast.run(repo, guarded_only, TODAY) == 2
    assert not ran


@pytest.mark.usefixtures("real_opengrep")
def test_the_quoted_message_without_the_scope_key_is_one_string_and_the_finding_stays(tmp_path: Path) -> None:
    text = hidden('"', "message: |", '"', "")
    cfg = write(config(tmp_path, ""), text)
    tree = json.loads(sast_rules.load_rules(cfg.rules, cfg.samples).config)
    assert [rule["message"] for rule in tree["rules"] if rule["id"] == RULE_ID] == ["abc message: | def"]
    assert sast.run(make_repo(tmp_path, {"tools/x.py": SOURCE}), cfg, TODAY) == 1


PROBE = (
    "import aiohttp\n\n\nasync def fetch(session: aiohttp.ClientSession, url: str) -> bytes:\n"
    "    async with session.get(url, ssl=False) as response:\n        return await response.read()\n"
)
ORIGINAL = (
    "    message: Certificate or hostname verification is switched off; trust the right CA instead of disabling the"
    " check.\n"
)
HIDDEN = (
    '    message: "Certificate or hostname verification is switched off;\nmessage: |\n'
    '    trust the right CA instead of disabling the check."\n    paths:\n      exclude:\n        - "*vuln_probe.py"\n'
)


def real_rules(tmp: Path, change: tuple[str, str] | None = None) -> sast.Config:
    rules = tmp / "rules"
    shutil.copytree(sast.HERE / "rules", rules)
    if change is not None:
        text = (rules / "tls.yaml").read_text(encoding="utf-8")
        assert change[0] in text
        (rules / "tls.yaml").write_text(text.replace(*change), encoding="utf-8")
    empty = tmp / "triage.toml"
    empty.write_text("", encoding="utf-8")
    return sast.Config(rules, sast.HERE / "tests" / "rule-samples", empty, timeout=120)


@pytest.mark.usefixtures("real_opengrep")
def test_the_planted_ssl_false_fails_and_the_hidden_exclude_of_the_review_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    repo = make_repo(tmp_path, {"tools/vuln_probe.py": PROBE})
    assert sast.run(repo, real_rules(tmp_path / "a"), date(2026, 10, 30)) == 1
    assert "FAIL ERROR wayfinch.tls-verify-disabled tools/vuln_probe.py:5" in capsys.readouterr().out
    assert sast.run(repo, real_rules(tmp_path / "b", (ORIGINAL, HIDDEN)), date(2026, 10, 30)) == 2
    assert "a scope key (paths)" in capsys.readouterr().err


def test_opengrep_gets_only_the_canonical_file_never_a_rule_file(tmp_path: Path) -> None:
    world = World(tmp_path)
    cfg = world.config()
    record = f"cat \"$3\" > '{tmp_path}/got.json'\nstat -c '%a %U' \"$3\" \"${{3%/*}}\" > '{tmp_path}/modes.txt'\n"
    script = world.stub.read_text(encoding="utf-8").replace("#!/bin/sh\n", "#!/bin/sh\n" + record)
    world.stub.write_text(script, encoding="utf-8")
    assert sast.run(world.repo, cfg, TODAY) == 0
    argv = (tmp_path / "argv.txt").read_text(encoding="utf-8").split("\n")
    assert argv[1] == "--config"
    assert argv[2].endswith("/guarded-rules/rules.json")
    assert not any(str(world.rules) in arg for arg in argv)
    assert not Path(argv[2]).exists()  # the private directory is gone after the run
    got = (tmp_path / "got.json").read_text(encoding="utf-8")
    assert got == sast_rules.load_rules(world.rules, world.samples).config
    assert json.loads(got) == {
        "rules": [{
            "id": "wayfinch.demo", "languages": ["python"], "message": "m", "pattern": "os.system(...)",
            "severity": "ERROR",
        }]
    }  # fmt: skip
    assert got == json.dumps(json.loads(got), sort_keys=True)
    modes = (tmp_path / "modes.txt").read_text(encoding="utf-8").split("\n")
    assert [line.split(" ")[0] for line in modes[:2]] == ["600", "700"]


def test_write_config_makes_a_private_file_and_refuses_an_existing_directory(tmp_path: Path) -> None:
    path = sast_rules.write_config('{"rules": []}', tmp_path)
    assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert stat.S_IMODE(path.parent.stat().st_mode) == 0o700
    assert path.read_text(encoding="utf-8") == '{"rules": []}'
    with pytest.raises(SecurityError, match="cannot write the canonical rules"):
        sast_rules.write_config("{}", tmp_path)


def test_the_canonical_config_of_the_real_rules_is_their_parsed_tree() -> None:
    import yaml

    rules = sast.HERE / "rules"
    guarded = sast_rules.load_rules(rules, sast.HERE / "tests" / "rule-samples")
    tree = [rule for path in sorted(rules.glob("*.yaml")) for rule in yaml.safe_load(path.read_text("utf-8"))["rules"]]
    assert json.loads(guarded.config) == {"rules": tree}
    assert len(guarded.severities) == len(tree) == 9


@pytest.mark.parametrize(
    ("extra", "message"),
    [
        ("    metadata:\n      a: 1\n      a: 2\n", "defined twice"),
        ("    metadata:\n      a: &x {paths: y}\n      b: *x\n", "anchor or alias"),
        ("    metadata: &x\n      a: b\n", "anchor or alias"),
        ("    metadata:\n      <<: {a: b}\n", "merge key"),
        ("    metadata: !!python/object:os.system x\n", "explicit YAML tag"),
        ("    metadata: !<tag:yaml.org,2002:str> x\n", "explicit YAML tag"),
        ("    metadata: ! x\n", "explicit YAML tag"),
        ("    metadata: [!!map {a: b}]\n", "explicit YAML tag"),
    ],
)
def test_duplicate_keys_anchors_aliases_merge_keys_and_tags_are_refused(
    tmp_path: Path, extra: str, message: str
) -> None:
    rules, samples = make(tmp_path, {"a.yaml": HEAD + RULE + extra})
    with pytest.raises(SecurityError, match=message):
        sast_rules.check_rules(rules, samples)


def test_a_tag_directive_is_refused_with_the_tag_it_declares(tmp_path: Path) -> None:
    text = "# SPDX-License-Identifier: Apache-2.0\n%TAG !e! tag:example.com,2000:\n---\nrules:\n" + RULE
    rules, samples = make(tmp_path, {"a.yaml": text.replace("message: m", "message: !e!x m")})
    with pytest.raises(SecurityError, match="explicit YAML tag"):
        sast_rules.check_rules(rules, samples)


OPERATOR = "    patterns:\n      - pattern: $X\n"
TAINT = "    mode: taint\n    pattern-sources:\n      - pattern: a\n    pattern-sinks:\n      - pattern: b\n"


@pytest.mark.parametrize(
    ("body", "message"),
    [
        (OPERATOR + "      - pattern-not: $Y\n        paths: x\n", r"scope key \(paths\)"),
        (OPERATOR + "      - pattern-not: $Y\n        pattern-inside: $Z\n", "exactly one key"),
        (OPERATOR + "      - pattern-either:\n          - pattern: a\n            focus: b\n", "not an allowed"),
        (
            OPERATOR + "      - metavariable-regex:\n          metavariable: $X\n          regex: a\n          x: b\n",
            "allowed",
        ),
        (OPERATOR + "      - metavariable-regex:\n          regex: a\n", "needs metavariable, regex"),
        (OPERATOR + "      - metavariable-pattern:\n          metavariable: $X\n", "one pattern"),
        (OPERATOR + "      - focus-metavariable: [$X, 1]\n", "non-empty string"),
        (OPERATOR + "      - pattern: 1\n", "non-empty string"),
        (OPERATOR + "      - pattern: 2026-10-30\n", "non-empty string"),
        (OPERATOR + "      - pattern:\n", "non-empty string"),
        ("    patterns: []\n", "non-empty list"),
        ("    pattern: a\n    pattern-regex: b\n", "is not a rule the guard accepts"),
        ("    pattern-not: a\n", "not an allowed rule key"),
        ("    mode: join\n    pattern: a\n", "is not a rule the guard accepts"),
        (TAINT.replace("    pattern-sinks:\n      - pattern: b\n", ""), "is not a rule the guard accepts"),
        (TAINT + "    pattern: c\n", "is not a rule the guard accepts"),
        (TAINT.replace("- pattern: a", "- pattern-not: a"), "not an allowed rule key"),
        (TAINT.replace("- pattern: a", "- pattern: a\n        label: x"), "not an allowed rule key"),
        ("    pattern: a\n    languages: python\n", "defined twice"),
    ],
)
def test_the_schema_refuses_nested_operators_it_does_not_know(tmp_path: Path, body: str, message: str) -> None:
    base = "  - id: wayfinch.demo\n    severity: ERROR\n    languages: [python]\n    message: m\n"
    rules, samples = make(tmp_path, {"a.yaml": HEAD + base + body})
    with pytest.raises(SecurityError, match=message):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize(("value", "message"), [("[python, 1]", "non-empty string"), ("python", "non-empty list")])
def test_languages_is_a_list_of_strings(tmp_path: Path, value: str, message: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": HEAD + RULE.replace("[python]", value)})
    with pytest.raises(SecurityError, match=message):
        sast_rules.check_rules(rules, samples)


@pytest.mark.parametrize("top", ["rules:\n" + RULE + "paths: x\n", "- a\n", "x: 1\n"])
def test_the_top_level_is_exactly_rules(tmp_path: Path, top: str) -> None:
    rules, samples = make(tmp_path, {"a.yaml": "# SPDX-License-Identifier: Apache-2.0\n" + top})
    with pytest.raises(SecurityError, match="exactly one key, rules"):
        sast_rules.check_rules(rules, samples)


def test_deep_nesting_is_a_security_error_not_a_crash(tmp_path: Path) -> None:
    deep = "    metadata: " + "[" * 5000 + "]" * 5000 + "\n"
    rules, samples = make(tmp_path, {"a.yaml": HEAD + RULE + deep})
    with pytest.raises(SecurityError):
        sast_rules.check_rules(rules, samples)
