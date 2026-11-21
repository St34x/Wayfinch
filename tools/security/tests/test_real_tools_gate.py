# SPDX-License-Identifier: Apache-2.0
"""The gate of the real-binary SCA tests (T1.208d fix 2): scanner binary or database manifest absent -> skip with a
reason naming the path and the provisioning command; absent and SCA_REAL_REQUIRED=1 -> fail; present -> run."""

from collections.abc import Mapping
from pathlib import Path

import common
import pytest
import real_tools

KEY = "linux_x64"
PIN = common.read_pins(common.PINS_FILE)[("osv-scanner", KEY)]
REQUIRED = {"SCA_REAL_REQUIRED": "1"}


def outcome(tools: Path, env: Mapping[str, str], key: str = KEY) -> tuple[str, str]:
    """("skip" | "fail" | "run", message): the gate's outcome as a value, so a wrong outcome is a red assert."""
    try:
        real_tools.gate(tools, env, key)
    except pytest.skip.Exception as exc:
        return "skip", str(exc)
    except pytest.fail.Exception as exc:
        return "fail", str(exc)
    return "run", ""


def provision(tools: Path, *, binary: bool = True, manifest: bool = True) -> None:
    if binary:
        path = tools / PIN.tool / PIN.version / PIN.asset
        path.parent.mkdir(parents=True)
        path.write_bytes(b"x")
    if manifest:
        (tools / "osv-db").mkdir()
        (tools / "osv-db" / "manifest.txt").write_text("fetched_utc=2026-10-30\n", encoding="utf-8")


def test_nothing_provisioned_skips_naming_both_paths_and_the_command(tmp_path: Path) -> None:
    kind, reason = outcome(tmp_path, {})
    assert kind == "skip"
    assert str(tmp_path / "osv-scanner" / PIN.version / PIN.asset) in reason
    assert str(tmp_path / "osv-db" / "manifest.txt") in reason
    assert "make security-fetch" in reason and "tools/security/README.md" in reason
    assert "SCA_REAL_REQUIRED=1" in reason


@pytest.mark.parametrize("what", ["binary", "manifest"])
def test_one_part_missing_skips_and_names_only_that_part(tmp_path: Path, what: str) -> None:
    provision(tmp_path, binary=what != "binary", manifest=what != "manifest")
    kind, reason = outcome(tmp_path, {})
    assert kind == "skip"
    assert ("manifest.txt" in reason) == (what == "manifest")
    assert (PIN.asset in reason) == (what == "binary")


@pytest.mark.parametrize("what", ["nothing", "binary", "manifest"])
def test_absent_and_required_fails_never_skips(tmp_path: Path, what: str) -> None:
    provision(tmp_path, binary=what == "manifest", manifest=what == "binary")
    kind, reason = outcome(tmp_path, REQUIRED)
    assert kind == "fail"
    assert "SCA_REAL_REQUIRED=1" in reason and "make security-fetch" in reason


@pytest.mark.parametrize("value", ["", "0", "yes", "true"])
def test_only_the_value_1_makes_the_tools_required(tmp_path: Path, value: str) -> None:
    assert outcome(tmp_path, {"SCA_REAL_REQUIRED": value})[0] == "skip"


@pytest.mark.parametrize("env", [{}, REQUIRED])
def test_everything_provisioned_runs_the_test(tmp_path: Path, env: dict[str, str]) -> None:
    provision(tmp_path)
    assert outcome(tmp_path, env) == ("run", "")


def test_an_unsupported_platform_is_a_missing_binary_not_a_crash(tmp_path: Path) -> None:
    provision(tmp_path, binary=False)
    kind, reason = outcome(tmp_path, {}, "plan9_mips")
    assert kind == "skip" and "plan9_mips" in reason


def test_the_real_sca_test_files_use_the_gate_and_no_other_skip() -> None:
    here = Path(__file__).parent
    for name in ("test_sca_real.py", "test_sca_real_binary_edges.py"):
        text = (here / name).read_text(encoding="utf-8")
        assert "real_tools.require()" in text and 'usefixtures("real_sca_tools")' in text, name
        assert "skipif" not in text and "pytest.skip" not in text, name
