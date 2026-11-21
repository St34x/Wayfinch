# SPDX-License-Identifier: Apache-2.0
"""The gate of the real-opengrep SAST tests (T1.208e item 3): the pinned opengrep binary absent -> skip with a reason
naming the path and `make security-fetch`; absent and SCA_REAL_REQUIRED=1 -> fail on setup; present -> run. A tree
without `.local/tools` runs `make test-security` with skips for the real-tool tests and no failure."""

import os
import re
import subprocess
import sys
from collections.abc import Mapping
from pathlib import Path

import common
import pytest
import real_tools

KEY = "linux_x64"
PIN = common.read_pins(common.PINS_FILE)[("opengrep", KEY)]
REQUIRED = {"SCA_REAL_REQUIRED": "1"}
SAST_FILES = sorted(str(path) for path in Path(__file__).parent.glob("test_sast_*.py"))


def outcome(tools: Path, env: Mapping[str, str], needs: tuple[str, ...], key: str = KEY) -> tuple[str, str]:
    """("skip" | "fail" | "run", message) of the gate for `needs`, as a value so a wrong outcome is a red assert."""
    try:
        real_tools.gate(tools, env, key, needs)
    except pytest.skip.Exception as exc:
        return "skip", str(exc)
    except pytest.fail.Exception as exc:
        return "fail", str(exc)
    return "run", ""


def provision_opengrep(tools: Path) -> None:
    path = tools / PIN.tool / PIN.version / PIN.asset
    path.parent.mkdir(parents=True)
    path.write_bytes(b"x")


def test_no_opengrep_skips_naming_the_path_and_the_command(tmp_path: Path) -> None:
    kind, reason = outcome(tmp_path, {}, real_tools.SAST_TOOLS)
    assert kind == "skip"
    assert str(tmp_path / "opengrep" / PIN.version / PIN.asset) in reason
    assert "make security-fetch" in reason and "tools/security/README.md" in reason
    assert "SCA_REAL_REQUIRED=1" in reason
    assert "osv" not in reason  # the SAST tests do not need the scanner or the database


def test_no_opengrep_and_required_fails_never_skips(tmp_path: Path) -> None:
    kind, reason = outcome(tmp_path, REQUIRED, real_tools.SAST_TOOLS)
    assert kind == "fail"
    assert "SCA_REAL_REQUIRED=1" in reason and "make security-fetch" in reason and PIN.asset in reason


@pytest.mark.parametrize("env", [{}, REQUIRED])
def test_the_opengrep_binary_alone_is_enough_for_the_sast_tests(tmp_path: Path, env: dict[str, str]) -> None:
    provision_opengrep(tmp_path)
    assert outcome(tmp_path, env, real_tools.SAST_TOOLS) == ("run", "")


def test_the_opengrep_binary_does_not_satisfy_the_sca_gate(tmp_path: Path) -> None:
    provision_opengrep(tmp_path)
    kind, reason = outcome(tmp_path, {}, real_tools.SCA_TOOLS)
    assert kind == "skip" and "manifest.txt" in reason and PIN.asset not in reason


def test_an_unsupported_platform_is_a_missing_opengrep_not_a_crash(tmp_path: Path) -> None:
    kind, reason = outcome(tmp_path, {}, real_tools.SAST_TOOLS, "plan9_mips")
    assert kind == "skip" and "plan9_mips" in reason


def test_a_skip_and_a_failure_name_the_kind_of_tool_that_is_absent(tmp_path: Path) -> None:
    """D208e-2: the SAST gate says opengrep, the SCA gate says scanner and database; neither names the other."""
    _, sast_skip = outcome(tmp_path, {}, real_tools.SAST_TOOLS)
    _, sast_fail = outcome(tmp_path, REQUIRED, real_tools.SAST_TOOLS)
    _, sca_skip = outcome(tmp_path, {}, real_tools.SCA_TOOLS)
    _, sca_fail = outcome(tmp_path, REQUIRED, real_tools.SCA_TOOLS)
    assert sast_skip.startswith("the real opengrep binary is absent: ")
    assert sast_fail.startswith("SCA_REAL_REQUIRED=1 but the real opengrep binary is absent: ")
    assert sca_skip.startswith("the real osv-scanner binary or OSV database is absent: ")
    assert sca_fail.startswith("SCA_REAL_REQUIRED=1 but the real osv-scanner binary or OSV database is absent: ")


def test_no_sast_test_calls_the_gate_inside_its_body() -> None:
    """D208e-1: a SAST test that runs the binary says so with the `real_opengrep` fixture, never by a call that only
    one parametrised variant reaches (a variant added later would run the binary ungated)."""
    for name in SAST_FILES:
        assert "real_tools.require(" not in Path(name).read_text(encoding="utf-8"), name


def run_sast_tests_without_tools(tmp: Path, required: bool) -> subprocess.CompletedProcess[str]:
    """The SAST test files in a child pytest whose tools directory is empty (a fresh ARM runner)."""
    env = {k: v for k, v in os.environ.items() if k not in ("SCA_REAL_REQUIRED", "SECURITY_TOOLS_DIR")}
    (tmp / "tools").mkdir()
    env["SECURITY_TOOLS_DIR"] = str(tmp / "tools")
    if required:
        env["SCA_REAL_REQUIRED"] = "1"
    argv = [
        sys.executable, "-m", "pytest", f"--basetemp={tmp / 'base'}", "--rootdir", str(common.REPO),
        "-o", "pythonpath=tools/security", "-q", "-p", "no:cacheprovider", *SAST_FILES,
    ]  # fmt: skip
    return subprocess.run(argv, cwd=common.REPO, env=env, capture_output=True, text=True, timeout=300, check=False)


def count(word: str, out: str) -> int:
    found = re.search(rf"(\d+) {word}", out.splitlines()[-1])
    return int(found[1]) if found else 0


def test_a_tool_less_tree_skips_every_real_opengrep_test_and_fails_none(tmp_path: Path) -> None:
    run_dir = tmp_path / "a"
    run_dir.mkdir()
    done = run_sast_tests_without_tools(run_dir, required=False)
    assert done.returncode == 0, done.stdout[-1500:]
    assert count("skipped", done.stdout) >= 20 and count("failed", done.stdout) == 0, done.stdout[-500:]


def test_a_tool_less_tree_with_the_variable_set_fails_the_same_tests_on_setup(tmp_path: Path) -> None:
    (tmp_path / "a").mkdir()
    (tmp_path / "b").mkdir()
    skipped = count("skipped", run_sast_tests_without_tools(tmp_path / "a", required=False).stdout)
    done = run_sast_tests_without_tools(tmp_path / "b", required=True)
    assert done.returncode != 0
    # a gate failure is a setup error, or a failure inside the test body
    outcomes = count("error", done.stdout) + count("failed", done.stdout)
    assert outcomes == skipped > 0, done.stdout[-500:]
    assert "make security-fetch" in done.stdout
