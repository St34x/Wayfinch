# SPDX-License-Identifier: Apache-2.0
"""QA of the T1.328 + T1.330 integration: a profile directory whose name ends in a newline.

Hermes lists a profile with ``_PROFILE_ID_RE.match(name)`` and the pattern ends in ``$``, which also matches before
one trailing newline; ``profile_config_guard.named_profile_dirs`` copies that with
``fullmatch(name.removesuffix("\\n"))``.
Nothing else covers the case, and the guard prints the directory name (through ``shown_path``), so the two features
meet here: the pinned Hermes (``.local/venv314``, skipped without it) lists the same directories as the guard, and a
FIFO ``config.yaml`` in such a profile is refused with the newline shown as ``\\x0a``, never as a second line.
"""

from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from types import SimpleNamespace

import pytest

from glasses import config_read, profile_config_guard

from conftest import PLUGIN_ROOT
from test_config_check_live import WORKTREE, hermes_python

LONG_OK = "a" * 64  # the pattern allows 1 + 63 characters
NAMES = {  # directory name -> whether Hermes lists it (all carry an ``.env`` marker)
    "work\n": True,
    "work": True,
    "default\n": True,  # `!= "default"` is an exact test: Hermes lists the newline twin
    LONG_OK + "\n": True,
    "a" * 65 + "\n": False,
    "work\n\n": False,
    "\nwork": False,
    "wor\nk": False,
    "Work\n": False,
    "work \n": False,
    "\n": False,
}
CHILD_NAMES = """
import json, os, sys
from pathlib import Path
from glasses.profile_config_guard import named_profile_dirs
from hermes_constants import get_default_hermes_root
from hermes_cli.profiles import _iter_named_profile_dirs
print(json.dumps({"ours": [p.name for p in named_profile_dirs(get_default_hermes_root())],
                  "theirs": [p.name for p in _iter_named_profile_dirs()]}))
"""


def make_profiles(root: Path) -> None:
    for name in NAMES:
        (root / "profiles" / name).mkdir(parents=True)
        (root / "profiles" / name / ".env").write_text("", encoding="utf-8")


@pytest.fixture
def fake_hermes_constants(tmp_path):
    """The names of ``hermes_constants`` the discovery uses, with the pinned Hermes' bodies."""

    def has_identity(home):
        return (Path(home) / ".env").is_file()

    module = SimpleNamespace(
        PROFILE_ID_RE=re.compile(r"^[a-z0-9][a-z0-9_-]{0,63}$"),
        named_profile_has_identity=has_identity,
        named_profile_is_deleted=lambda home: (Path(home).parent / ".deleted" / Path(home).name).exists(),
        get_default_hermes_root=lambda: tmp_path,
        get_hermes_home=lambda: tmp_path,
    )
    managed = SimpleNamespace(get_managed_dir=lambda: None)  # no managed scope
    with pytest.MonkeyPatch.context() as mp:
        mp.setitem(sys.modules, "hermes_constants", module)
        mp.setitem(sys.modules, "hermes_cli", SimpleNamespace(managed_scope=managed))
        mp.setitem(sys.modules, "hermes_cli.managed_scope", managed)
        yield module


def test_a_profile_name_with_one_trailing_newline_is_listed_like_hermes_lists_it(tmp_path, fake_hermes_constants):
    make_profiles(tmp_path)
    listed = {p.name for p in profile_config_guard.named_profile_dirs(tmp_path)}
    assert listed == {name for name, wanted in NAMES.items() if wanted}


def test_the_listing_of_the_guard_equals_the_listing_of_the_pinned_hermes_for_newline_names():
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        root = Path(tmp) / "home"
        root.mkdir()
        (root / "config.yaml").write_text("", encoding="utf-8")
        make_profiles(root)
        facts = run_pinned_names(root, Path(tmp))
    assert facts["ours"] == facts["theirs"], facts
    assert {name for name, wanted in NAMES.items() if wanted} == set(facts["theirs"]), facts  # the table is Hermes'


def run_pinned_names(root: Path, tmp: Path) -> dict:
    """The two listings, from a child python of the pinned Hermes over the Hermes root *root*."""
    script = tmp / "child_names.py"
    script.write_text(CHILD_NAMES, encoding="utf-8")
    env = {"PATH": "/usr/bin:/bin", "HOME": str(tmp), "HERMES_HOME": str(root), "PYTHONPATH": str(PLUGIN_ROOT)}
    proc = subprocess.run(
        [str(hermes_python()), str(script)], cwd=tmp, env=env, capture_output=True, text=True, timeout=120, check=False
    )
    assert proc.returncode == 0, proc.stderr[-2000:]
    return json.loads(proc.stdout.splitlines()[-1])


def test_a_fifo_config_in_a_newline_named_profile_is_refused_with_the_newline_escaped(tmp_path, fake_hermes_constants):
    profile = tmp_path / "profiles" / "work\n"
    profile.mkdir(parents=True)
    (profile / ".env").write_text("", encoding="utf-8")
    os.mkfifo(profile / "config.yaml")
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_unsafe_profile_configs()
    assert str(caught.value) == f"{tmp_path}/profiles/work\\x0a/config.yaml: not a regular file (FIFO)"
    assert "\n" not in str(caught.value)
