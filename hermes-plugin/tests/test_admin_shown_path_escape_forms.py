# SPDX-License-Identifier: Apache-2.0
"""The escape forms of ``shown_path`` / ``escape_code_point`` / ``escape_name`` (T1.330 QA): the digit
count of each form at its range edges, one escape rule for paths and device names (the backslash alone differs), the
device-name output of the previous rules unchanged, an injective encoding over the new characters (non-ASCII space,
zero-width, astral), the ``@`` / ``://`` mask unable to be forged or hidden by an escape, and the real CLI printing a
space, a zero-width and a tag character as escapes on one line."""

from __future__ import annotations

import itertools
import re
import subprocess
import sys

import pytest

from glasses.admin_common import escape_code_point, shown_path
from glasses.admin_list import escape_name

from conftest import PLUGIN_ROOT

MASK = "<path not shown: it contains '@' or '://'>"
FORM = re.compile(r"\\(x[0-9a-f]{2}|u[0-9a-f]{4}|U[0-9a-f]{8})")


@pytest.mark.parametrize(
    ("code", "escaped"),
    [
        (0x00, "\\x00"),
        (0x0F, "\\x0f"),
        (0xFF, "\\xff"),
        (0x100, "\\u0100"),
        (0xFFF, "\\u0fff"),
        (0xFFFF, "\\uffff"),
        (0x10000, "\\U00010000"),
        (0xE0041, "\\U000e0041"),
        (0x10FFFF, "\\U0010ffff"),
        (0xD800, "\\ud800"),
        (0xDCFF, "\\udcff"),
    ],
)
def test_an_escape_has_the_digit_count_of_its_range_in_lower_case_hex(code, escaped):
    assert escape_code_point(chr(code)) == escaped


def test_every_escape_is_one_well_formed_token_that_holds_no_at_colon_or_slash():
    for code in range(0x110000):
        escaped = escape_code_point(chr(code))
        assert FORM.fullmatch(escaped), hex(code)
        assert int(escaped[2:], 16) == code, hex(code)
        assert len(escaped) == (4 if code <= 0xFF else 6 if code <= 0xFFFF else 10), hex(code)


def test_a_path_and_a_device_name_escape_every_character_alike_except_the_backslash():
    for code in range(0x110000):
        char = chr(code)
        if char in "\\@":  # the backslash is doubled in a path; an '@' path is masked whole
            continue
        assert shown_path(char) == escape_name(char), hex(code)
    assert escape_name("\\") == "\\x5c"
    assert shown_path("\\") == "\\\\"


def _escape_name_before_round_one(name: str) -> str:
    """The device-name escaper before T1.330 (the earlier rules), copied here as the reference."""
    parts = []
    for char in name:
        code = ord(char)
        if char != "\\" and char.isprintable():
            parts.append(char)
        elif code <= 0xFF:
            parts.append(f"\\x{code:02x}")
        elif code <= 0xFFFF:
            parts.append(f"\\u{code:04x}")
        else:
            parts.append(f"\\U{code:08x}")
    return "".join(parts)


def test_a_device_name_is_escaped_as_before_for_every_code_point():
    for code in range(0x110000):
        char = chr(code)
        assert escape_name(char) == _escape_name_before_round_one(char), hex(code)


@pytest.mark.parametrize(
    "name",
    [
        "",
        "phone",
        "Anna's glasses 2",
        "Büro-Brille 日本語 😀",
        "a b",
        "tab\there",
        "back\\slash",
        "a\u00a0b\u200bc\u202ed\u061ce",
        "x\x1b[2Ky\n",
        "lone\udcff",
        "\U000e0041tag",
    ],
)
def test_a_device_name_sample_is_escaped_as_before(name):
    assert escape_name(name) == _escape_name_before_round_one(name)


def _decode(shown: str) -> str:
    out, i = [], 0
    while i < len(shown):
        if shown[i] != "\\":
            out.append(shown[i])
            i += 1
            continue
        if shown.startswith("\\\\", i):
            out.append("\\")
            i += 2
            continue
        match = FORM.match(shown, i)
        assert match, (shown, i)
        out.append(chr(int(match.group(1)[1:], 16)))
        i = match.end()
    return "".join(out)


def test_the_escaping_is_injective_over_the_space_zero_width_and_astral_characters():
    alphabet = ["\\", "x", "u", "U", "0", "e", "a", "\u00a0", "\u200b", "\ue004", "\U000e0041", "\U0010ffff", "\udc80"]
    seen: dict[str, str] = {}
    for length in range(5):
        for chars in itertools.product(alphabet, repeat=length):
            path = "".join(chars)
            shown = shown_path(path)
            assert _decode(shown) == path, (path, shown)
            assert seen.setdefault(shown, path) == path, (path, seen[shown], shown)


def test_a_five_digit_astral_look_alike_is_not_the_astral_escape():
    # '\ue004' then '1' versus U+E0041: a short \u form would print both as \ue0041
    assert shown_path("\ue0041") == "\\ue0041"
    assert shown_path("\U000e0041") == "\\U000e0041"
    assert shown_path("\ue0041") != shown_path("\U000e0041")


@pytest.mark.parametrize("typed", ["\\x40", "\\u0040", "\\x3a\\x2f\\x2f", "\\U00000040", "\\\\x40"])
def test_typed_escape_text_for_an_at_sign_or_url_separator_is_not_masked_and_stays_distinct(typed):
    shown = shown_path(typed)
    assert shown != MASK
    assert shown == typed.replace("\\", "\\\\")
    assert "@" not in shown and "://" not in shown


def test_a_control_character_between_the_colon_and_the_slashes_is_escaped_and_never_forms_a_url():
    for code in range(0x110000):
        char = chr(code)
        if char.isprintable():
            continue
        shown = shown_path(f"https:{char}//host")
        assert shown == f"https:{escape_code_point(char)}//host", hex(code)
        assert "://" not in shown and "@" not in shown, hex(code)


def test_a_mask_target_is_found_on_the_raw_text_whatever_unprintable_character_sits_beside_it():
    for code in range(0x110000):
        char = chr(code)
        if char.isprintable():
            continue
        assert shown_path(f"{char}@") == MASK, hex(code)
        assert shown_path(f"a{char}://b") == MASK, hex(code)


def test_the_mask_text_is_not_what_any_escaped_path_can_show():
    assert "@" in MASK
    for code in range(0x110000):
        assert "@" not in escape_code_point(chr(code)), hex(code)


def _cli(argv: list[str], home) -> subprocess.CompletedProcess[bytes]:
    env = {"PATH": "/usr/bin:/bin", "HOME": str(home)}
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", *argv], cwd=PLUGIN_ROOT, env=env, capture_output=True, timeout=60
    )


def test_the_real_cli_shows_a_non_ascii_space_a_zero_width_and_a_tag_character_as_escapes(tmp_path):
    proc = _cli(["list", "--config", f"{tmp_path}/a\u00a0b\u200bc\U000e0041.yaml"], tmp_path)
    assert proc.returncode == 2
    assert proc.stderr == b""
    assert proc.stdout.decode("utf-8") == (
        f"error: {tmp_path}/a\\xa0b\\u200bc\\U000e0041.yaml: cannot read (FileNotFoundError)\n"
    )


def test_the_real_cli_tells_two_look_alike_config_paths_apart(tmp_path):
    plain = _cli(["crl", "--config", f"{tmp_path}/config.yaml"], tmp_path).stdout
    zero_width = _cli(["crl", "--config", f"{tmp_path}/config\u200b.yaml"], tmp_path).stdout
    assert plain != zero_width
    assert b"\\u200b" in zero_width
    assert "\u200b".encode() not in zero_width


def test_the_real_cli_prints_a_printable_non_ascii_path_unchanged(tmp_path):
    proc = _cli(["list", "--config", f"{tmp_path}/é日本😀.yaml"], tmp_path)
    assert proc.stdout.decode("utf-8") == f"error: {tmp_path}/é日本😀.yaml: cannot read (FileNotFoundError)\n"
