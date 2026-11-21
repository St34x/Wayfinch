# SPDX-License-Identifier: Apache-2.0
"""A rule file may not narrow where its rule applies. Another rule still scans the file, so the runner's scanned-file
cross-check cannot see a rule that skips it: the guard is the only defence. Whatever spelling of a scope key a rule
uses, a TLS finding in a scanned file is still reported (exit 1) or the run is refused (exit 2); exit 0 is a bypass."""

from datetime import date
from pathlib import Path

import pytest
import real_tools
import sast
import sast_rules
from common import SecurityError

from test_sast_real_binary_edges import make_repo
from test_sast_rules_shape import HEAD

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

TODAY = date(2026, 10, 30)
RULE_ID = "wayfinch.tls-verify-disabled"
SOURCE = "import ssl\n\nctx = ssl.create_default_context()\nctx.check_hostname = False\n"
SKIP = "x.py"
LS, NEL, PS = "\u2028", "\x85", "\u2029"
SCOPES = {
    "plain key": f"    paths:\n      exclude:\n        - {SKIP}\n",
    "double-quoted keys": f'    "paths":\n      "exclude":\n        - "{SKIP}"\n',
    "single-quoted keys": f"    'paths':\n      'exclude':\n        - '{SKIP}'\n",
    "explicit key": f"    ? paths\n    : exclude: [{SKIP}]\n",
    "escaped keys": f'    "p\\x61ths":\n      "\\x65xclude":\n        - "{SKIP}"\n',
    "quoted include": '    "paths":\n      "include":\n        - "nothing/*"\n',
    "line separator U+2028": f"    metadata: x{LS}    paths:{LS}      exclude:{LS}        - {SKIP}\n",
    "next line U+0085": f"    metadata: x{NEL}    paths:{NEL}      exclude:{NEL}        - {SKIP}\n",
    "paragraph separator U+2029": f"    metadata: x{PS}    paths:{PS}      exclude:{PS}        - {SKIP}\n",
}
RULE = (
    f"  - id: {RULE_ID}\n    languages: [python]\n    severity: ERROR\n    message: m\n"
    "    pattern: $X.check_hostname = False\n"
)


def config(tmp: Path, extra: str) -> sast.Config:
    """The TLS rule with `extra`, next to the real aiohttp and secrets rule files (which scan every file)."""
    rules = tmp / "rules"
    rules.mkdir()
    (rules / "tls.yaml").write_bytes((HEAD + RULE + extra).encode("utf-8"))
    for name in ("aiohttp.yaml", "secrets.yaml"):
        (rules / name).write_bytes((sast.HERE / "rules" / name).read_bytes())
    empty = tmp / "triage.toml"
    empty.write_text("", encoding="utf-8")
    return sast.Config(rules, sast.HERE / "tests" / "rule-samples", empty, timeout=120)


@pytest.mark.usefixtures("real_opengrep")
def test_the_unnarrowed_rule_reports_its_finding(tmp_path: Path) -> None:
    repo = make_repo(tmp_path, {"tools/x.py": SOURCE})
    assert sast.run(repo, config(tmp_path, ""), TODAY) == 1


def test_the_guard_refuses_the_plain_scope_key(tmp_path: Path) -> None:
    cfg = config(tmp_path, SCOPES["plain key"])
    with pytest.raises(SecurityError, match="scope key"):
        sast_rules.check_rules(cfg.rules, cfg.samples)


@pytest.mark.parametrize("spelling", sorted(SCOPES))
def test_the_guard_refuses_every_scope_key_spelling(tmp_path: Path, spelling: str) -> None:
    cfg = config(tmp_path, SCOPES[spelling])
    with pytest.raises(SecurityError, match="scope key|guard reads"):
        sast_rules.check_rules(cfg.rules, cfg.samples)


@pytest.mark.parametrize("spelling", ["double-quoted keys", "single-quoted keys", "explicit key", "escaped keys"])
def test_a_quoted_explicit_or_escaped_key_is_read_as_the_scope_key_it_spells(tmp_path: Path, spelling: str) -> None:
    cfg = config(tmp_path, SCOPES[spelling])
    with pytest.raises(SecurityError, match=r"scope key \(paths\)"):
        sast_rules.check_rules(cfg.rules, cfg.samples)


@pytest.mark.parametrize("key", ["options", "requires", "Paths", "min-version"])
def test_a_key_outside_the_allowlist_is_refused(tmp_path: Path, key: str) -> None:
    cfg = config(tmp_path, f"    {key}: x\n")
    with pytest.raises(SecurityError, match="scope key|allowed rule key"):
        sast_rules.check_rules(cfg.rules, cfg.samples)


def test_the_guard_returns_each_rules_own_severity(tmp_path: Path) -> None:
    cfg = config(tmp_path, "")
    (cfg.rules / "tls.yaml").write_text(HEAD + RULE.replace("severity: ERROR", "severity : INFO"), "utf-8")
    assert sast_rules.check_rules(cfg.rules, cfg.samples)[RULE_ID] == "INFO"


def test_a_severity_line_inside_a_block_scalar_is_text(tmp_path: Path) -> None:
    cfg = config(tmp_path, "")
    text = HEAD + RULE.replace("    message: m\n", "    message: |\n      severity: INFO\n")
    (cfg.rules / "tls.yaml").write_text(text, "utf-8")
    assert sast_rules.check_rules(cfg.rules, cfg.samples)[RULE_ID] == "ERROR"


@pytest.mark.parametrize("spelling", sorted(SCOPES))
def test_a_rule_that_skips_a_file_never_gives_a_clean_run(tmp_path: Path, spelling: str) -> None:
    repo = make_repo(tmp_path, {"tools/x.py": SOURCE})
    assert sast.run(repo, config(tmp_path, SCOPES[spelling]), TODAY) == 2
