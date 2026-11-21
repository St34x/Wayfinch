# SPDX-License-Identifier: Apache-2.0
"""Tests of common.platform_key, common.tools_dir and common.read_pins (same validation as fetch.sh)."""

import os
from pathlib import Path

import common
import pytest

SHA = "a1" * 32
GOOD = [
    f"opengrep v1.2.3 linux_arm64 og_arm {SHA}",
    f"opengrep v1.2.3 linux_x64 og_x86 {SHA}",
    f"osv-scanner v2.0.0 linux_arm64 osv_arm {SHA}",
    f"osv-scanner v2.0.0 linux_x64 osv_x86 {SHA}",
]


def pins_file(tmp_path: Path, lines: list[str]) -> Path:
    path = tmp_path / "pins.txt"
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return path


@pytest.mark.parametrize(
    ("machine", "key"),
    [("x86_64", "linux_x64"), ("amd64", "linux_x64"), ("aarch64", "linux_arm64"), ("arm64", "linux_arm64")],
)
def test_platform_key_maps_both_linux_cpus(machine: str, key: str) -> None:
    assert common.platform_key("Linux", machine) == key


@pytest.mark.parametrize(
    ("system", "machine"), [("Darwin", "arm64"), ("Windows", "AMD64"), ("Linux", "riscv64"), ("", "")]
)
def test_platform_key_rejects_an_unsupported_platform(system: str, machine: str) -> None:
    with pytest.raises(common.SecurityError, match="no pin for"):
        common.platform_key(system, machine)


def test_platform_key_defaults_to_this_machine() -> None:
    uname = os.uname()
    if uname.sysname == "Linux" and uname.machine in {"x86_64", "aarch64"}:
        assert common.platform_key() in {"linux_x64", "linux_arm64"}
    else:
        with pytest.raises(common.SecurityError):
            common.platform_key()


def test_exit_constants_follow_the_gate_contract() -> None:
    assert (common.EXIT_OK, common.EXIT_FINDING, common.EXIT_ERROR) == (0, 1, 2)
    assert issubclass(common.SecurityError, Exception)


def test_tools_dir_prefers_the_environment_variable(tmp_path: Path) -> None:
    assert common.tools_dir(tmp_path, {"SECURITY_TOOLS_DIR": "/somewhere/else"}) == Path("/somewhere/else")


@pytest.mark.parametrize("env", [{}, {"SECURITY_TOOLS_DIR": ""}])
def test_tools_dir_falls_back_to_the_local_cache_of_the_repo(tmp_path: Path, env: dict[str, str]) -> None:
    assert common.tools_dir(tmp_path, env) == tmp_path / ".local" / "tools"


def test_read_pins_returns_every_tool_and_platform(tmp_path: Path) -> None:
    pins = common.read_pins(pins_file(tmp_path, ["# comment", "", *GOOD, "   # indented comment"]))
    assert set(pins) == {
        ("opengrep", "linux_arm64"),
        ("opengrep", "linux_x64"),
        ("osv-scanner", "linux_arm64"),
        ("osv-scanner", "linux_x64"),
    }
    assert pins[("opengrep", "linux_x64")] == common.Pin("opengrep", "v1.2.3", "linux_x64", "og_x86", SHA)


def test_read_pins_reads_the_committed_file() -> None:
    pins = common.read_pins()
    for tool in ("opengrep", "osv-scanner"):
        for key in ("linux_arm64", "linux_x64"):
            assert (tool, key) in pins


@pytest.mark.parametrize(
    ("bad", "message"),
    [
        (f"opengrep v1.2.3 linux_x64 og_x86 {SHA}", "duplicate"),
        (f"opengrep v1.2.3 linux_x64 og_x86 {SHA[:63]}", "64"),
        (f"opengrep v1.2.3 linux_x64 og_x86 {SHA.upper()}", "64"),
        (f"opengrep v1.2.3 linux_x64 og_x86 {SHA[:63]}g", "64"),
        (f"trivy v1.2.3 linux_x64 trivy_x86 {SHA}", "unknown tool"),
        (f"osv-scanner v2.0.0 darwin_arm64 osv_mac {SHA}", "unknown platform"),
        (f"osv-scanner 2.0.0 linux_x64 osv_other {SHA}", "bad version"),
        (f"osv-scanner v2.0.0 linux_x64 ../osv_other {SHA}", "bad asset"),
        ("osv-scanner v2.0.0 linux_x64 osv_other", "5 columns"),
        (f"osv-scanner v2.0.0 linux_x64 osv_other {SHA} extra", "5 columns"),
    ],
)
def test_read_pins_rejects_a_bad_line(tmp_path: Path, bad: str, message: str) -> None:
    with pytest.raises(common.SecurityError, match=message):
        common.read_pins(pins_file(tmp_path, [*GOOD, bad]))


def test_read_pins_rejects_two_versions_of_one_tool(tmp_path: Path) -> None:
    lines = [GOOD[0], GOOD[1].replace("v1.2.3", "v1.2.4"), *GOOD[2:]]
    with pytest.raises(common.SecurityError, match="two versions"):
        common.read_pins(pins_file(tmp_path, lines))


@pytest.mark.parametrize("missing", [0, 1, 2, 3])
def test_read_pins_rejects_a_tool_missing_a_platform(tmp_path: Path, missing: int) -> None:
    lines = [line for index, line in enumerate(GOOD) if index != missing]
    with pytest.raises(common.SecurityError, match="needs a linux_arm64 and a linux_x64"):
        common.read_pins(pins_file(tmp_path, lines))


def test_read_pins_rejects_a_missing_file(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="pins"):
        common.read_pins(tmp_path / "absent.txt")


def test_read_pins_rejects_a_file_without_pins(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="needs a linux_arm64 and a linux_x64"):
        common.read_pins(pins_file(tmp_path, ["# only a comment"]))
