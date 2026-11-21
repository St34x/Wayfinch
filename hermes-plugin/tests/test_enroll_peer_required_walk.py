# SPDX-License-Identifier: Apache-2.0
"""The loopback-helper walk of ``test_enroll_peer_required`` sees nested files, skips compiled caches, refuses an empty
tree and does not depend on the working directory or on git."""

from __future__ import annotations

from pathlib import Path

import pytest

import test_enroll_peer_required as walk

NAME = b"is_loopback_peer"


def _tree(root: Path, files: dict[str, bytes]) -> Path:
    for rel, data in files.items():
        target = root / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
    return root


def test_a_clean_tree_with_nested_files_passes(tmp_path, monkeypatch) -> None:
    monkeypatch.setattr(walk, "PLUGIN", _tree(tmp_path, {"a.py": b"x = 1\n", "sub/deep/b.txt": b"nothing\n"}))
    walk.test_no_plugin_file_names_the_loopback_helper()


@pytest.mark.parametrize(
    "rel",
    ["top.py", "sub/m.py", "sub/deep/er/m.md", "generated/x.json", ".hidden", "sub/.hidden/y"],
)
def test_a_planted_name_is_found_at_any_depth(tmp_path, monkeypatch, rel) -> None:
    monkeypatch.setattr(walk, "PLUGIN", _tree(tmp_path, {"ok.py": b"x = 1\n", rel: b"def " + NAME + b"(p): ...\n"}))
    with pytest.raises(AssertionError) as caught:
        walk.test_no_plugin_file_names_the_loopback_helper()
    assert rel in str(caught.value)


def test_a_non_utf8_file_naming_the_helper_is_found(tmp_path, monkeypatch) -> None:
    monkeypatch.setattr(
        walk, "PLUGIN", _tree(tmp_path, {"ok.py": b"x\n", "blob.bin": b"\xff\xfe\x00" + NAME + b"\x80"})
    )
    with pytest.raises(AssertionError):
        walk.test_no_plugin_file_names_the_loopback_helper()


def test_a_compiled_cache_is_skipped(tmp_path, monkeypatch) -> None:
    files = {"ok.py": b"x\n", "__pycache__/ok.cpython-314.pyc": NAME, "sub/__pycache__/m.pyc": NAME}
    monkeypatch.setattr(walk, "PLUGIN", _tree(tmp_path, files))
    walk.test_no_plugin_file_names_the_loopback_helper()


@pytest.mark.parametrize("files", [{}, {"__pycache__/only.pyc": b"x"}])
def test_a_tree_without_a_plugin_file_is_refused(tmp_path, monkeypatch, files) -> None:
    monkeypatch.setattr(walk, "PLUGIN", _tree(tmp_path / "glasses", files) if files else tmp_path)
    with pytest.raises(AssertionError, match="no plugin file"):
        walk.test_no_plugin_file_names_the_loopback_helper()


def test_the_real_tree_passes_from_a_directory_that_is_no_repository(tmp_path, monkeypatch) -> None:
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("GIT_DIR", str(tmp_path / "no-such-git-dir"))
    monkeypatch.setenv("GIT_CEILING_DIRECTORIES", str(tmp_path.parent))
    assert walk.PLUGIN.is_dir() and walk.PLUGIN.name == "glasses"
    walk.test_no_plugin_file_names_the_loopback_helper()
