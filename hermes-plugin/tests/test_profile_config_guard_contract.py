# SPDX-License-Identifier: Apache-2.0
"""Contract test of the Hermes behaviour that ``profile_config_guard`` copies (T1.328, T1.45 pin-bump list).

The guard lists the profiles by Hermes' rule and stats ``<profile>/config.yaml`` because Hermes' own
``profile_is_standalone`` opens it only after a successful stat. Both are copies of private Hermes code, so this test
runs the pinned Hermes (``.local/venv314``; skipped with a reason when it is absent, as ``test_config_check_live``)
over scratch homes and compares:

* ``named_profile_dirs(root)`` with ``hermes_cli.profiles._iter_named_profile_dirs()`` -- valid, marker-less,
  invalid-id, tombstoned, ``default``, symlinked-marker and FIFO-only directories, for the Hermes root and for a
  named profile as the launch home;
* the files ``profile_is_standalone`` reads (``hermes_cli.config.read_user_config_raw`` stubbed, so nothing opens)
  with the files for which ``os.stat`` succeeds: an absent or dangling ``config.yaml`` is not read, a directory,
  FIFO or regular file is;
* the file ``load_legacy_gateway_json`` opens: ``<launch home>/gateway.json`` (``open`` stubbed), once it exists.

A Hermes bump that changes either rule fails here, instead of a FIFO hanging ``config check --live`` again.
"""

from __future__ import annotations

import json
import os
import subprocess
import tempfile
from pathlib import Path

import pytest

from conftest import PLUGIN_ROOT
from test_config_check_live import WORKTREE, hermes_python

CHILD = """
import json, os, sys
from pathlib import Path
from glasses.profile_config_guard import named_profile_dirs
from hermes_constants import get_default_hermes_root, get_hermes_home
from gateway import config_loader
from hermes_cli.profiles import _iter_named_profile_dirs, profile_is_standalone

ours = [str(p) for p in named_profile_dirs(get_default_hermes_root())]
theirs = [str(p) for p in _iter_named_profile_dirs()]
import hermes_cli.config as config

reads = []
config.read_user_config_raw = lambda path: reads.append(str(path)) or {}
statable = []
for entry in _iter_named_profile_dirs():
    profile_is_standalone(entry)
    try:
        os.stat(entry / "config.yaml")
        statable.append(str(entry / "config.yaml"))
    except OSError:
        pass
opened = []


def record_open(path, *args, **kwargs):
    opened.append(str(path))
    raise OSError("stub")


config_loader.open = record_open
config_loader.load_legacy_gateway_json(get_hermes_home())
print(json.dumps({"ours": ours, "theirs": theirs, "reads": reads, "statable": statable, "gateway": opened}))
"""
MARKERS = {
    "work": "config.yaml",
    "alpha": ".env",
    "soul": "SOUL.md",
    "Bad_Name": ".env",
    "default": ".env",
    "gone": ".env",
}


def build_root(root: Path) -> None:
    """A Hermes root (its ``config.yaml`` marks it) with every kind of directory under ``profiles/``."""
    root.mkdir(parents=True)
    (root / "config.yaml").write_text("", encoding="utf-8")
    profiles = root / "profiles"
    for name, marker in MARKERS.items():
        (profiles / name).mkdir(parents=True)
        (profiles / name / marker).write_text("", encoding="utf-8")
    (profiles / "ghost").mkdir()  # marker-less
    (profiles / "a-file").write_text("", encoding="utf-8")
    (profiles / ".deleted").mkdir()
    (profiles / ".deleted" / "gone").write_text("", encoding="utf-8")  # tombstone: gone is not live
    (profiles / "fifo-only").mkdir()
    os.mkfifo(profiles / "fifo-only" / "config.yaml")  # is_file() is False: no identity
    (profiles / "linkmark").mkdir()
    (profiles / "linkmark" / ".env").symlink_to(profiles / "work" / "config.yaml")  # a symlinked marker
    (profiles / "dangling-marker").mkdir()
    (profiles / "dangling-marker" / ".env").symlink_to(root / "nowhere")
    for name, kind in (
        ("absentcfg", None),
        ("dangling", "dangling"),
        ("dircfg", "dir"),
        ("fifocfg", "fifo"),
        ("big", "big"),
    ):
        (profiles / name).mkdir()
        (profiles / name / ".env").write_text("", encoding="utf-8")
        config = profiles / name / "config.yaml"
        if kind == "dangling":
            config.symlink_to(root / "nowhere")
        elif kind == "dir":
            config.mkdir()
        elif kind == "fifo":
            os.mkfifo(config)
        elif kind == "big":
            config.write_text("#" * ((1 << 20) + 1), encoding="utf-8")


def run_pinned(launch_home: Path, tmp: Path) -> dict:
    user = tmp / "user"
    user.mkdir()
    script = tmp / "contract_child.py"
    script.write_text(CHILD, encoding="utf-8")
    env = {"PATH": "/usr/bin:/bin", "HOME": str(user), "HERMES_HOME": str(launch_home), "PYTHONPATH": str(PLUGIN_ROOT)}
    proc = subprocess.run(
        [str(hermes_python()), str(script)], cwd=tmp, env=env, capture_output=True, text=True, timeout=120, check=False
    )
    assert proc.returncode == 0, proc.stderr[-2000:]
    return json.loads(proc.stdout.splitlines()[-1])


@pytest.mark.parametrize("launch", ["root", "named-profile"])
def test_the_guard_lists_the_profiles_the_pinned_hermes_lists_and_hermes_reads_only_what_stats(launch):
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        root = Path(tmp) / "home"
        build_root(root)
        launch_home = root if launch == "root" else root / "profiles" / "work"
        (launch_home / "gateway.json").write_text("{}", encoding="utf-8")
        facts = run_pinned(launch_home, Path(tmp))
        names = {Path(p).name for p in facts["theirs"]}
    assert facts["ours"] == facts["theirs"], facts
    assert facts["gateway"] == [str(launch_home / "gateway.json")], facts  # the one file the guard stats for it
    assert {"work", "alpha", "soul", "absentcfg", "dangling", "dircfg", "fifocfg", "big"} <= names, names
    assert not names & {"ghost", "Bad_Name", "default", "gone", "a-file", "fifo-only"}, names  # the cases of the rule
    assert sorted(facts["reads"]) == sorted(facts["statable"]), facts  # Hermes opens a config.yaml only if it stats
    assert not [p for p in facts["statable"] if p.endswith(("/absentcfg/config.yaml", "/dangling/config.yaml"))]
    assert any(p.endswith("/fifocfg/config.yaml") for p in facts["reads"])  # a FIFO stats: Hermes would open it
