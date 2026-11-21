# SPDX-License-Identifier: Apache-2.0
"""The commented example in the header of triage.toml must itself satisfy the rules it documents."""

import re
from pathlib import Path

import common

TRIAGE_TOML = Path(common.__file__).with_name("triage.toml")


def test_the_header_example_reason_is_long_enough() -> None:
    lines = [line for line in TRIAGE_TOML.read_text(encoding="utf-8").splitlines() if line.startswith("# reason")]
    assert len(lines) == 1
    match = re.search(r'= "([^"]*)"', lines[0])
    assert match is not None
    assert common.REASON_MIN <= len(match.group(1)) <= common.REASON_MAX
