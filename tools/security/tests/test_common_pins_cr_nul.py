# SPDX-License-Identifier: Apache-2.0
"""read_pins on a CR-only file and on NUL bytes. Both agree with fetch.sh's awk (mawk 1.3.4 checked by hand): a CR is
no line end and no column separator, a NUL inside a data field spoils the field, a NUL inside a comment is comment."""

from pathlib import Path

import common
import pytest

SHA = "b2" * 32
GOOD = [
    f"opengrep v1.2.3 linux_arm64 og_arm {SHA}",
    f"opengrep v1.2.3 linux_x64 og_x86 {SHA}",
    f"osv-scanner v2.0.0 linux_arm64 osv_arm {SHA}",
    f"osv-scanner v2.0.0 linux_x64 osv_x86 {SHA}",
]


def write(tmp_path: Path, text: str) -> Path:
    path = tmp_path / "pins.txt"
    path.write_bytes(text.encode("utf-8"))
    return path


def test_a_file_whose_lines_end_in_cr_only_is_one_data_line_and_refused(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="pins.txt line 1: expected 5 columns"):
        common.read_pins(write(tmp_path, "\r".join(GOOD) + "\r"))


def test_a_cr_only_file_that_starts_with_a_comment_hides_every_pin(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="needs a linux_arm64 and a linux_x64 pin"):
        common.read_pins(write(tmp_path, "\r".join(["# all one comment", *GOOD]) + "\r"))


@pytest.mark.parametrize("field", [2, 3, 4])
def test_a_nul_byte_inside_a_pin_field_is_refused(tmp_path: Path, field: int) -> None:
    columns = GOOD[0].split()
    columns[field] = columns[field][:2] + "\x00" + columns[field][2:]
    lines = [" ".join(columns), *GOOD[1:]]
    with pytest.raises(common.SecurityError, match="pins.txt line 1: "):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


def test_a_nul_byte_inside_the_digest_is_refused(tmp_path: Path) -> None:
    lines = [GOOD[0][:-2] + "\x00" + GOOD[0][-1], *GOOD[1:]]
    with pytest.raises(common.SecurityError, match="pins.txt line 1: sha256 must be 64 lowercase hex digits"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


def test_a_nul_byte_alone_on_a_line_is_not_a_blank_line(tmp_path: Path) -> None:
    lines = [GOOD[0], "\x00", *GOOD[1:]]
    with pytest.raises(common.SecurityError, match="pins.txt line 2: expected 5 columns"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


def test_a_nul_byte_inside_a_comment_stays_a_comment(tmp_path: Path) -> None:
    lines = ["# note\x00 more note", *GOOD]
    assert len(common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))) == 4


def test_a_nul_byte_before_the_hash_makes_the_line_data(tmp_path: Path) -> None:
    lines = ["\x00# note", *GOOD]
    with pytest.raises(common.SecurityError, match="pins.txt line 1: expected 5 columns"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))
