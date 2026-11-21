# SPDX-License-Identifier: Apache-2.0
"""T1.331 part A: argparse's own error text (``unrecognized arguments: <argv joined raw>``) goes through the one
escaper of ``shown_path``. One subprocess row per leaf subcommand read off ``build_parser()`` (not a hand list), with
an extra positional argument that holds a terminal-control sequence, a forged line or non-UTF-8 bytes; a token with
``@`` or ``://`` is masked; ``invalid choice``, a missing argument and ``--help`` behave as before."""

from __future__ import annotations

import argparse
import os
import subprocess
import sys

import pytest

from glasses import admin
from glasses.admin_common import SafeArgumentParser

from conftest import PLUGIN_ROOT

OSC52 = "\x1b]52;c;U0VDUkVU\x07"
PAYLOADS = {
    "osc52": (OSC52, "\\x1b]52;c;U0VDUkVU\\x07"),
    "forged-line": ("a\nOK: config check: OK (0 error(s), 0 warning(s))", "a\\x0aOK: config check"),
    "non-utf8": (os.fsdecode(b"\xff\xfe\x80"), "\\udcff\\udcfe\\udc80"),
}


def leaf_argvs() -> dict[str, list[str]]:
    """Every leaf subcommand of ``build_parser()`` with a valid argv (a placeholder for each required argument)."""
    found: dict[str, list[str]] = {}

    def walk(parser: argparse.ArgumentParser, argv: list[str]) -> None:
        subs = [a for a in parser._actions if isinstance(a, argparse._SubParsersAction)]
        for action in subs:
            for name, sub in action.choices.items():
                walk(sub, [*argv, name])
        if not subs:
            required = [a for a in parser._actions if a.required]
            found[" ".join(argv)] = [*argv, *(a.option_strings[0] for a in required if a.option_strings)] + [
                "x" for a in parser._actions if not a.option_strings and a.required
            ]

    walk(admin.build_parser(), [])
    return found


LEAVES = leaf_argvs()


def run(argv: list[str]) -> subprocess.CompletedProcess[bytes]:
    env = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "HERMES_HOME": "/nonexistent/hh"}
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", *argv],
        cwd=PLUGIN_ROOT,
        env=env,
        capture_output=True,
        timeout=60,
        check=False,
    )


def test_every_subcommand_is_covered_and_reaches_the_unrecognized_arguments_error():
    assert {"config check", "crl", "revoke", "list"} <= set(LEAVES)
    for name, argv in LEAVES.items():
        proc = run([*argv, "extra"])
        assert proc.returncode == 2, name
        assert b"unrecognized arguments: extra" in proc.stderr, name


@pytest.mark.parametrize("kind", PAYLOADS)
@pytest.mark.parametrize("leaf", LEAVES)
def test_an_extra_argument_is_echoed_escaped_in_one_error_line(leaf, kind):
    payload, shown = PAYLOADS[kind]
    base = run([*LEAVES[leaf], "extra"])
    proc = run([*LEAVES[leaf], payload])
    assert proc.returncode == 2
    assert b"Traceback" not in proc.stderr
    text = proc.stderr.decode("utf-8")  # strict: the escaper leaves ASCII only for these payloads
    assert all(ch.isprintable() or ch == "\n" for ch in text), repr(text)
    assert text.count("\n") == base.stderr.count(b"\n")
    assert f"glasses-admin: error: unrecognized arguments: {shown}" in text
    assert proc.stdout == b""


@pytest.mark.parametrize("token", ["user:secret@host", "https://TOKEN123", "x/https://TOKEN123/y"])
def test_a_token_with_at_or_url_marker_is_not_printed(token):
    proc = run([*LEAVES["config check"], token, "other"])
    assert proc.returncode == 2
    assert b"secret" not in proc.stderr
    assert b"TOKEN123" not in proc.stderr
    assert b"unrecognized arguments: <path not shown" in proc.stderr
    assert b"other" in proc.stderr  # only the sensitive token is masked


def every_parser() -> list[argparse.ArgumentParser]:
    """The root parser and every sub-parser below it, read off ``build_parser()``."""
    found: list[argparse.ArgumentParser] = []

    def walk(parser: argparse.ArgumentParser) -> None:
        found.append(parser)
        for action in parser._actions:
            if isinstance(action, argparse._SubParsersAction):
                for sub in action.choices.values():
                    walk(sub)

    walk(admin.build_parser())
    return found


def test_every_parser_of_the_tree_is_a_safe_argument_parser():
    parsers = every_parser()
    assert len(parsers) >= 6  # root, config, config check, crl, revoke, list
    assert [p.prog for p in parsers if not isinstance(p, SafeArgumentParser)] == []


@pytest.mark.parametrize("leaf", LEAVES)
def test_a_sub_parser_error_with_a_control_sequence_is_escaped(leaf):
    """``--h=<payload>`` is an error of the sub-parser itself (an abbreviation of ``--help`` or ``--hermes-home``
    with an argument it cannot take), not of the root parser: it only reads escaped if the sub-parser class is the safe
    one."""
    proc = run([*LEAVES[leaf], "--h=" + OSC52])
    assert proc.returncode == 2
    assert b"Traceback" not in proc.stderr
    text = proc.stderr.decode("utf-8")
    assert "\x1b" not in text
    assert "\x07" not in text
    assert all(ch.isprintable() or ch == "\n" for ch in text), repr(text)
    assert text.startswith(f"usage: glasses-admin {leaf}")


def test_invalid_choice_missing_argument_and_help_are_unchanged():
    bad = run(["bogus"])
    assert bad.returncode == 2
    assert b"error: argument command: invalid choice: 'bogus'" in bad.stderr
    assert bad.stderr.startswith(b"usage: glasses-admin ")
    missing = run(["revoke"])
    assert missing.returncode == 2
    assert b"the following arguments are required: DEVICE_ID" in missing.stderr
    helped = run(["config", "check", "--help"])
    assert helped.returncode == 0
    assert helped.stdout.startswith(b"usage: glasses-admin config check ")
    assert helped.stderr == b""
