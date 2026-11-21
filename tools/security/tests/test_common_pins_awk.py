# SPDX-License-Identifier: Apache-2.0
"""read_pins parses like fetch.sh's awk: lines end at "\\n" only, a blank or comment line is `[ \\t]*(#.*)?`, columns
are separated by blanks and tabs. Every other character (CR, NBSP, VT, FF, U+2028) is part of a field, so the line
fails."""

from pathlib import Path

import common
import pytest

SHA = "a1" * 32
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


@pytest.mark.parametrize("sep", ["\r", "\x0b", "\x0c", "\x85", "\u2028", "\u2029", "\x1c"])
def test_a_line_break_other_than_newline_does_not_start_a_new_line(tmp_path: Path, sep: str) -> None:
    """awk sees `# note<sep>pin` as one comment line, so the pin behind it does not exist for either reader."""
    lines = [f"# note{sep}{GOOD[0]}", *GOOD[1:]]
    path = write(tmp_path, "\n".join(lines) + "\n")
    with pytest.raises(common.SecurityError, match="needs a linux_arm64 and a linux_x64 pin"):
        common.read_pins(path)


def test_a_carriage_return_inside_a_comment_keeps_the_comment_one_line(tmp_path: Path) -> None:
    path = write(tmp_path, "# note\r still the comment\n" + "\n".join(GOOD) + "\n")
    assert len(common.read_pins(path)) == 4


def test_crlf_line_ends_are_refused(tmp_path: Path) -> None:
    path = write(tmp_path, "\r\n".join(GOOD) + "\r\n")
    with pytest.raises(common.SecurityError, match="pins.txt line 1: sha256 must be 64 lowercase hex digits"):
        common.read_pins(path)


@pytest.mark.parametrize("nbsp", ["\xa0", "\u2003", "\u3000"])
def test_a_non_ascii_space_is_not_a_column_separator(tmp_path: Path, nbsp: str) -> None:
    lines = [GOOD[0].replace(" ", nbsp, 1), *GOOD[1:]]
    with pytest.raises(common.SecurityError, match="pins.txt line 1: expected 5 columns"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


@pytest.mark.parametrize("junk", ["\x0b", "\x0c", "\r", "\xa0"])
def test_a_character_before_the_hash_makes_the_line_data_not_a_comment(tmp_path: Path, junk: str) -> None:
    lines = [f"{junk}# note", *GOOD]
    with pytest.raises(common.SecurityError, match="pins.txt line 1: expected 5 columns"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


@pytest.mark.parametrize("junk", ["\x0b", "\x0c", "\r", "\xa0"])
def test_a_character_alone_on_a_line_is_not_a_blank_line(tmp_path: Path, junk: str) -> None:
    lines = [GOOD[0], junk, *GOOD[1:]]
    with pytest.raises(common.SecurityError, match="pins.txt line 2: expected 5 columns"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


def test_a_vertical_tab_as_the_last_character_of_a_pin_is_refused(tmp_path: Path) -> None:
    lines = [GOOD[0] + "\x0b", *GOOD[1:]]
    with pytest.raises(common.SecurityError, match="pins.txt line 1: sha256 must be 64 lowercase hex digits"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))


def test_blanks_tabs_and_indented_comments_are_still_fine(tmp_path: Path) -> None:
    padded = GOOD[0].replace(" ", " \t ")
    lines = ["  \t ", " \t# indented comment", "#", f"\t{padded}  ", *GOOD[1:]]
    pins = common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))
    assert pins[("opengrep", "linux_arm64")].asset == "og_arm"


def test_a_file_without_a_final_newline_is_read(tmp_path: Path) -> None:
    assert len(common.read_pins(write(tmp_path, "\n".join(GOOD)))) == 4


def test_line_numbers_count_newlines_only(tmp_path: Path) -> None:
    lines = ["# a\x0bb", "# c", GOOD[0].replace("v1.2.3", "1.2.3")]
    with pytest.raises(common.SecurityError, match="pins.txt line 3: bad version 1.2.3"):
        common.read_pins(write(tmp_path, "\n".join(lines) + "\n"))
