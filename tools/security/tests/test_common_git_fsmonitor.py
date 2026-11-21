# SPDX-License-Identifier: Apache-2.0
"""common._git must not run a command named by `core.fsmonitor`, neither from the repository config nor from the
global config under HOME: `git ls-files` would start it."""

import os
import stat
import subprocess
from pathlib import Path

import common
import pytest


def git(cwd: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


def marker_script(tmp_path: Path, name: str) -> tuple[Path, Path]:
    """A fsmonitor program that records that it ran; returns (script, marker)."""
    marker = tmp_path / f"{name}.marker"
    script = tmp_path / f"{name}.sh"
    script.write_text(f"#!/bin/sh\necho ran >> '{marker}'\n", encoding="utf-8")
    script.chmod(script.stat().st_mode | stat.S_IXUSR)
    return script, marker


def make_repo(tmp_path: Path) -> Path:
    top = tmp_path / "work"
    top.mkdir()
    git(top, "init", "-q")
    (top / "a.py").write_text("x = 1\n", encoding="utf-8")
    git(top, "add", "--", "a.py")
    return top


def test_the_probe_runs_a_fsmonitor_when_the_flag_is_not_given(tmp_path: Path) -> None:
    """Guards the other two tests: with the plain command the marker script does run."""
    top = make_repo(tmp_path)
    script, marker = marker_script(tmp_path, "probe")
    git(top, "config", "core.fsmonitor", str(script))
    subprocess.run(["git", "-C", str(top), "ls-files", "-z"], check=True, capture_output=True)
    assert marker.exists()


def test_a_fsmonitor_in_the_repository_config_does_not_run(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    script, marker = marker_script(tmp_path, "repo")
    git(top, "config", "core.fsmonitor", str(script))
    assert common.git_files(top, ["*.py"]) == ["a.py"]
    assert common.repo_top(top) == top.resolve()
    assert not marker.exists()


def test_a_fsmonitor_in_the_global_config_does_not_run(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    script, marker = marker_script(tmp_path, "global")
    home = tmp_path / "home"
    home.mkdir()
    (home / ".gitconfig").write_text(f"[core]\n\tfsmonitor = {script}\n", encoding="utf-8")
    monkeypatch.setenv("HOME", str(home))
    monkeypatch.delenv("XDG_CONFIG_HOME", raising=False)
    assert os.environ["HOME"] == str(home)
    assert common.git_files(top, ["*.py"]) == ["a.py"]
    assert not marker.exists()
