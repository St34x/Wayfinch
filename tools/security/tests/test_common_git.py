# SPDX-License-Identifier: Apache-2.0
"""Tests of common.repo_top and common.git_files on throwaway git repositories (a failure is never an empty list)."""

import subprocess
from pathlib import Path

import common
import pytest
from git_ceiling import ceiling_git


def git(cwd: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


def make_repo(tmp_path: Path, files: list[str]) -> Path:
    top = tmp_path / "repo"
    top.mkdir()
    git(top, "init", "-q")
    for name in files:
        path = top / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("x = 1\n", encoding="utf-8")
    git(top, "add", "--", *files)
    return top


def test_repo_top_accepts_the_top_of_a_work_tree(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py"])
    assert common.repo_top(top) == top.resolve()


def test_repo_top_refuses_a_subdirectory(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["sub/a.py"])
    with pytest.raises(common.SecurityError, match="not the top"):
        common.repo_top(top / "sub")


def test_repo_top_refuses_a_ignored_directory_inside_a_repository(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py"])
    (top / ".gitignore").write_text("scratch/\n", encoding="utf-8")
    (top / "scratch").mkdir()
    with pytest.raises(common.SecurityError, match="not the top"):
        common.repo_top(top / "scratch")


def test_repo_top_refuses_a_directory_that_does_not_exist(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError):
        common.repo_top(tmp_path / "absent")


def test_repo_top_refuses_a_file(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py"])
    with pytest.raises(common.SecurityError):
        common.repo_top(top / "a.py")


def test_repo_top_refuses_a_directory_outside_any_repository(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    outside = tmp_path / "outside"
    outside.mkdir()
    ceiling_git(tmp_path, monkeypatch, tmp_path)  # a repository above the test's temp dir must not answer
    with pytest.raises(common.SecurityError, match="git"):
        common.repo_top(outside)


def test_git_files_lists_tracked_files_matching_the_patterns(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py", "sub/b.py", "c.txt", "sub/d.md"])
    (top / "untracked.py").write_text("y = 2\n", encoding="utf-8")
    assert common.git_files(top, ["*.py"]) == ["a.py", "sub/b.py"]
    assert common.git_files(top, ["*.py", "*.md"]) == ["a.py", "sub/b.py", "sub/d.md"]


def test_git_files_keeps_names_with_spaces_and_newlines_whole(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["with space.py", "line\nbreak.py"])
    assert common.git_files(top, ["*.py"]) == ["line\nbreak.py", "with space.py"]


def test_git_files_refuses_an_empty_result_when_nothing_matches(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.txt"])
    with pytest.raises(common.SecurityError, match="matched no file"):
        common.git_files(top, ["*.py"])


def test_git_files_treats_a_dash_pattern_as_a_path(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py"])
    with pytest.raises(common.SecurityError, match="matched no file"):  # a path, not the option --cached
        common.git_files(top, ["--cached"])


def test_git_files_raises_when_the_index_is_corrupt(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py"])
    (top / ".git" / "index").write_bytes(b"not an index")
    with pytest.raises(common.SecurityError, match="git ls-files failed"):
        common.git_files(top, ["*.py"])


def test_git_files_raises_when_the_directory_is_missing(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="git ls-files failed"):
        common.git_files(tmp_path / "absent", ["*.py"])


def test_git_files_refuses_an_empty_pattern_list(tmp_path: Path) -> None:
    top = make_repo(tmp_path, ["a.py"])
    with pytest.raises(common.SecurityError, match="pattern"):
        common.git_files(top, [])
