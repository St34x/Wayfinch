# SPDX-License-Identifier: Apache-2.0
"""common._git drops EVERY GIT_* variable, not only the repository-local ones: the pathspec switches change what
`git ls-files` returns (a partial or empty scan with rc 0), the config and exec path variables change what git does."""

import contextlib
import subprocess
from pathlib import Path

import common
import pytest


def git(cwd: Path, *args: str) -> None:
    subprocess.run(["git", "-C", str(cwd), *args], check=True, capture_output=True)


def make_repo(tmp_path: Path) -> Path:
    top = tmp_path / "repo"
    (top / "sub").mkdir(parents=True)
    git(top, "init", "-q")
    for name in ("top.py", "sub/deep.py"):
        (top / name).write_text("x = 1\n", encoding="utf-8")
    git(top, "add", "--", "top.py", "sub/deep.py")
    return top


BOTH = ["sub/deep.py", "top.py"]


def test_the_baseline_lists_the_file_in_the_subdirectory(tmp_path: Path) -> None:
    assert common.git_files(make_repo(tmp_path), ["*.py"]) == BOTH


def test_git_glob_pathspecs_cannot_drop_the_subdirectories(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setenv("GIT_GLOB_PATHSPECS", "1")
    assert common.git_files(top, ["*.py"]) == BOTH


def test_git_literal_pathspecs_cannot_empty_the_scan(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setenv("GIT_LITERAL_PATHSPECS", "1")
    assert common.git_files(top, ["*.py"]) == BOTH


def test_git_noglob_pathspecs_cannot_empty_the_scan(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setenv("GIT_NOGLOB_PATHSPECS", "1")
    assert common.git_files(top, ["*.py"]) == BOTH


def test_git_icase_pathspecs_cannot_widen_the_match(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setenv("GIT_ICASE_PATHSPECS", "1")
    with pytest.raises(common.SecurityError, match="matched no file"):
        common.git_files(top, ["*.PY"])


def test_git_dir_cannot_pick_another_repository(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setenv("GIT_DIR", str(tmp_path / "no-such-git-dir"))
    assert common.git_files(top, ["*.py"]) == BOTH
    assert common.repo_top(top) == top.resolve()


def test_git_index_file_cannot_hide_the_index(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    monkeypatch.setenv("GIT_INDEX_FILE", str(tmp_path / "no-such-index"))
    assert common.git_files(top, ["*.py"]) == BOTH


NAMES = [
    "GIT_GLOB_PATHSPECS",
    "GIT_LITERAL_PATHSPECS",
    "GIT_NOGLOB_PATHSPECS",
    "GIT_ICASE_PATHSPECS",
    "GIT_EXEC_PATH",
    "GIT_CONFIG_GLOBAL",
    "GIT_CONFIG_SYSTEM",
    "GIT_CONFIG_PARAMETERS",
    "GIT_DIR",
    "GIT_INDEX_FILE",
    "GIT_WORK_TREE",
    "GIT_CEILING_DIRECTORIES",
    "GIT_SOME_FUTURE_SWITCH",
]


def seen_envs(monkeypatch: pytest.MonkeyPatch) -> list[dict[str, str]]:
    seen: list[dict[str, str]] = []
    real = common.run_tool

    def spy(
        argv: list[str], env: dict[str, str], timeout: float = common.RUN_TIMEOUT_S, errors: str = "replace"
    ) -> common.ToolResult:
        seen.append(dict(env))
        return real(argv, env, timeout, errors)

    monkeypatch.setattr(common, "run_tool", spy)
    return seen


@pytest.mark.parametrize("name", NAMES)
def test_the_variable_never_reaches_git(name: str, tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    seen = seen_envs(monkeypatch)
    monkeypatch.setenv(name, str(tmp_path / "somewhere"))
    with contextlib.suppress(common.SecurityError):  # a variable that breaks git on purpose may fail the call
        common.git_files(top, ["*.py"])  # what it must not do is reach git
    assert seen
    assert all(name not in env and env["PATH"] == common.SAFE_PATH for env in seen)


def test_home_and_xdg_stay_so_the_users_safe_directory_config_still_works(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    top = make_repo(tmp_path)
    seen = seen_envs(monkeypatch)
    monkeypatch.setenv("HOME", str(tmp_path))
    monkeypatch.setenv("XDG_CONFIG_HOME", str(tmp_path / "xdg"))
    common.git_files(top, ["*.py"])
    assert all(env["HOME"] == str(tmp_path) and env["XDG_CONFIG_HOME"] == str(tmp_path / "xdg") for env in seen)


def test_only_names_that_start_with_git_underscore_are_dropped(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    top = make_repo(tmp_path)
    seen = seen_envs(monkeypatch)
    monkeypatch.setenv("GITHUB_TOKEN_LOOKALIKE", "kept")
    monkeypatch.setenv("MY_GIT_VAR", "kept")
    common.git_files(top, ["*.py"])
    assert all(env.get("GITHUB_TOKEN_LOOKALIKE") == "kept" and env.get("MY_GIT_VAR") == "kept" for env in seen)


def test_git_files_refuses_an_empty_result_for_a_pattern_that_was_asked(tmp_path: Path) -> None:
    top = make_repo(tmp_path)
    with pytest.raises(common.SecurityError, match="matched no file") as info:
        common.git_files(top, ["*.nothing"])
    assert "*.nothing" in str(info.value)
