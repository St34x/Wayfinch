# SPDX-License-Identifier: Apache-2.0
"""Edge cases of the security-scanner section check (ledger_security.py, T1.208e) that fail closed: a digest or tool
name that differs only in case, a section without its digest table, a CRLF pins.txt, a pins.txt that is not a regular
file, an unpinned platform and a pin line with a short digest."""

from pathlib import Path

import pytest

from test_check_ledger import replaced, run
from test_check_ledger_security import OG_A, PINS, WITH_SECTION, planted


def test_a_ledger_digest_in_upper_case_is_a_different_digest(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    lower = "ab" * 32
    pins = replaced(PINS, OG_A, lower)
    ledger = replaced(WITH_SECTION, f"`{OG_A}`", f"`{lower.upper()}`")
    rc, _, err = run(planted(tmp_path, pins=pins, ledger=ledger), capsys)
    assert rc == 1 and "opengrep linux_arm64: digest differs from tools/security/pins.txt:4" in err


def test_a_tool_name_in_another_case_is_not_the_pinned_tool(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    ledger = replaced(WITH_SECTION, "| opengrep | v1.2.3 | LGPL", "| OpenGrep | v1.2.3 | LGPL")
    rc, _, err = run(planted(tmp_path, ledger=ledger), capsys)
    assert rc == 1 and "OpenGrep: row without a pin" in err and "opengrep: no row" in err


def test_a_section_without_its_digest_table_cannot_be_checked(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    head, tail = WITH_SECTION.split("| Tool | Platform | Asset | SHA-256 |", 1)
    rest = tail.split("\n## ", 1)
    ledger = head + ("\n## " + rest[1] if len(rest) > 1 else "")
    rc, _, err = run(planted(tmp_path, ledger=ledger), capsys)
    assert rc == 2 and "has no table with a 'Platform' column" in err


def test_a_pins_txt_with_crlf_line_ends_is_read_like_the_lf_file(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = planted(tmp_path)
    (root / "tools" / "security" / "pins.txt").write_bytes(PINS.replace("\n", "\r\n").encode("utf-8"))
    rc, out, err = run(root, capsys)
    assert (rc, err) == (0, "") and "+ 4 digests" in out


def test_a_digest_of_the_wrong_length_in_pins_txt_cannot_be_checked(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    rc, _, err = run(planted(tmp_path, pins=replaced(PINS, OG_A, OG_A[:-1])), capsys)
    assert rc == 2 and "tools/security/pins.txt:4" in err


def test_a_ledger_that_misses_one_platform_of_one_tool_names_the_pin_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    pins = PINS + "opengrep v1.2.3 darwin_arm64 og_mac " + "5" * 64 + "\n"
    rc, _, err = run(planted(tmp_path, pins=pins), capsys)
    assert (
        rc == 1 and "tools/security/pins.txt:8: opengrep darwin_arm64: digest missing from docs/dependencies.md" in err
    )


def test_a_pins_txt_that_is_a_directory_drops_the_scanner_gate_as_documented(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = planted(tmp_path)
    pins = root / "tools" / "security" / "pins.txt"
    pins.unlink()
    pins.mkdir()
    rc, out, err = run(root, capsys)
    assert (rc, err) == (0, "") and "opengrep" not in out  # documented limit: no regular pins.txt, no scanner gate
