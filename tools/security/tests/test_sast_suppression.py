# SPDX-License-Identifier: Apache-2.0
"""Real, pinned opengrep over throw-away git repositories: an inline `nosemgrep`/`nosem`/`noopengrep` comment never
hides a finding; the only suppression is a triage.toml entry."""

from datetime import date
from pathlib import Path

import pytest
import real_tools
import sast

from test_sast_real_binary_edges import config, make_repo

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

TODAY = date(2026, 10, 30)
RULE = "wayfinch.tls-verify-disabled"


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize(
    "comment",
    ["# nosemgrep", "# nosem", "# noopengrep", f"# nosemgrep: {RULE}", f"# nosem: {RULE}", "#nosemgrep"],
)
def test_an_inline_suppression_comment_does_not_hide_the_finding(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], comment: str
) -> None:
    text = f"import ssl\n\nctx = ssl.create_default_context()\nctx.check_hostname = False  {comment}\n"
    repo = make_repo(tmp_path, {"tools/x.py": text})
    assert sast.run(repo, config(tmp_path), TODAY) == 1
    out = capsys.readouterr().out
    assert f"FAIL ERROR {RULE} tools/x.py:4" in out
    assert "1 untriaged ERROR" in out
