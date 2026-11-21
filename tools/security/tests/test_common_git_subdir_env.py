# SPDX-License-Identifier: Apache-2.0
"""The subdirectory guard of repo_top must survive repository-selecting variables in the environment, and a ceiling
directory must not turn a subdirectory or a non-repository into an accepted top."""

import subprocess
from pathlib import Path

import common
import pytest
from git_ceiling import ceiling_git


def git(cwd: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


def make_outer(tmp_path: Path) -> Path:
    outer = tmp_path / "outer"
    (outer / "sub").mkdir(parents=True)
    git(outer, "init", "-q")
    (outer / "sub" / "a.py").write_text("x = 1\n", encoding="utf-8")
    git(outer, "add", "--", "sub/a.py")
    return outer


def test_a_git_dir_in_the_environment_does_not_make_a_subdirectory_a_top(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    outer = make_outer(tmp_path)
    monkeypatch.setenv("GIT_DIR", str(outer / ".git"))
    with pytest.raises(common.SecurityError, match="not the top of a git work tree"):
        common.repo_top(outer / "sub")


def test_a_git_work_tree_alone_in_the_environment_does_not_make_a_subdirectory_a_top(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    outer = make_outer(tmp_path)
    monkeypatch.setenv("GIT_WORK_TREE", str(outer / "sub"))
    with pytest.raises(common.SecurityError, match="not the top of a git work tree"):
        common.repo_top(outer / "sub")


def test_a_ceiling_above_the_repository_does_not_hide_a_subdirectory(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    outer = make_outer(tmp_path)
    ceiling_git(tmp_path, monkeypatch, tmp_path)
    with pytest.raises(common.SecurityError, match="not the top of a git work tree"):
        common.repo_top(outer / "sub")
    assert common.repo_top(outer) == outer.resolve()


def test_a_git_dir_in_the_environment_does_not_make_a_plain_directory_a_repository(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    outer = make_outer(tmp_path)
    plain = tmp_path / "plain"
    plain.mkdir()
    monkeypatch.setenv("GIT_DIR", str(outer / ".git"))
    ceiling_git(tmp_path, monkeypatch, tmp_path)
    with pytest.raises(common.SecurityError):
        common.repo_top(plain)
