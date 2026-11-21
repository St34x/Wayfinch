# SPDX-License-Identifier: Apache-2.0
"""``config check --live`` over a profile whose ``config.yaml`` is a FIFO, a directory, a device or huge (T1.328).

Hermes' own ``profiles_to_serve`` opens every profile's ``config.yaml`` with a blocking ``open()``, so a FIFO there
hung the check before our bounded read ran (KB hermes-profiles-to-serve-blocks-on-fifo-config). The check now
stats each profile config first and refuses with one error line, never calling Hermes. These rows run the real
CLI against the pinned Hermes (skipped without ``.local/venv314``) with a hard timeout: a regression fails the
test, it never hangs the suite.
"""

from __future__ import annotations

import resource
import subprocess
import tempfile
import time
from pathlib import Path

import pytest

from glasses import admin

from conftest import PLUGIN_ROOT
from test_config_check_live import WORKTREE, hermes_python, scratch_home
from test_hermes_config_reads_file_kinds import make_kind

TIMEOUT = 20  # seconds; the refusal takes about one
REFUSED = {
    "fifo": "not a regular file (FIFO)",
    "symlink-to-fifo": "not a regular file (FIFO)",
    "directory": "not a regular file (directory)",
    "dev-null": "not a regular file (character device)",
    "oversize": "larger than 1 MiB",
}


CHILD_MEMORY_LIMIT = 1 << 30  # bytes of address space for the CLI child (RLIMIT_AS)


def _limit_memory() -> None:
    resource.setrlimit(resource.RLIMIT_AS, (CHILD_MEMORY_LIMIT, CHILD_MEMORY_LIMIT))


def run_live_check(
    home: Path, tmp: str, launch: Path | None = None, extra_env: dict[str, str] | None = None
) -> tuple[subprocess.CompletedProcess[str], float]:
    """``config check --live --hermes-home <launch or home>`` under the pinned Hermes; *home* is the Hermes root.

    ``HERMES_MANAGED_DIR`` names a directory that does not exist (Hermes then has no managed scope), so no live test
    reads the real ``/etc/hermes/config.yaml`` of the host; *extra_env* may set it to a real scratch directory."""
    user_home = Path(tmp) / "user"
    user_home.mkdir()
    env = {
        "PATH": "/usr/bin:/bin",
        "HOME": str(user_home),
        "PYTHONPATH": str(PLUGIN_ROOT),
        "HERMES_MANAGED_DIR": str(Path(tmp) / "no-managed-scope"),
        **(extra_env or {}),
    }
    argv = [
        str(hermes_python()),
        "-m",
        "glasses.admin",
        "config",
        "check",
        "--live",
        "--hermes-home",
        str(launch or home),
    ]
    started = time.monotonic()
    try:  # RLIMIT_AS: a guard regression reading /dev/zero fails in the child, never eats the shared host's memory
        proc = subprocess.run(
            argv, cwd=tmp, env=env, capture_output=True, text=True, timeout=TIMEOUT, preexec_fn=_limit_memory
        )
    except subprocess.TimeoutExpired:
        pytest.fail(f"config check --live did not return within {TIMEOUT} s: a profile config.yaml blocked it")
    return proc, time.monotonic() - started


def add_profile(home: Path, name: str, kind: str) -> Path:
    """A profile ``<home>/profiles/<name>`` with an ``.env`` (its identity for Hermes) and a *kind* config.yaml."""
    profile = home / "profiles" / name
    profile.mkdir(parents=True, exist_ok=True)
    (profile / ".env").write_text("", encoding="utf-8")
    config = profile / "config.yaml"
    if config.exists() or config.is_symlink():
        config.unlink()
    make_kind(kind, config)
    return config


@pytest.mark.parametrize("profile", ["work", "other"], ids=["routed", "not-routed"])
@pytest.mark.parametrize("kind", sorted(REFUSED))
def test_a_special_profile_config_is_one_error_line_and_the_error_exit_in_time(kind, profile):
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        config = add_profile(home, profile, kind)
        proc, seconds = run_live_check(home, tmp)
        shown = str(config)
    lines = proc.stdout.splitlines()
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    assert lines[:1] == [f"error: hermes: {shown}: {REFUSED[kind]}"], proc.stdout
    assert len([line for line in lines if line.startswith("error:")]) == 1, proc.stdout
    assert lines[-1] == "config check: FAILED (1 error(s), 0 warning(s))", proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr and "venv" not in proc.stdout
    assert seconds < TIMEOUT


def test_a_fifo_config_in_a_directory_that_is_no_profile_is_not_refused():
    """Hermes lists a directory under ``profiles/`` only when a marker file is there; a FIFO ``config.yaml`` alone is
    none (``is_file()``), Hermes never opens it, so the check does not refuse it either."""
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        (home / "profiles" / "ghost-shell").mkdir()
        make_kind("fifo", home / "profiles" / "ghost-shell" / "config.yaml")
        proc, _seconds = run_live_check(home, tmp)
    assert "not a regular file" not in proc.stdout, proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr


def test_a_named_profile_as_launch_home_refuses_the_fifo_config_of_a_sibling_profile():
    """``--hermes-home <root>/profiles/work``: Hermes still opens ``<root>/profiles/*/config.yaml``, so the guard must
    list the profiles of the Hermes root, not of the home being checked (T1.328 round 1, REV SF-2)."""
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        work = home / "profiles" / "work"
        work.joinpath("config.yaml").write_text((home / "config.yaml").read_text(encoding="utf-8"), encoding="utf-8")
        config = add_profile(home, "other", "fifo")
        proc, seconds = run_live_check(home, tmp, launch=work)
        shown = str(config)
    lines = proc.stdout.splitlines()
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    assert lines[:1] == [f"error: hermes: {shown}: not a regular file (FIFO)"], proc.stdout
    assert len([line for line in lines if line.startswith("error:")]) == 1, proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr and seconds < TIMEOUT
