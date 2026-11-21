# SPDX-License-Identifier: Apache-2.0
"""T1.331 QA, part D: ``config check --live`` refuses every home text that pinned Hermes would change (every
character ``str.strip`` removes at the end, ``$NAME`` and ``${NAME}`` whether or not the variable is set), given as
``--hermes-home`` or as ``$HERMES_HOME``,
with one escaped line, exit 2, and proof by an ``open`` / ``import`` audit hook that no file was opened under the
home and no Hermes module was imported. A home Hermes leaves alone (an inner or leading space, a ``$`` that names
nothing, an unterminated ``${``, a ``~``, a relative path) is not refused and its ``config.yaml`` is opened."""

from __future__ import annotations

import subprocess
import sys

import pytest

from conftest import HERMES_MODULES, PLUGIN_ROOT

RUNNER = (
    "import os, runpy, sys\n"
    "fd = os.open(os.environ['QA_AUDIT'], os.O_WRONLY | os.O_APPEND | os.O_CREAT, 0o600)\n"
    "def hook(event, args):\n"
    "    if event == 'open':\n"
    "        os.write(fd, b'open\\t' + repr(args[0]).encode('ascii', 'backslashreplace') + b'\\n')\n"
    "    elif event == 'import':\n"
    "        os.write(fd, b'import\\t' + str(args[0]).encode('ascii', 'backslashreplace') + b'\\n')\n"
    "sys.addaudithook(hook)\n"
    f"sys.path.insert(0, {str(PLUGIN_ROOT)!r})\n"
    "sys.argv = ['glasses-admin'] + sys.argv[1:]\n"
    "runpy.run_module('glasses.admin', run_name='__main__')\n"
)
REFUSED = {
    "space": "hx ",
    "tab": "hx\t",
    "newline": "hx\n",
    "carriage-return": "hx\r",
    "line-separator": "hx\u2028",
    "paragraph-separator": "hx\u2029",
    "nel": "hx\u0085",
    "no-break-space": "hx\u00a0",
    "ideographic-space": "hx\u3000",
    "file-separator-control": "hx\x1c",
    "vertical-tab-and-form-feed": "hx\x0b\x0c",
    "several-kinds": "hx \t\u2028",
    "variable-at-the-end": "hx$HOME",
    "braced-variable-in-the-middle": "a${HOME}b",
    "unset-variable": "$QA331_SURELY_UNSET/hx",
    "unset-braced-variable": "${QA331_SURELY_UNSET}",
    "escape-then-space": "hx\x1b[2J ",
    "lone-surrogate-then-space": "h\udcffx ",
}
ACCEPTED = {
    "inner-space": "h x",
    "leading-space": " hx",
    "unterminated-brace": "x${QA331_NOT_CLOSED",
    "dollar-without-a-name": "hx$",
    "tilde-alone": "~",
    "tilde-path": "~/hx",
}


def run_cli(tmp_path, home, how):
    runner = tmp_path / "audit_admin.py"
    runner.write_text(RUNNER, encoding="utf-8")
    audit = tmp_path / "audit.log"
    audit.write_text("", encoding="utf-8")
    env = {"PATH": "/usr/bin:/bin", "HOME": str(tmp_path), "QA_AUDIT": str(audit)}
    args = [sys.executable, str(runner), "config", "check", "--live"]
    if how == "flag":
        args += ["--hermes-home", home]
    else:
        env["HERMES_HOME"] = home
    proc = subprocess.run(args, cwd=tmp_path, env=env, capture_output=True, timeout=60, check=False)
    events = audit.read_text(encoding="ascii").splitlines()
    return proc, events


def under(tmp_path, events, kind):
    return [e for e in events if e.startswith(kind + "\t") and (str(tmp_path) in e or "config.yaml" in e)]


@pytest.mark.parametrize("how", ["flag", "env"])
@pytest.mark.parametrize("suffix", REFUSED.values(), ids=REFUSED.keys())
def test_a_home_text_hermes_would_change_is_refused_with_one_escaped_line_and_nothing_read(tmp_path, suffix, how):
    (tmp_path / "hx").mkdir()
    (tmp_path / "hx" / "config.yaml").write_text("gateway: {}\n", encoding="utf-8")
    proc, events = run_cli(tmp_path, f"{tmp_path}/{suffix}", how)
    out = proc.stdout.decode("utf-8")
    assert proc.returncode == 2
    assert proc.stderr == b""
    assert out.count("\n") == 1, out
    assert out.startswith("error: --live: Hermes would read the Hermes home ")
    assert all(ch.isprintable() or ch == "\n" for ch in out), repr(out)
    assert under(tmp_path, events, "open") == []  # no file of the home (nor any config.yaml) was opened
    imported = [e for e in events if e.startswith("import\t") and e.split("\t")[1].split(".")[0] in HERMES_MODULES]
    assert imported == []


@pytest.mark.parametrize("how", ["flag", "env"])
@pytest.mark.parametrize("name", ACCEPTED.values(), ids=ACCEPTED.keys())
def test_a_home_hermes_leaves_alone_is_not_refused_and_its_config_is_opened(tmp_path, name, how):
    home = name if name.startswith(("$", "~")) else f"{tmp_path}/{name}"
    proc, events = run_cli(tmp_path, home, how)
    assert b"Hermes would read" not in proc.stdout
    assert b"Traceback" not in proc.stderr
    assert any("config.yaml" in e for e in under(tmp_path, events, "open")), events[-5:]


def test_a_relative_home_is_tested_by_its_absolute_text(tmp_path):
    (tmp_path / "hx").mkdir()
    (tmp_path / "hx" / "config.yaml").write_text("gateway: {}\n", encoding="utf-8")
    ok, _ = run_cli(tmp_path, "hx", "flag")
    assert b"Hermes would read" not in ok.stdout
    refused, events = run_cli(tmp_path, "hx ", "flag")
    assert refused.returncode == 2
    assert b"Hermes would read the Hermes home hx " in refused.stdout
    assert under(tmp_path, events, "open") == []


def test_the_text_test_applies_to_live_only(tmp_path):
    proc = subprocess.run(
        [sys.executable, "-m", "glasses.admin", "config", "check", "--hermes-home", f"{tmp_path}/hx "],
        cwd=PLUGIN_ROOT,
        env={"PATH": "/usr/bin:/bin", "HOME": str(tmp_path)},
        capture_output=True,
        timeout=60,
        check=False,
    )
    assert b"Hermes would read" not in proc.stdout
    assert b"cannot read (FileNotFoundError)" in proc.stdout
