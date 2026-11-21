# SPDX-License-Identifier: Apache-2.0
"""Fail-closed behaviour of common.repo_top and common.git_files beyond the basic cases: a broken repository, a missing
git, a git environment that points elsewhere, odd file names. A failure is an error, never "0 files, clean"."""

import subprocess
from pathlib import Path

import common
import pytest
from git_ceiling import ceiling_git


def git(cwd: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


def make_repo(tmp_path: Path, name: str = "repo", files: tuple[str, ...] = ("a.py",)) -> Path:
    top = tmp_path / name
    top.mkdir()
    git(top, "init", "-q")
    for file in files:
        path = top / file
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("x = 1\n", encoding="utf-8")
    git(top, "add", "--", *files)
    return top


def test_git_files_raises_for_a_truncated_index(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    index = top / ".git" / "index"
    index.write_bytes(index.read_bytes()[:20])
    with pytest.raises(common.SecurityError, match="git ls-files failed"):
        common.git_files(top, ["*.py"])


def test_git_files_raises_for_an_empty_index_file_when_git_cannot_read_it(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    (top / ".git" / "index").write_bytes(b"DIRC" + b"\xff" * 40)
    with pytest.raises(common.SecurityError):
        common.git_files(top, ["*.py"])


def test_git_files_raises_for_a_directory_that_is_not_a_repository(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    plain = tmp_path / "plain"
    plain.mkdir()
    (plain / "a.py").write_text("x = 1\n", encoding="utf-8")
    ceiling_git(tmp_path, monkeypatch, tmp_path)
    with pytest.raises(common.SecurityError, match="git ls-files failed"):
        common.git_files(plain, ["*.py"])


def test_a_dot_git_file_pointing_nowhere_is_an_error(tmp_path: Path) -> None:
    broken = tmp_path / "broken"
    broken.mkdir()
    (broken / ".git").write_text("gitdir: ../no-such-gitdir\n", encoding="utf-8")
    with pytest.raises(common.SecurityError):
        common.repo_top(broken)
    with pytest.raises(common.SecurityError):
        common.git_files(broken, ["*.py"])


def test_a_truncated_head_is_an_error_for_the_listing(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    (top / ".git" / "HEAD").write_text("garbage\n", encoding="utf-8")
    with pytest.raises(common.SecurityError):
        common.repo_top(top)


def test_the_inside_of_the_git_directory_is_not_a_work_tree_top(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    with pytest.raises(common.SecurityError):
        common.repo_top(top / ".git")


def test_a_bare_repository_is_refused_by_repo_top(tmp_path: Path) -> None:
    """git_files does not check for a work tree, but a bare repository lists nothing and that is refused too."""
    bare = tmp_path / "bare.git"
    subprocess.run(["git", "init", "-q", "--bare", str(bare)], check=True, capture_output=True)
    with pytest.raises(common.SecurityError):
        common.repo_top(bare)
    with pytest.raises(common.SecurityError, match="matched no file"):
        common.git_files(bare, ["*.py"])


def test_a_linked_worktree_top_is_accepted(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    git(top, "-c", "user.name=t", "-c", "user.email=t@example.invalid", "commit", "-q", "-m", "one")
    linked = tmp_path / "linked"
    git(top, "worktree", "add", "-q", "--detach", str(linked))
    assert common.repo_top(linked) == linked.resolve()
    assert common.git_files(linked, ["*.py"]) == ["a.py"]


def test_a_symlink_to_the_top_resolves_to_the_real_top(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    link = tmp_path / "link"
    link.symlink_to(top)
    assert common.repo_top(link) == top.resolve()


def test_a_missing_git_binary_is_an_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setattr(common, "SAFE_PATH", str(tmp_path / "empty-bin"))
    with pytest.raises(common.SecurityError, match="git is not installed"):
        common.git_files(top, ["*.py"])
    with pytest.raises(common.SecurityError, match="git is not installed"):
        common.repo_top(top)


def test_a_git_dir_in_the_environment_cannot_redirect_the_listing(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    """A runner started from a git hook inherits GIT_DIR; it must still list the repository it was pointed at."""
    wanted = make_repo(tmp_path, "wanted", ("wanted.py",))
    other = make_repo(tmp_path, "other", ("other.py",))
    monkeypatch.setenv("GIT_DIR", str(other / ".git"))
    assert common.git_files(wanted, ["*.py"]) == ["wanted.py"]
    assert common.repo_top(wanted) == wanted.resolve()


def test_a_git_index_file_in_the_environment_cannot_replace_the_index(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    wanted = make_repo(tmp_path, "wanted", ("wanted.py",))
    other = make_repo(tmp_path, "other", ("other.py",))
    monkeypatch.setenv("GIT_INDEX_FILE", str(other / ".git" / "index"))
    assert common.git_files(wanted, ["*.py"]) == ["wanted.py"]


def test_non_utf8_file_names_are_listed_not_dropped(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    raw = bytes(top) + b"/caf\xe9.py"
    with open(raw, "wb") as handle:
        handle.write(b"x = 1\n")
    git(top, "add", "--", ".")
    listed = common.git_files(top, ["*.py"])
    assert len(listed) == 2


def test_a_pattern_that_matches_nothing_is_refused_not_returned_as_an_empty_list(tmp_path: Path) -> None:
    """Zero files in scope is exit 2 (design: sast.py): git_files raises, so no caller can read [] as a clean scan."""
    top = make_repo(tmp_path)
    with pytest.raises(common.SecurityError, match="matched no file"):
        common.git_files(top, ["nothing/**/*.py"])


def test_files_listed_twice_by_two_patterns_appear_once_per_git_not_twice(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    assert common.git_files(top, ["*.py", "a.*"]) == ["a.py"]


def test_a_deleted_but_tracked_file_is_still_listed(tmp_path: Path) -> None:
    """ls-files reads the index; a caller that opens the file gets its own error (that is the caller's exit 2)."""
    top = make_repo(tmp_path)
    (top / "a.py").unlink()
    assert common.git_files(top, ["*.py"]) == ["a.py"]
