# SPDX-License-Identifier: Apache-2.0
"""sca.run refuses a requirements file with a line break pip honours but the parser does not (T1.208e item 1, review
R1): pip splits with `str.splitlines()`, so a pin after U+2028, U+0085, VT or FF inside a comment or a marker is
installed by pip while the scanner and `parse_pins` both read it as part of the comment."""

from pathlib import Path

import pytest
from sca_world import World

HIDDEN = "requests==2.0"  # a pin the stub scanner does not list: it is hidden from the set check by the break
HEAD = ["pyyaml==5.3.1", "urllib3==1.25.8"]


def file_of(last: str) -> str:
    return "\n".join([*HEAD, last]) + "\n"


@pytest.mark.parametrize(
    ("last", "code"),
    [
        (f"idna==3.7  # note\u2028{HIDDEN}", "U+2028"),  # R1 H1: a comment
        (f'idna==3.7 ; python_version >= "3"\u2028{HIDDEN}', "U+2028"),  # H2: a marker
        (f"idna==3.7  # note\x0c{HIDDEN}", "U+000C"),  # H3: form feed
        (f"idna==3.7  # note\x0b{HIDDEN}", "U+000B"),  # H4: vertical tab
        (f'idna==3.7 ; python_version >= "3"\x85{HIDDEN}', "U+0085"),  # H5: NEL in a marker
        (f"idna==3.7  # note\r{HIDDEN}", "U+000D"),  # a lone CR
        (f"idna==3.7  # note\u2029{HIDDEN}", "U+2029"),
        (f"idna==3.7  # note\x1c{HIDDEN}", "U+001C"),
        (f"idna==3.7  # note\x1d{HIDDEN}", "U+001D"),
        (f"idna==3.7  # note\x1e{HIDDEN}", "U+001E"),
        ("idna==3.7\x0c", "U+000C"),  # no hidden pin behind it: the break itself is refused
    ],
)
def test_a_line_break_pip_honours_and_the_parser_does_not_is_exit_2_with_file_and_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], last: str, code: str
) -> None:
    world = World(tmp_path, {"requirements.txt": file_of(last)})
    assert world.run(world.config()) == 2
    err = capsys.readouterr().err
    assert "requirements.txt:3" in err and code in err
    assert not world.marker.exists()


def test_the_line_number_counts_newlines_before_the_break(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    text = "# one\n\n" + file_of("idna==3.7  # n\u2028" + HIDDEN)
    world = World(tmp_path, {"requirements.txt": text})
    assert world.run(world.config()) == 2
    assert "requirements.txt:5" in capsys.readouterr().err


@pytest.mark.parametrize(
    "text",
    [
        "pyyaml==5.3.1\r\nurllib3==1.25.8\r\nidna==3.7  # note\r\n",  # CRLF: pip's own pair
        "pyyaml==5.3.1\nurllib3==1.25.8\nidna==3.7",  # no final newline
        "pyyaml==5.3.1\r\n\r\nurllib3==1.25.8\n idna==3.7\r\n",  # mixed LF and CRLF
    ],
)
def test_crlf_and_lf_files_are_still_scanned_and_exit_0(tmp_path: Path, text: str) -> None:
    world = World(tmp_path, {"requirements.txt": text})
    assert world.run(world.config()) == 0
    assert world.marker.exists()
