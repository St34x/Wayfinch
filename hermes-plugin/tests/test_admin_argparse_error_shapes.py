# SPDX-License-Identifier: Apache-2.0
"""T1.331 QA, parts A and C: every shape of argparse error that can carry user text (unknown option, explicit argument
of a flag, ambiguous abbreviation, invalid choice, unknown positional) holds no raw control byte for a hostile
payload, the error has as many lines as the same error with a harmless payload, and a stream that cannot encode a
letter (``PYTHONIOENCODING=ascii:strict`` makes *stderr* strict too) prints ``\\xNN`` instead of a traceback."""

from __future__ import annotations

import subprocess
import sys

import pytest

from conftest import PLUGIN_ROOT

PAYLOADS = {
    "esc-csi": "\x1b[2J\x1b[H",
    "osc52-bel": "\x1b]52;c;U0VDUkVU\x07",
    "osc52-st": "\x1b]52;c;U0VDUkVU\x1b\\",
    "newline-forged-line": "a\nerror: forged",
    "carriage-return": "a\rOK",
    "bidi": "a\u202eb\u2066c\u2069",
    "c1-and-nel": "a\x85\x9b2J\x90q\x9c",
    "lone-surrogate": "a\udcffb\udc80",
    "line-separator": "a\u2028b\u2029c",
    "space-inside": "x y\x1b[2Jz w",
}
SHAPES = {
    "unknown-option": lambda s: ["config", "check", "--" + s],
    "explicit-argument-of-a-flag": lambda s: ["config", "check", "--live=" + s],
    "ambiguous-abbreviation": lambda s: ["config", "check", "--h=" + s],
    "unknown-top-level-option": lambda s: ["--" + s],
    "invalid-choice": lambda s: ["config", s],
    "unknown-positional-of-a-signer-command": lambda s: ["revoke", "dev1", s],
}
BASE_ENV = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "HERMES_HOME": "/nonexistent/hh"}


def run(argv, **env):
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", *argv],
        cwd=PLUGIN_ROOT,
        env={**BASE_ENV, **env},
        capture_output=True,
        timeout=60,
        check=False,
    )


@pytest.mark.parametrize("payload", PAYLOADS.values(), ids=PAYLOADS.keys())
@pytest.mark.parametrize("shape", SHAPES.values(), ids=SHAPES.keys())
def test_an_argparse_error_with_a_hostile_payload_has_no_raw_control_character(shape, payload):
    harmless = run(shape("zzz"))
    proc = run(shape(payload))
    assert proc.returncode == harmless.returncode == 2
    assert proc.stdout == b""
    assert b"Traceback" not in proc.stderr
    text = proc.stderr.decode("utf-8")  # strict: a raw non-UTF-8 byte would fail here
    assert all(ch.isprintable() or ch == "\n" for ch in text), repr(text)
    assert text.count("\n") == harmless.stderr.count(b"\n")


@pytest.mark.parametrize(
    "streams",
    [
        {"PYTHONIOENCODING": "ascii:strict"},  # stderr strict as well: only the reconfigure saves the error line
        {"PYTHONIOENCODING": "ascii"},
    ],
    ids=["ascii-strict-stderr", "ascii-stdout"],
)
def test_a_letter_the_stream_cannot_encode_is_a_backslash_escape_in_an_argparse_error(streams):
    proc = run(["config", "check", "--caf\u00e9"], **streams)
    assert proc.returncode == 2
    assert b"Traceback" not in proc.stderr + proc.stdout
    assert b"unrecognized arguments: --caf\\xe9" in proc.stderr
    proc.stderr.decode("ascii")
