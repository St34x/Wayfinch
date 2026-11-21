# SPDX-License-Identifier: Apache-2.0
"""``shown_path`` escaping, adversarially (T1.330 QA): every control code point on its own, an injective encoding (two
different paths never show the same text), the ``@`` / ``://`` mask taken on the raw text, very long and non-UTF-8
paths, and the same paths through the real CLI (``--config``, ``--hermes-home``, ``$HERMES_HOME``, ``$HOME``). The
bidi, format and space characters beyond the task text's list are escaped too (QA findings F1, F2 closed in round 1)."""

from __future__ import annotations

import itertools
import os
import re
import subprocess
import sys
import time
import unicodedata

import pytest

from glasses.admin_common import shown_path

from conftest import PLUGIN_ROOT

MASK = "<path not shown: it contains '@' or '://'>"
# Everything a terminal acts on: C0, DEL, C1, line / paragraph separators, the bidi controls of the task text.
ACTIVE = re.compile("[\x00-\x1f\x7f-\x9f\u2028\u2029\u200e\u200f\u202a-\u202e\u2066-\u2069\ud800-\udfff]")
ESCAPE = re.compile(r"\\(\\|x[0-9a-f]{2}|u[0-9a-f]{4}|U[0-9a-f]{8})")
SEVERAL_FORMAT_CHARS = ["\u00ad", "\u200b", "\u200c", "\u200d", "\u2060", "\u206a", "\u206f", "\ufeff", "\U000e0041"]


def decode(shown: str) -> str:
    """The inverse of the escaping; raises when *shown* is not a well-formed escaped text."""
    out, i = [], 0
    while i < len(shown):
        if shown[i] != "\\":
            out.append(shown[i])
            i += 1
            continue
        match = ESCAPE.match(shown, i)
        assert match, f"stray backslash at {i} in {shown!r}"
        token = match.group(1)
        out.append("\\" if token == "\\" else chr(int(token[1:], 16)))
        i = match.end()
    return "".join(out)


@pytest.mark.parametrize("code", [*range(0x20), 0x7F, *range(0x80, 0xA0)])
def test_each_c0_del_and_c1_code_point_is_shown_as_its_own_escape(code):
    assert shown_path(f"/a{chr(code)}b") == f"/a\\x{code:02x}b"


@pytest.mark.parametrize("code", [0x2028, 0x2029, 0x200E, 0x200F, *range(0x202A, 0x202F), *range(0x2066, 0x206A)])
def test_each_line_separator_and_listed_bidi_control_is_shown_as_a_u_escape(code):
    assert shown_path(f"/a{chr(code)}b") == f"/a\\u{code:04x}b"


@pytest.mark.parametrize("code", range(0xD800, 0xE000, 0x61))
def test_a_lone_surrogate_from_a_non_utf8_byte_is_shown_as_a_u_escape(code):
    assert shown_path(f"/a{chr(code)}b") == f"/a\\u{code:04x}b"


def test_every_code_point_leaves_no_terminal_active_character_behind():
    for code in range(0x110000):
        if chr(code) in "@:/":
            continue
        assert ACTIVE.search(shown_path(f"a{chr(code)}b")) is None, hex(code)


@pytest.mark.parametrize("char", SEVERAL_FORMAT_CHARS)  # U+061C: the exact-text test below
def test_a_bidi_mark_or_invisible_format_character_is_escaped(char):
    assert unicodedata.category(char) == "Cf"
    assert char not in shown_path(f"/a{char}b")


def test_the_arabic_letter_mark_bidi_control_is_escaped():
    assert shown_path("/a\u061cb") == "/a\\u061cb"


def test_a_character_above_the_basic_plane_is_shown_as_a_capital_u_escape_of_eight_digits():
    assert shown_path("/a\U000e0041b") == "/a\\U000e0041b"


def test_the_escaping_is_injective_two_paths_never_show_the_same_text():
    alphabet = ["a", "\\", "x", "u", "0", "A", "\n", "\x1b", "\u202e", "\udcff", "\x85", "f", "\U000e0041"]
    seen: dict[str, str] = {}
    for length in range(5):
        for chars in itertools.product(alphabet, repeat=length):
            path = "".join(chars)
            shown = shown_path(path)
            assert decode(shown) == path, (path, shown)
            assert seen.setdefault(shown, path) == path, (path, seen[shown], shown)


@pytest.mark.parametrize(
    ("typed", "shown"),
    [
        ("\\x0a", "\\\\x0a"),  # the text "\x0a" typed by the operator, not a newline
        ("\\\\x0a", "\\\\\\\\x0a"),
        ("\\u202e", "\\\\u202e"),
        ("\\udcff", "\\\\udcff"),
        ("\\", "\\\\"),
    ],
)
def test_a_path_that_looks_like_an_escape_is_shown_differently_from_the_character(typed, shown):
    assert shown_path(typed) == shown
    assert decode(shown) == typed


def test_a_newline_and_the_typed_text_backslash_x0a_show_differently():
    assert shown_path("\n") == "\\x0a"
    assert shown_path("\\x0a") == "\\\\x0a"
    assert shown_path("\n") != shown_path("\\x0a")


@pytest.mark.parametrize("raw", ["a:\n//b", "a:\x00//", "http:\u202e//x", "x:/\u2029/"])
def test_a_control_character_inside_an_url_separator_does_not_make_it_one(raw):
    shown = shown_path(raw)
    assert shown != MASK and "://" not in shown and ACTIVE.search(shown) is None


@pytest.mark.parametrize("raw", ["\x1b@", "a\n@b", "\u202e@", "\udcff://x", "/u:p@h\n/c", "a\\@"])
def test_a_masked_path_shows_nothing_of_itself(raw):
    assert shown_path(raw) == MASK


def test_a_very_long_path_is_escaped_in_linear_time():
    started = time.monotonic()
    shown = shown_path("\n" * 1_000_000 + "\\" * 1_000_000)
    assert shown == "\\x0a" * 1_000_000 + "\\\\" * 1_000_000
    assert time.monotonic() - started < 10


def _cli(argv, home, extra_env=None, timeout=60):
    env = {"PATH": "/usr/bin:/bin", "HOME": str(home), **(extra_env or {})}
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", *argv], cwd=PLUGIN_ROOT, env=env, capture_output=True, timeout=timeout
    )


def _lines(proc) -> list[str]:
    assert proc.stderr == b"" and b"Traceback" not in proc.stdout, (proc.stdout, proc.stderr)
    text = proc.stdout.decode("utf-8")  # strict: a raw surrogateescape byte would raise
    assert ACTIVE.search(text.replace("\n", "")) is None, text
    assert text.endswith("\n")
    return text.splitlines()


@pytest.mark.parametrize("name", ["HERMES_HOME", "HOME"])
def test_a_hostile_hermes_home_from_the_environment_is_one_escaped_line(tmp_path, name):
    hostile = f"{tmp_path}/h\nOK: forged\x1b[2K\u202e"
    env = {"HERMES_HOME": hostile} if name == "HERMES_HOME" else {}
    home = hostile if name == "HOME" else tmp_path
    proc = _cli(["list"], home, env)
    assert proc.returncode == 2
    suffix = "/config.yaml" if name == "HERMES_HOME" else "/.hermes/config.yaml"
    expected = f"error: {tmp_path}/h\\x0aOK: forged\\x1b[2K\\u202e{suffix}: cannot read (FileNotFoundError)"
    assert _lines(proc) == [expected]


def test_a_very_long_hostile_path_is_one_line_through_the_real_cli(tmp_path):
    proc = _cli(["config", "check", "--config", "/" + "\n" * 100_000], tmp_path)
    assert proc.returncode == 2
    (line,) = _lines(proc)
    assert line == "error: /" + "\\x0a" * 100_000 + ": cannot read (OSError)"  # ENAMETOOLONG


def test_a_directory_with_a_non_utf8_name_on_disk_is_named_with_surrogate_escapes(tmp_path):
    raw = os.fsencode(tmp_path) + b"/d\xff\xfe\x80\n"
    os.mkdir(raw)
    proc = _cli(["config", "check", "--config", raw], tmp_path)
    assert proc.returncode == 2
    assert _lines(proc) == [f"error: {tmp_path}/d\\udcff\\udcfe\\udc80\\x0a: not a regular file"]


def test_a_config_file_with_a_non_utf8_name_is_read_and_its_path_is_not_printed(tmp_path):
    raw = os.fsencode(tmp_path) + b"/c\xff.yaml"
    with open(raw, "w", encoding="utf-8") as handle:
        handle.write("gateway:\n  platforms:\n    glasses:\n      enabled: true\n")
    proc = _cli(["config", "check", "--config", raw], tmp_path)
    assert proc.returncode in (0, 1)
    assert not any("\\udc" in line or "\\x" in line for line in _lines(proc))


def test_a_hostile_path_with_an_at_sign_through_the_real_cli_is_masked_not_escaped(tmp_path):
    proc = _cli(["crl", "--config", f"{tmp_path}/k@h\n\x1b[2K"], tmp_path)
    assert proc.returncode == 2
    assert _lines(proc) == [f"error: {MASK}: cannot read (FileNotFoundError)"]


def test_the_arabic_letter_mark_in_a_config_flag_is_not_printed_raw(tmp_path):
    proc = _cli(["list", "--config", f"{tmp_path}/a\u061cb.yaml"], tmp_path)
    assert "\u061c".encode() not in proc.stdout
