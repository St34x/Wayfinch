# SPDX-License-Identifier: Apache-2.0
"""Failure paths of common.verified_copy and read_pins that the happy-path tests leave out: unreadable, empty and odd
cache files, a missing cache directory, pins files that are not text, a temp dir that cannot be made."""

import hashlib
import os
import stat
import tempfile
from pathlib import Path

import common
import pytest

GOOD = b"#!/bin/sh\necho scanner\n"
KEY = "linux_x64"
SHA = hashlib.sha256(GOOD).hexdigest()


def cache(tmp_path: Path, data: bytes = GOOD, digest: str = SHA) -> tuple[Path, Path, Path]:
    """(tools dir, pins file, cached opengrep binary) with a pin of `digest` for every tool and platform."""
    tools = tmp_path / "tools"
    binary = tools / "opengrep" / "v1.2.3" / "og_x86"
    binary.parent.mkdir(parents=True)
    binary.write_bytes(data)
    lines = [f"opengrep v1.2.3 linux_arm64 og_arm {digest}", f"opengrep v1.2.3 linux_x64 og_x86 {digest}"]
    lines += [f"osv-scanner v2.0.0 {key} osv_{key} {digest}" for key in ("linux_arm64", "linux_x64")]
    pins = tmp_path / "pins.txt"
    pins.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return tools, pins, binary


def attempt(tools: Path, pins: Path) -> Path:
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        return copy


def skip_if_root() -> None:
    if os.geteuid() == 0:
        pytest.skip("file permissions do not stop root")


def test_an_empty_cache_file_does_not_match_a_pin_of_real_bytes(tmp_path: Path) -> None:
    tools, pins, _ = cache(tmp_path, b"")
    with pytest.raises(common.SecurityError, match="does not match the pin"):
        attempt(tools, pins)


def test_an_empty_cache_file_is_accepted_only_when_the_pin_is_the_hash_of_nothing(tmp_path: Path) -> None:
    tools, pins, _ = cache(tmp_path, b"", hashlib.sha256(b"").hexdigest())
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        assert copy.read_bytes() == b""


def test_a_missing_tools_directory_asks_for_the_fetch_step(tmp_path: Path) -> None:
    _, pins, _ = cache(tmp_path)
    with pytest.raises(common.SecurityError, match="make security-fetch"):
        attempt(tmp_path / "no-such-dir", pins)


def test_a_dangling_symlink_in_the_cache_is_refused_not_reported_as_missing_bytes(tmp_path: Path) -> None:
    tools, pins, binary = cache(tmp_path)
    binary.unlink()
    binary.symlink_to(tmp_path / "gone")
    with pytest.raises(common.SecurityError, match="regular file"):
        attempt(tools, pins)


def test_a_symlinked_tool_directory_still_hashes_the_copy_against_the_pin(tmp_path: Path) -> None:
    """The directory above the binary may be a link; the bytes that run are still checked."""
    tools, pins, binary = cache(tmp_path, b"tampered")
    link = tmp_path / "linked-tools"
    link.symlink_to(tools)
    assert binary.exists()
    with pytest.raises(common.SecurityError, match="does not match the pin"):
        attempt(link, pins)


def test_an_unreadable_cache_file_is_a_security_error(tmp_path: Path) -> None:
    """The runners turn SecurityError into exit 2; an escaping PermissionError would end as Python's exit 1."""
    skip_if_root()
    tools, pins, binary = cache(tmp_path)
    binary.chmod(0)
    try:
        with pytest.raises(common.SecurityError):
            attempt(tools, pins)
    finally:
        binary.chmod(stat.S_IRUSR | stat.S_IWUSR)


def test_an_unreadable_tool_directory_is_a_security_error(tmp_path: Path) -> None:
    skip_if_root()
    tools, pins, binary = cache(tmp_path)
    binary.parent.chmod(0)
    try:
        with pytest.raises(common.SecurityError):
            attempt(tools, pins)
    finally:
        binary.parent.chmod(stat.S_IRWXU)


def test_a_cache_file_with_mode_0600_is_copied_and_runnable(tmp_path: Path) -> None:
    """fetch.sh leaves a cached binary at 0600 (README, T1.208a); the private copy is made executable."""
    tools, pins, binary = cache(tmp_path)
    binary.chmod(0o600)
    with common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY) as copy:
        assert stat.S_IMODE(copy.stat().st_mode) == 0o500


def test_a_temp_dir_that_cannot_be_made_is_a_security_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    tools, pins, _ = cache(tmp_path)

    def no_space(*args: str, **kwargs: str) -> str:
        raise OSError(28, "No space left on device")

    monkeypatch.setattr(tempfile, "mkdtemp", no_space)
    with pytest.raises(common.SecurityError):
        attempt(tools, pins)


def test_the_environment_override_names_the_tools_directory_that_is_used(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    tools, pins, _ = cache(tmp_path)
    monkeypatch.setenv("SECURITY_TOOLS_DIR", str(tools))
    with common.verified_copy("opengrep", pins=pins, key=KEY) as copy:
        assert copy.read_bytes() == GOOD
    monkeypatch.setenv("SECURITY_TOOLS_DIR", str(tmp_path / "elsewhere"))
    with pytest.raises(common.SecurityError, match="make security-fetch"):
        attempt(tmp_path / "elsewhere", pins)


def test_a_pin_for_the_other_platform_is_not_used(tmp_path: Path) -> None:
    """Only the x64 asset is cached; asking for arm64 must not fall back to it."""
    tools, pins, _ = cache(tmp_path)
    with (
        pytest.raises(common.SecurityError, match="make security-fetch"),
        common.verified_copy("opengrep", tools=tools, pins=pins, key="linux_arm64"),
    ):
        pytest.fail("the arm64 asset is not cached")


def test_an_unknown_platform_key_has_no_pin(tmp_path: Path) -> None:
    tools, pins, _ = cache(tmp_path)
    with (
        pytest.raises(common.SecurityError, match="no pin for opengrep on darwin_arm64"),
        common.verified_copy("opengrep", tools=tools, pins=pins, key="darwin_arm64"),
    ):
        pytest.fail("no pin")


def test_a_pins_file_that_is_a_directory_is_a_security_error(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="pins"):
        common.read_pins(tmp_path)


def test_a_pins_file_that_is_not_utf8_is_a_security_error(tmp_path: Path) -> None:
    path = tmp_path / "pins.txt"
    path.write_bytes(b"opengrep v1.2.3 linux_x64 og \xff\xfe\n")
    with pytest.raises(common.SecurityError, match="pins"):
        common.read_pins(path)


def test_pins_with_windows_line_endings_are_refused_like_fetch_sh_does(tmp_path: Path) -> None:
    """awk keeps the CR in the last column ($5 is 65 long), so fetch.sh exits 2; read_pins must agree."""
    tools, pins, _ = cache(tmp_path)
    pins.write_bytes(pins.read_bytes().replace(b"\n", b"\r\n"))
    with pytest.raises(common.SecurityError, match="sha256 must be 64"):
        common.read_pins(pins)
    with pytest.raises(common.SecurityError, match="sha256 must be 64"):
        attempt(tools, pins)


def test_a_trailing_comment_on_a_pin_line_is_refused_like_fetch_sh_does(tmp_path: Path) -> None:
    _, pins, _ = cache(tmp_path)
    pins.write_text(pins.read_text(encoding="utf-8").replace("og_x86 ", "og_x86 # note ", 1), encoding="utf-8")
    with pytest.raises(common.SecurityError, match="5 columns|64"):
        common.read_pins(pins)


def test_a_pin_digest_of_all_zeros_is_well_formed_but_matches_nothing(tmp_path: Path) -> None:
    tools, pins, _ = cache(tmp_path, GOOD, "0" * 64)
    with pytest.raises(common.SecurityError, match="does not match the pin"):
        attempt(tools, pins)


def test_two_pins_for_one_tool_at_two_platforms_may_use_the_same_asset_name_only_per_platform(tmp_path: Path) -> None:
    """Same asset name on both platforms is legal (the key is tool + platform)."""
    _, pins, _ = cache(tmp_path)
    pins.write_text(pins.read_text(encoding="utf-8").replace("og_arm", "og_x86"), encoding="utf-8")
    assert common.read_pins(pins)[("opengrep", "linux_arm64")].asset == "og_x86"
