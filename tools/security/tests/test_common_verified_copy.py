# SPDX-License-Identifier: Apache-2.0
"""Tests of common.verified_copy: the pin is checked against the private copy that runs, never the cache path."""

import hashlib
import shutil
import stat
import tempfile
from collections.abc import Callable
from pathlib import Path

import common
import pytest

GOOD_BYTES = b"#!/bin/sh\necho scanner\n"
OTHER_BYTES = b"#!/bin/sh\necho tampered\n"
KEY = "linux_x64"


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def setup_cache(tmp_path: Path, data: bytes = GOOD_BYTES) -> tuple[Path, Path, Path]:
    """(tools dir, pins file, cached binary) for a fake tool whose pin is the hash of GOOD_BYTES."""
    tools = tmp_path / "tools"
    binary = tools / "opengrep" / "v1.2.3" / "og_x86"
    binary.parent.mkdir(parents=True)
    binary.write_bytes(data)
    lines = []
    for tool, asset in (("opengrep", "og"), ("osv-scanner", "osv")):
        for key in ("linux_arm64", "linux_x64"):
            version = "v1.2.3" if tool == "opengrep" else "v2.0.0"
            name = "og_x86" if (tool, key) == ("opengrep", KEY) else f"{asset}_{key}"
            lines.append(f"{tool} {version} {key} {name} {sha(GOOD_BYTES)}")
    pins = tmp_path / "pins.txt"
    pins.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return tools, pins, binary


def refuse(tools: Path, pins: Path, match: str, tool: str = "opengrep") -> str:
    """verified_copy must raise SecurityError matching `match` and never hand out a path; returns the message."""
    with (
        pytest.raises(common.SecurityError, match=match) as info,
        common.verified_copy(tool, tools=tools, pins=pins, key=KEY),
    ):
        pytest.fail("a binary that fails the check must not be handed out")
    return str(info.value)


def test_verified_copy_yields_a_private_executable_copy(tmp_path: Path) -> None:
    tools, pins, binary = setup_cache(tmp_path)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        assert copy != binary
        assert copy.read_bytes() == GOOD_BYTES
        assert stat.S_IMODE(copy.parent.stat().st_mode) == 0o700
        assert copy.stat().st_mode & stat.S_IXUSR
        assert not copy.stat().st_mode & (stat.S_IWGRP | stat.S_IWOTH | stat.S_IROTH)


def test_verified_copy_removes_its_directory_on_exit_and_on_error(tmp_path: Path) -> None:
    tools, pins, _ = setup_cache(tmp_path)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        workdir = copy.parent
    assert not workdir.exists()
    with pytest.raises(RuntimeError), common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        workdir = copy.parent
        raise RuntimeError("scanner crashed")
    assert not workdir.exists()


def test_verified_copy_rejects_a_changed_cache_file(tmp_path: Path) -> None:
    tools, pins, _ = setup_cache(tmp_path, OTHER_BYTES)
    message = refuse(tools, pins, sha(GOOD_BYTES))
    assert sha(OTHER_BYTES) in message


def test_verified_copy_rejects_a_binary_that_changed_after_the_fetch(tmp_path: Path) -> None:
    tools, pins, binary = setup_cache(tmp_path)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY):
        pass
    binary.write_bytes(GOOD_BYTES + b"# appended later\n")
    refuse(tools, pins, "sha256")


def test_verified_copy_cleans_up_after_a_hash_mismatch(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    tools, pins, _ = setup_cache(tmp_path, OTHER_BYTES)
    made: list[Path] = []
    real_mkdtemp = tempfile.mkdtemp

    def spy(*args: str, **kwargs: str) -> str:
        path = real_mkdtemp(*args, **kwargs)
        made.append(Path(path))
        return path

    monkeypatch.setattr(tempfile, "mkdtemp", spy)
    with pytest.raises(common.SecurityError), common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY):
        pytest.fail("unreachable")
    assert len(made) == 1
    assert not made[0].exists()


def test_a_cache_file_swapped_after_the_copy_is_not_what_runs(tmp_path: Path) -> None:
    tools, pins, binary = setup_cache(tmp_path)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        binary.write_bytes(OTHER_BYTES)
        assert copy.read_bytes() == GOOD_BYTES
        assert sha(copy.read_bytes()) == sha(GOOD_BYTES)


def test_the_copy_is_hashed_not_the_cache_path(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    """A swap that lands during the copy leaves a good cache file and a bad copy: the bad copy is refused."""
    tools, pins, _ = setup_cache(tmp_path)
    real_copy: Callable[[Path, Path], object] = shutil.copyfile

    def copy_then_corrupt(src: Path, dst: Path) -> object:
        result = real_copy(src, dst)
        Path(dst).write_bytes(OTHER_BYTES)
        return result

    monkeypatch.setattr(shutil, "copyfile", copy_then_corrupt)
    refuse(tools, pins, "sha256")


def test_verified_copy_asks_for_the_fetch_step_when_the_cache_is_empty(tmp_path: Path) -> None:
    tools, pins, binary = setup_cache(tmp_path)
    binary.unlink()
    refuse(tools, pins, "make security-fetch")


def test_verified_copy_refuses_a_symlink_in_the_cache(tmp_path: Path) -> None:
    tools, pins, binary = setup_cache(tmp_path)
    real = tmp_path / "real_binary"
    real.write_bytes(GOOD_BYTES)
    binary.unlink()
    binary.symlink_to(real)
    refuse(tools, pins, "regular file")


def test_verified_copy_refuses_a_directory_in_the_cache(tmp_path: Path) -> None:
    tools, pins, binary = setup_cache(tmp_path)
    binary.unlink()
    binary.mkdir()
    refuse(tools, pins, "regular file")


def test_verified_copy_rejects_a_tool_without_a_pin(tmp_path: Path) -> None:
    tools, pins, _ = setup_cache(tmp_path)
    refuse(tools, pins, "no pin for trivy", "trivy")


def test_verified_copy_picks_the_asset_of_the_requested_platform(tmp_path: Path) -> None:
    tools, pins, _ = setup_cache(tmp_path)
    arm = tools / "opengrep" / "v1.2.3" / "og_linux_arm64"
    arm.write_bytes(GOOD_BYTES)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key="linux_arm64") as copy:
        assert copy.name == "og_linux_arm64"
