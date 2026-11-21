# SPDX-License-Identifier: Apache-2.0
"""verified_copy: every OSError of the copy steps is a SecurityError (exit 2), the execute bit is set only after the
hash matched, and the override parameters are keyword-only."""

import hashlib
import shutil
import stat
from pathlib import Path
from typing import Any

import common
import pytest

GOOD = b"#!/bin/sh\necho scanner\n"
KEY = "linux_x64"
SHA = hashlib.sha256(GOOD).hexdigest()


def cache(tmp_path: Path, digest: str = SHA) -> tuple[Path, Path]:
    tools = tmp_path / "tools"
    binary = tools / "opengrep" / "v1.2.3" / "og_x86"
    binary.parent.mkdir(parents=True)
    binary.write_bytes(GOOD)
    lines = [f"opengrep v1.2.3 linux_arm64 og_arm {digest}", f"opengrep v1.2.3 linux_x64 og_x86 {digest}"]
    lines += [f"osv-scanner v2.0.0 {key} osv_{key} {digest}" for key in ("linux_arm64", "linux_x64")]
    pins = tmp_path / "pins.txt"
    pins.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return tools, pins


def attempt(tools: Path, pins: Path) -> Path:
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        return copy


def test_a_failing_copyfile_is_a_security_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    tools, pins = cache(tmp_path)

    def no_space(*args: object, **kwargs: object) -> None:
        raise OSError(28, "No space left on device")

    monkeypatch.setattr(shutil, "copyfile", no_space)
    with pytest.raises(common.SecurityError, match="No space left"):
        attempt(tools, pins)


def test_a_failing_chmod_is_a_security_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    tools, pins = cache(tmp_path)

    def refuse(self: Path, mode: int) -> None:
        raise PermissionError(1, "Operation not permitted")

    monkeypatch.setattr(Path, "chmod", refuse)
    with pytest.raises(common.SecurityError, match="Operation not permitted"):
        attempt(tools, pins)


def test_a_failing_chmod_leaves_no_temp_dir_behind(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    tools, pins = cache(tmp_path)
    scratch = tmp_path / "scratch"
    scratch.mkdir()
    monkeypatch.setenv("TMPDIR", str(scratch))
    monkeypatch.setattr("tempfile.tempdir", None)

    def refuse(self: Path, mode: int) -> None:
        raise PermissionError(1, "Operation not permitted")

    monkeypatch.setattr(Path, "chmod", refuse)
    with pytest.raises(common.SecurityError):
        attempt(tools, pins)
    assert list(scratch.iterdir()) == []


def test_the_copy_is_executable_by_the_owner_only_and_not_writable(tmp_path: Path) -> None:
    tools, pins = cache(tmp_path)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        assert stat.S_IMODE(copy.stat().st_mode) == 0o500


def test_the_execute_bit_is_not_set_before_the_hash_matched(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    tools, pins = cache(tmp_path, digest="0" * 64)
    chmods: list[tuple[str, int]] = []
    real = Path.chmod

    def record(self: Path, mode: int) -> None:
        chmods.append((self.name, mode))
        real(self, mode)

    monkeypatch.setattr(Path, "chmod", record)
    with pytest.raises(common.SecurityError, match="does not match the pin"):
        attempt(tools, pins)
    assert [name for name, _ in chmods if name == "og_x86"] == []  # the copy itself was never chmod'ed
    assert any(mode == stat.S_IRWXU for _, mode in chmods)  # only the private directory was


def test_the_override_parameters_are_keyword_only(tmp_path: Path) -> None:
    tools, pins = cache(tmp_path)
    positional: Any = common.verified_copy  # called with the wrong shape on purpose
    with pytest.raises(TypeError), positional("opengrep", tools, pins, KEY):
        pass
