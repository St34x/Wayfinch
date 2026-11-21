# SPDX-License-Identifier: Apache-2.0
"""T1.331 part C: ``PYTHONIOENCODING=ascii`` (or any locale that cannot encode a letter ``shown_path`` keeps) turns an
error line into ``\\xNN`` text, not a ``UnicodeEncodeError`` traceback; the line is unchanged for a UTF-8 terminal."""

from __future__ import annotations

import subprocess
import sys

from conftest import PLUGIN_ROOT


def run(tmp_path, encoding):
    config = tmp_path / "caf\u00e9.yaml"  # does not exist: "cannot read (FileNotFoundError)"
    env = {"PATH": "/usr/bin:/bin", "HOME": str(tmp_path), "PYTHONIOENCODING": encoding}
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", "config", "check", "--config", str(config)],
        cwd=PLUGIN_ROOT,
        env=env,
        capture_output=True,
        timeout=60,
        check=False,
    )


def test_a_non_ascii_path_on_an_ascii_stdout_prints_a_backslash_escape(tmp_path):
    proc = run(tmp_path, "ascii")
    assert proc.returncode == 2
    assert b"Traceback" not in proc.stderr + proc.stdout
    assert proc.stdout.startswith(b"error: ")
    assert b"caf\\xe9.yaml: cannot read (FileNotFoundError)" in proc.stdout
    proc.stdout.decode("ascii")


def test_a_utf8_terminal_still_gets_the_letter(tmp_path):
    proc = run(tmp_path, "utf-8")
    assert proc.returncode == 2
    assert "caf\u00e9.yaml: cannot read (FileNotFoundError)".encode() in proc.stdout
