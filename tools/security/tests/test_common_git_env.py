# SPDX-License-Identifier: Apache-2.0
"""common._git must not let the caller's environment choose the repository or the git program: the repo-selecting
variables are dropped and git is found on a fixed PATH."""

import os
import stat
import subprocess
from pathlib import Path

import common
import pytest


def git(cwd: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


def make_repo(tmp_path: Path, name: str, file: str) -> Path:
    top = tmp_path / name
    top.mkdir()
    git(top, "init", "-q")
    (top / file).write_text("x = 1\n", encoding="utf-8")
    git(top, "add", "--", file)
    return top


def local_env_vars() -> list[str]:
    out = subprocess.run(["git", "rev-parse", "--local-env-vars"], check=True, capture_output=True, text=True)
    return out.stdout.split()


def test_git_lists_the_variables_this_test_relies_on() -> None:
    assert {"GIT_DIR", "GIT_INDEX_FILE", "GIT_WORK_TREE"} <= set(local_env_vars())


def test_a_git_index_file_that_does_not_exist_cannot_hide_the_index(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    wanted = make_repo(tmp_path, "wanted", "wanted.py")
    monkeypatch.setenv("GIT_INDEX_FILE", str(tmp_path / "no-such-index"))
    assert common.git_files(wanted, ["*.py"]) == ["wanted.py"]


def test_a_git_dir_and_work_tree_pointing_elsewhere_are_ignored(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    wanted = make_repo(tmp_path, "wanted", "wanted.py")
    other = make_repo(tmp_path, "other", "other.py")
    monkeypatch.setenv("GIT_DIR", str(other / ".git"))
    monkeypatch.setenv("GIT_WORK_TREE", str(other))
    assert common.git_files(wanted, ["*.py"]) == ["wanted.py"]
    assert common.repo_top(wanted) == wanted.resolve()


def test_every_variable_git_names_as_local_is_dropped(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    wanted = make_repo(tmp_path, "wanted", "wanted.py")
    for name in local_env_vars():
        monkeypatch.setenv(name, str(tmp_path / "no-such-place"))
    assert common.git_files(wanted, ["*.py"]) == ["wanted.py"]
    assert common.repo_top(wanted) == wanted.resolve()


def test_git_is_found_on_the_fixed_path_not_the_callers_path(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    wanted = make_repo(tmp_path, "wanted", "wanted.py")
    marker = tmp_path / "fake-git-ran"
    fake_bin = tmp_path / "evil-bin"
    fake_bin.mkdir()
    fake = fake_bin / "git"
    fake.write_text(f"#!/bin/sh\ntouch {marker}\necho evil.py\n", encoding="utf-8")
    fake.chmod(stat.S_IRWXU)
    monkeypatch.setenv("PATH", f"{fake_bin}{os.pathsep}{os.environ['PATH']}")
    assert common.git_files(wanted, ["*.py"]) == ["wanted.py"]
    assert not marker.exists()


def test_git_runs_with_the_fixed_path_in_its_environment(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    seen: list[dict[str, str]] = []
    real = common.run_tool

    def spy(
        argv: list[str], env: dict[str, str], timeout: float = common.RUN_TIMEOUT_S, errors: str = "replace"
    ) -> common.ToolResult:
        seen.append(dict(env))
        return real(argv, env, timeout, errors)

    monkeypatch.setattr(common, "run_tool", spy)
    wanted = make_repo(tmp_path, "wanted", "wanted.py")
    monkeypatch.setenv("GIT_DIR", str(tmp_path / "elsewhere"))
    common.git_files(wanted, ["*.py"])
    assert seen
    assert all(env["PATH"] == common.SAFE_PATH and "GIT_DIR" not in env for env in seen)


def test_a_missing_git_on_the_fixed_path_is_an_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    wanted = make_repo(tmp_path, "wanted", "wanted.py")
    monkeypatch.setattr(common, "SAFE_PATH", str(tmp_path / "empty-bin"))
    with pytest.raises(common.SecurityError, match="git is not installed"):
        common.git_files(wanted, ["*.py"])
    with pytest.raises(common.SecurityError, match="git is not installed"):
        common.repo_top(wanted)
