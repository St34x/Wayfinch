# SPDX-License-Identifier: Apache-2.0
"""T1.331 part D: ``config check --live`` refuses a Hermes home whose ``HERMES_HOME`` text pinned Hermes would
change (``.strip()``, ``expandvars``), before any Hermes import and before a file is read: the static half reads
``<home>/config.yaml`` literally, so without the refusal ``--live`` could check another install than the one named.
``expanduser`` is not a row: ``Path(home).absolute()`` always starts with ``/``, so no home survives it as ``~...``."""

from __future__ import annotations

import io
import json
import subprocess
import sys
from pathlib import Path

import pytest

from glasses import admin
from glasses.hermes_env import home_text_problem

from conftest import HERMES_MODULES, PLUGIN_ROOT
from test_config_check_live import hermes_python
from test_config_check_live_fakes import GOOD, write_home

RECORDER = (
    "import json, sys\n"
    f"sys.path.insert(0, {str(PLUGIN_ROOT)!r})\n"
    "attempts = []\n"
    "class Recorder:\n"
    "    def find_spec(self, name, path=None, target=None):\n"
    f"        if name.split('.')[0] in {HERMES_MODULES!r}:\n"
    "            attempts.append(name)\n"
    "        return None\n"
    "sys.meta_path.insert(0, Recorder())\n"  # sees an import *attempt*: the child python cannot import Hermes at all
)
RUNNER = (
    RECORDER
    + "from glasses import admin\n"
    + "code = admin.main(sys.argv[1:])\n"
    + "print(json.dumps(attempts), file=sys.stderr)\n"
    + "sys.exit(code)\n"
)
CONTROL = RECORDER + "try:\n    import hermes_constants\nexcept ImportError:\n    pass\nprint(json.dumps(attempts))\n"
ROWS = {
    "trailing-space": "hx ",
    "trailing-u2028": "hx\u2028",
    "trailing-nel": "hx\u0085",
    "variable": "hx$HOME",
}  # no leading-space row: the home is absolute, so a space at the start of the last component is inside the text


def run_cli(tmp_path, name):
    runner = tmp_path / "run_admin.py"
    runner.write_text(RUNNER, encoding="utf-8")
    home = tmp_path / name
    write_home(home)  # a readable config: only the refusal stands between this home and the Hermes import
    return subprocess.run(
        [sys.executable, str(runner), "config", "check", "--live", "--hermes-home", str(home)],
        cwd=tmp_path,
        env={"PATH": "/usr/bin:/bin", "HOME": str(tmp_path)},
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )


def test_the_import_recorder_sees_an_attempt_though_this_python_cannot_import_hermes(tmp_path):
    """Without this row the assertion below could not fail: a failed import leaves nothing in ``sys.modules``."""
    script = tmp_path / "control.py"
    script.write_text(CONTROL, encoding="utf-8")
    proc = subprocess.run(
        [sys.executable, str(script)],
        env={"PATH": "/usr/bin:/bin"},
        capture_output=True,
        text=True,
        timeout=60,
        check=False,
    )
    assert json.loads(proc.stdout) == ["hermes_constants"], proc.stderr


@pytest.mark.parametrize("name", ROWS.values(), ids=ROWS.keys())
def test_a_home_text_hermes_would_change_is_refused_before_any_hermes_import(tmp_path, name):
    proc = run_cli(tmp_path, name)
    assert proc.returncode == 2
    assert "Traceback" not in proc.stderr
    lines = proc.stdout.splitlines()
    assert len(lines) == 1, proc.stdout
    assert lines[0].startswith("error: --live: Hermes would read the Hermes home ")
    assert lines[0].endswith(
        "as another path (whitespace at its end, or a $VARIABLE in it) — pass a home without them (nothing was read)"
    )
    assert "\u2028" not in lines[0]
    assert "\u0085" not in lines[0]
    assert json.loads(proc.stderr.strip().splitlines()[-1]) == []  # no attempt to import a Hermes module


def test_a_home_with_an_inner_space_is_accepted(tmp_path):
    home = write_home(tmp_path / "my home")
    probes = admin.Probes(
        port_free=lambda _h, _p: True,
        resolves=lambda _h: True,
        hermes=lambda _cfg: admin.HermesFacts(
            frozenset({"default", "work"}), {"work": "work"}, {"default": GOOD, "work": GOOD}
        ),
        owns_home=lambda _p: True,
    )
    out = io.StringIO()
    code = admin.main(["config", "check", "--live", "--hermes-home", str(home)], {"HOME": str(tmp_path)}, out, probes)
    assert "Hermes would read" not in out.getvalue()
    assert code == 0, out.getvalue()


@pytest.mark.parametrize(("home", "refused"), [("/srv/hermes", False), ("/srv/my home", False), ("/srv/x ", True)])
def test_the_text_test_is_the_one_hermes_home_env_sets(home, refused):
    assert (home_text_problem(Path(home)) is not None) is refused


def test_hermes_changes_such_a_home_so_the_refusal_is_needed(tmp_path):
    """The contract the refusal rests on, against the pinned Hermes (skipped without ``.local/venv314``)."""
    python = hermes_python()
    script = tmp_path / "home_of_hermes.py"
    script.write_text(
        "from hermes_constants import get_hermes_home\nprint(repr(str(get_hermes_home())))\n", encoding="utf-8"
    )
    for text, expected in (("/srv/hx ", "/srv/hx"), ("/srv/hx\u2028", "/srv/hx"), ("/srv/hx\u0085", "/srv/hx")):
        proc = subprocess.run(
            [str(python), str(script)],
            env={"PATH": "/usr/bin:/bin", "HOME": str(tmp_path), "HERMES_HOME": text},
            capture_output=True,
            text=True,
            timeout=120,
            check=False,
        )
        assert proc.stdout.strip() == repr(expected), proc.stderr
