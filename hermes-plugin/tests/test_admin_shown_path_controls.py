# SPDX-License-Identifier: Apache-2.0
"""A path in a ``glasses-admin`` message never carries a control character (T1.330): ``shown_path`` doubles a backslash
and escapes every character ``str.isprintable`` refuses (C0, DEL, C1, U+2028/U+2029, U+061C and the other bidi controls,
format characters, non-ASCII spaces, tag characters, lone surrogates) as ``\\xNN`` / ``\\uNNNN`` / ``\\UNNNNNNNN``; the
``@`` / ``://`` mask comes first and is unchanged. The real CLI is run as a subprocess for every subcommand that
declares ``--config`` (read off ``build_parser()``): a hostile path cannot forge, hide or repaint an output line."""

from __future__ import annotations

import os
import re
import subprocess
import sys

import pytest

from glasses.admin_common import shown_path

from conftest import PLUGIN_ROOT, leaf_commands_with_a_config_flag

MASK = "<path not shown: it contains '@' or '://'>"
DEVICE_ID = "0123456789abcdef"
POSITIONALS = {"revoke": [DEVICE_ID]}  # the one required positional of a leaf command
FORGED = "x\nOK: forged line\x1b[2K\rmore"
FORGED_SHOWN = "x\\x0aOK: forged line\\x1b[2K\\x0dmore"
# Raw bytes a terminal acts on, in UTF-8: C0 except the line feed that ends a line, DEL, C1 and U+00A0 / U+00AD,
# U+061C, U+2000-U+200F, U+2028-U+202F, U+2060-U+206F, U+FEFF, U+3000, tag characters (U+E0000-U+E007F).
RAW_CONTROL = re.compile(
    rb"[\x00-\x09\x0b-\x1f\x7f]|\xc2[\x80-\xa0\xad]|\xd8\x9c|\xe2\x80[\x80-\x8f\xa8-\xaf]|\xe2\x81[\xa0-\xaf]"
    rb"|\xef\xbb\xbf|\xe3\x80\x80|\xf3\xa0[\x80-\x81]"
)


@pytest.mark.parametrize(
    ("raw", "shown"),
    [
        ("a\nb", "a\\x0ab"),
        ("a\rb", "a\\x0db"),
        ("a\tb", "a\\x09b"),
        ("a\x00b", "a\\x00b"),
        ("a\x1b[2Kb", "a\\x1b[2Kb"),
        ("a\x7fb", "a\\x7fb"),
        ("a\x85b", "a\\x85b"),
        ("a\x9bb", "a\\x9bb"),
        ("a\u2028b", "a\\u2028b"),
        ("a\u2029b", "a\\u2029b"),
        ("a\u202eb", "a\\u202eb"),
        ("a\u200fb", "a\\u200fb"),
        ("a\u2066b\u2069", "a\\u2066b\\u2069"),
        ("a\udcffb", "a\\udcffb"),
        ("a\u061cb", "a\\u061cb"),
        ("a\u200bb", "a\\u200bb"),
        ("a\u00a0b", "a\\xa0b"),
        ("a\u3000b", "a\\u3000b"),
        ("a\ufeffb", "a\\ufeffb"),
        ("a\U000e0041b", "a\\U000e0041b"),
        ("a\U0010ffffb", "a\\U0010ffffb"),
        ("a\\b", "a\\\\b"),
        ("a\\n", "a\\\\n"),
        ("a\n\\x0a", "a\\x0a\\\\x0a"),
    ],
)
def test_shown_path_escapes_each_unsafe_character(raw, shown):
    assert shown_path(raw) == shown


@pytest.mark.parametrize(
    "plain",
    [
        "/home/user/my dir/config.yaml",
        "/srv/é/ü/日本/c.yaml",
        "rel/x y",
        "",
        "/a\U0001f600b",
        "/\u00a1\u00ae\u2027\u2030",
    ],
)
def test_shown_path_leaves_a_plain_path_unchanged(plain):
    assert shown_path(plain) == plain


def _spelled(code: int) -> str:
    """The escape of *code* written out here, not taken from the module."""
    return f"\\x{code:02x}" if code <= 0xFF else f"\\u{code:04x}" if code <= 0xFFFF else f"\\U{code:08x}"


# Every range the task lists, spelled here (not imported), so a range cut short in the module is caught.
LISTED = [
    *range(0x00, 0x20),
    *range(0x7F, 0xA0),
    *range(0x2028, 0x202A),
    0x061C,
    *range(0x200E, 0x2010),
    *range(0x202A, 0x202F),
    *range(0x2066, 0x206A),
    *range(0xD800, 0xE000),
]


def test_shown_path_escapes_every_code_point_of_each_listed_range():
    for code in LISTED:
        assert shown_path(f"a{chr(code)}b") == f"a{_spelled(code)}b", hex(code)


@pytest.mark.parametrize("code", [0x20, 0x7E, 0xA1, 0xAE, 0x2027, 0x2030, 0x20AC, 0x1F600, 0x10000])
def test_shown_path_leaves_the_printable_neighbours_of_each_range_alone(code):
    assert shown_path(f"a{chr(code)}b") == f"a{chr(code)}b"


@pytest.mark.parametrize("code", [0xA0, 0xAD, 0x200B, 0x200D, 0x2060, 0x2065, 0x206A, 0x3000, 0xFEFF, 0xE000, 0xE0001])
def test_shown_path_escapes_the_space_format_and_unassigned_characters_next_to_a_range(code):
    assert shown_path(f"a{chr(code)}b") == f"a{_spelled(code)}b"


def test_shown_path_escapes_exactly_the_unprintable_characters_and_the_backslash():
    for code in range(0x110000):
        char = chr(code)
        if char == "@":
            continue  # a path with '@' is masked whole
        expected = "\\\\" if char == "\\" else char if char.isprintable() else _spelled(code)
        assert shown_path(f"a{char}b") == f"a{expected}b", hex(code)


@pytest.mark.parametrize("raw", ["/u:k@h/x\n", "scheme://KEY\x1b", "a@b\udcff", "\n://"])
def test_shown_path_masks_an_at_or_url_path_before_escaping(raw):
    assert shown_path(raw) == MASK


def test_shown_path_takes_a_path_object_and_survives_a_print():
    from pathlib import Path

    text = shown_path(Path("/var/x/a\udcff\n"))
    assert text == "/var/x/a\\udcff\\x0a"
    text.encode("utf-8")  # a lone surrogate would raise here, as it does at print time


def _argv(command: str) -> list[str]:
    return [*command.split(), *POSITIONALS.get(command, [])]


def _cli(argv: list[str | bytes], home) -> subprocess.CompletedProcess[bytes]:
    """``python -m glasses.admin ARGV`` with the real ``os.environ`` wiring, bytes out, a hard timeout."""
    env = {"PATH": "/usr/bin:/bin", "HOME": str(home)}
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", *argv], cwd=PLUGIN_ROOT, env=env, capture_output=True, timeout=60
    )


def _clean(proc: subprocess.CompletedProcess[bytes], lines: int) -> list[str]:
    out = proc.stdout + proc.stderr
    assert RAW_CONTROL.search(out) is None, out
    text = proc.stdout.decode("utf-8")  # strictly: a raw surrogateescape byte would raise
    assert b"Traceback" not in out and proc.stderr == b"", proc.stderr
    assert text.count("\n") == lines and text.endswith("\n"), text
    return text.splitlines()


@pytest.mark.parametrize("command", sorted(leaf_commands_with_a_config_flag()))
@pytest.mark.parametrize("flag", ["--config", "--hermes-home"])
def test_a_hostile_path_flag_shows_as_escapes_on_one_line(tmp_path, command, flag):
    value = f"{tmp_path}/{FORGED}"
    proc = _cli([*_argv(command), flag, value], tmp_path)
    assert proc.returncode == 2
    where = f"{tmp_path}/{FORGED_SHOWN}" + ("/config.yaml" if flag == "--hermes-home" else "")
    assert _clean(proc, 1) == [f"error: {where}: cannot read (FileNotFoundError)"]


@pytest.mark.parametrize("command", sorted(leaf_commands_with_a_config_flag()))
def test_a_hostile_directory_named_as_config_is_one_not_a_regular_file_line(tmp_path, command):
    (tmp_path / FORGED).mkdir()
    proc = _cli([*_argv(command), "--config", f"{tmp_path}/{FORGED}"], tmp_path)
    assert proc.returncode == 2
    assert _clean(proc, 1) == [f"error: {tmp_path}/{FORGED_SHOWN}: not a regular file"]


@pytest.mark.parametrize("command", sorted(leaf_commands_with_a_config_flag()))
def test_a_non_utf8_path_shows_as_a_surrogate_escape_not_a_print_error(tmp_path, command):
    value = os.fsencode(str(tmp_path)) + b"/bad\xff\xfe\x80"
    proc = _cli([*_argv(command), "--config", value], tmp_path)
    assert proc.returncode == 2
    assert _clean(proc, 1) == [f"error: {tmp_path}/bad\\udcff\\udcfe\\udc80: cannot read (FileNotFoundError)"]


def test_a_backslash_typed_by_the_operator_cannot_forge_an_escape(tmp_path):
    proc = _cli(["list", "--config", f"{tmp_path}/a\\x0aOK"], tmp_path)
    assert _clean(proc, 1) == [f"error: {tmp_path}/a\\\\x0aOK: cannot read (FileNotFoundError)"]


def test_a_hostile_config_flag_with_live_is_escaped_in_the_home_mismatch_line(tmp_path):
    home = tmp_path / "home"
    home.mkdir()
    proc = _cli(["config", "check", "--live", "--hermes-home", str(home), "--config", f"{tmp_path}/{FORGED}"], tmp_path)
    assert proc.returncode == 2
    lines = _clean(proc, 1)
    assert FORGED_SHOWN in lines[0] and lines[0].startswith("error: --live reads the Hermes install"), lines


def test_every_subcommand_with_a_config_flag_is_run_by_these_tests():
    assert leaf_commands_with_a_config_flag() == {"config check", "crl", "revoke", "list"}
