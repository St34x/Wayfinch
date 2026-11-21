# SPDX-License-Identifier: Apache-2.0
"""Tests of common.child_env (from-scratch scanner environment) and common.run_tool (fixed argv, no shell)."""

import os
import sys
import time
from pathlib import Path

import common
import pytest

DESIGN_KEYS = {
    "PATH",
    "HOME",
    "XDG_CACHE_HOME",
    "XDG_CONFIG_HOME",
    "XDG_DATA_HOME",
    "XDG_STATE_HOME",
    "SEMGREP_SEND_METRICS",
    "SEMGREP_ENABLE_VERSION_CHECK",
    "OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY",
}


def test_child_env_has_every_key_the_scanners_need(tmp_path: Path) -> None:
    env = common.child_env(tmp_path / "work", tmp_path / "db")
    assert set(env) == DESIGN_KEYS


def test_child_env_turns_telemetry_and_version_checks_off(tmp_path: Path) -> None:
    env = common.child_env(tmp_path / "work", tmp_path / "db")
    assert env["SEMGREP_SEND_METRICS"] == "off"
    assert env["SEMGREP_ENABLE_VERSION_CHECK"] == "0"
    assert env["PATH"] == "/usr/bin:/bin"


def test_child_env_points_home_and_xdg_into_the_work_dir_and_the_db_cache_at_the_db(tmp_path: Path) -> None:
    work = tmp_path / "work"
    env = common.child_env(work, tmp_path / "db")
    for key in ("HOME", "XDG_CACHE_HOME", "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_STATE_HOME"):
        assert Path(env[key]).is_relative_to(work), key
    assert env["OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY"] == str(tmp_path / "db")


def test_child_env_inherits_nothing_from_the_caller(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    planted = {
        "GITHUB_TOKEN": "ghp_not_a_real_token",
        "HTTPS_PROXY": "http://proxy.invalid:3128",
        "LD_PRELOAD": "shim.so",
        "SEMGREP_APP_TOKEN": "not-a-token",
        "OSV_SCANNER_ANYTHING": "x",
    }
    for name, value in planted.items():
        monkeypatch.setenv(name, value)
    monkeypatch.setenv("PATH", "/opt/evil/bin")
    monkeypatch.setenv("HOME", "/srv/evil-home")
    env = common.child_env(tmp_path / "work", tmp_path / "db")
    assert not set(planted) & set(env)
    assert set(env) == DESIGN_KEYS
    assert "/opt/evil" not in "".join(env.values())
    assert "/srv/evil-home" not in "".join(env.values())


def test_child_env_returns_a_fresh_mapping_each_call(tmp_path: Path) -> None:
    first = common.child_env(tmp_path / "work", tmp_path / "db")
    first["PATH"] = "/changed"
    assert common.child_env(tmp_path / "work", tmp_path / "db")["PATH"] == "/usr/bin:/bin"


def test_run_tool_returns_output_and_the_exit_code() -> None:
    result = common.run_tool(
        [sys.executable, "-c", "print('out'); import sys; sys.stderr.write('err')"], os.environ, 30
    )
    assert (result.returncode, result.stdout.strip(), result.stderr) == (0, "out", "err")


def test_run_tool_surfaces_a_non_zero_exit_to_the_caller() -> None:
    result = common.run_tool([sys.executable, "-c", "raise SystemExit(3)"], os.environ, 30)
    assert result.returncode == 3


def test_run_tool_gives_the_child_only_the_environment_it_is_handed() -> None:
    code = "import os; print(sorted(k for k in os.environ if k.startswith('ONLY_')), 'HOME' in os.environ)"
    result = common.run_tool([sys.executable, "-c", code], {"ONLY_THIS": "1"}, 30)
    assert result.stdout.strip() == "['ONLY_THIS'] False"


def test_run_tool_turns_a_timeout_into_an_error_and_stops_the_child(tmp_path: Path) -> None:
    marker = tmp_path / "survived"
    code = f"import time, pathlib; time.sleep(3); pathlib.Path({str(marker)!r}).write_text('x')"
    started = time.monotonic()
    with pytest.raises(common.SecurityError, match="timed out"):
        common.run_tool([sys.executable, "-c", code], os.environ, 0.5)
    assert time.monotonic() - started < 2.5
    time.sleep(3.2)
    assert not marker.exists()


def test_run_tool_reports_a_missing_program_as_an_error(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="cannot run"):
        common.run_tool([str(tmp_path / "absent")], {}, 5)


def test_run_tool_starts_no_shell(tmp_path: Path) -> None:
    marker = tmp_path / "marker"
    with pytest.raises(common.SecurityError, match="cannot run"):
        common.run_tool([f"true; touch {marker}"], {"PATH": "/usr/bin:/bin"}, 5)
    assert not marker.exists()


def test_run_tool_passes_shell_metacharacters_as_plain_arguments(tmp_path: Path) -> None:
    marker = tmp_path / "marker"
    argument = f"$(touch {marker}); `touch {marker}` | touch {marker}"
    result = common.run_tool([sys.executable, "-c", "import sys; print(sys.argv[1])", argument], os.environ, 30)
    assert result.stdout.strip() == argument
    assert not marker.exists()


def test_run_tool_refuses_an_empty_argv() -> None:
    with pytest.raises(common.SecurityError, match="empty"):
        common.run_tool([], {}, 5)


def test_run_tool_default_timeout_is_ten_minutes() -> None:
    assert common.RUN_TIMEOUT_S == 600
