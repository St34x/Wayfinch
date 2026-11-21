# SPDX-License-Identifier: Apache-2.0
"""A rule with several alternatives must have a sample line for each: the sample tests only prove that the rule fires
somewhere in the file, so a dead alternative would go unnoticed."""

import json
import tempfile
from pathlib import Path

import common
import pytest
import real_tools
import sast

from test_sast_samples import canonical

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

SAMPLES = sast.HERE / "tests" / "rule-samples"


def hit_lines(sample: Path) -> list[int]:
    with tempfile.TemporaryDirectory(prefix="sast-alt-") as tmp, common.verified_copy("opengrep") as binary:
        target = Path(tmp) / "sample.py"
        target.write_text(sample.read_text(encoding="utf-8"), encoding="utf-8")
        argv = sast.build_argv(binary, canonical(Path(tmp)), [str(target)])
        done = common.run_tool(argv, sast.scan_env(Path(tmp)), 120)
    assert done.returncode == 0, done.stderr
    return sorted(item["start"]["line"] for item in json.loads(done.stdout)["results"])


@pytest.mark.usefixtures("real_opengrep")
def test_the_tls_sample_fires_once_per_alternative_of_the_rule() -> None:
    alternatives = 4  # ssl=False, verify_ssl=False, check_hostname = False, verify_mode = CERT_NONE
    lines = hit_lines(SAMPLES / "wayfinch.tls-verify-disabled.pos.py.txt")
    assert len(set(lines)) >= alternatives, lines
