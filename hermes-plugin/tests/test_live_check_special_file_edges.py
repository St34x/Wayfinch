# SPDX-License-Identifier: Apache-2.0
"""QA of T1.328: ``config check --live`` over the special files the developer's tests do not name.

The real CLI runs against the pinned Hermes (skipped without ``.local/venv314``) with a hard subprocess timeout, so a
hang fails the test and never hangs the suite. Covered here: a FIFO root ``config.yaml``, a profile directory that is a
symlink to a directory holding a FIFO config, a sparse 3 GiB config, an unreadable (mode 000) config, a symlink loop,
a FIFO ``.env`` (plain and symlinked) of a routed and of a launch-home profile, and profile directories Hermes does
not list. A FIFO, a ``/dev/zero`` link or an oversize ``gateway.json`` in the launch home is one error line.
"""

from __future__ import annotations

import os
import tempfile
import time
from pathlib import Path

import pytest

from glasses import admin

import test_live_check_refuses_special_profile_config as refuses
from test_config_check_live import WORKTREE, scratch_home
from test_live_check_refuses_special_profile_config import add_profile, run_live_check

TIMEOUT = 12  # seconds; every refusal below takes about one


@pytest.fixture(autouse=True)
def short_timeout(monkeypatch):
    monkeypatch.setattr(refuses, "TIMEOUT", TIMEOUT)


def in_scratch(setup, launch_profile=None):
    """Run the live check over a scratch home after ``setup(home, tmp)``; returns ``(proc, home)``.

    *launch_profile*: launch from ``<home>/profiles/<name>`` (it gets the root's ``config.yaml``) instead of the root.
    """
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        launch = None
        if launch_profile:
            launch = home / "profiles" / launch_profile
            launch.joinpath("config.yaml").write_text(
                (home / "config.yaml").read_text(encoding="utf-8"), encoding="utf-8"
            )
        setup(home, Path(tmp))
        proc, _seconds = run_live_check(home, tmp, launch=launch)
        return proc, home


def error_lines(proc):
    return [line for line in proc.stdout.splitlines() if line.startswith("error:")]


def test_a_fifo_root_config_is_one_error_line_and_exit_2_in_time():
    def setup(home, _tmp):
        (home / "config.yaml").unlink()
        os.mkfifo(home / "config.yaml")

    proc, home = in_scratch(setup)
    assert proc.returncode == admin.EXIT_UNREADABLE, proc.stdout + proc.stderr[-1500:]
    assert proc.stdout.splitlines() == [f"error: {home}/config.yaml: not a regular file"], proc.stdout


def test_a_profile_directory_symlinked_to_a_directory_with_a_fifo_config_is_refused_under_the_link_name():
    def setup(home, tmp):
        other = tmp / "elsewhere"
        other.mkdir()
        (other / ".env").write_text("", encoding="utf-8")
        os.mkfifo(other / "config.yaml")
        (home / "profiles" / "alias").symlink_to(other)

    proc, home = in_scratch(setup)
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout
    assert error_lines(proc) == [f"error: hermes: {home}/profiles/alias/config.yaml: not a regular file (FIFO)"]


def test_a_sparse_3_gib_profile_config_is_refused_by_its_size_without_a_read():
    def setup(home, _tmp):
        config = home / "profiles" / "work" / "config.yaml"
        config.unlink()
        with config.open("wb") as handle:
            handle.truncate(3 << 30)

    proc, home = in_scratch(setup)
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout
    assert error_lines(proc) == [f"error: hermes: {home}/profiles/work/config.yaml: larger than 1 MiB"]


@pytest.mark.skipif(os.geteuid() == 0, reason="root reads a mode 000 file")
def test_an_unreadable_profile_config_is_one_error_line_without_a_traceback():
    proc, home = in_scratch(lambda home, _tmp: (home / "profiles" / "work" / "config.yaml").chmod(0))
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout
    assert error_lines(proc) == [f"error: hermes: {home}/profiles/work/config.yaml: cannot read (PermissionError)"]
    assert "Traceback" not in proc.stdout + proc.stderr


def test_a_profile_config_symlink_loop_does_not_hang_or_traceback():
    def setup(home, _tmp):
        config = home / "profiles" / "work" / "config.yaml"
        config.unlink()
        config.symlink_to("config.yaml")

    proc, _home = in_scratch(setup)
    assert proc.returncode in (admin.EXIT_OK, admin.EXIT_ERRORS), proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr


@pytest.mark.parametrize("symlinked", [False, True], ids=["fifo", "symlink-to-fifo"])
@pytest.mark.parametrize("where", ["routed-profile", "launch-home"])
def test_a_fifo_dotenv_is_an_allow_all_gate_error_line_not_a_hang(where, symlinked):
    def setup(home, tmp):
        env = home / ".env"
        if where == "routed-profile":
            env = home / "profiles" / "work" / ".env"
            env.unlink()
            (env.parent / "SOUL.md").write_text("", encoding="utf-8")  # the profile keeps an identity marker
        target = tmp / "env-fifo" if symlinked else env
        os.mkfifo(target)
        if symlinked:
            env.symlink_to(target)

    proc, _home = in_scratch(setup)
    who = "work" if where == "routed-profile" else "default"
    assert f"error: allow-all gate: profile {who}: .env is not a regular file" in proc.stdout, proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr


@pytest.mark.parametrize("name", ["Bad_Name", "gone"], ids=["invalid-id", "tombstoned"])
def test_a_fifo_config_in_a_directory_hermes_does_not_list_is_never_refused(name):
    def setup(home, _tmp):
        profile = add_profile(home, name, "fifo").parent
        if name == "gone":
            (home / "profiles" / ".deleted").mkdir()
            (home / "profiles" / ".deleted" / name).write_text("", encoding="utf-8")
        assert (profile / "config.yaml").exists()

    proc, _home = in_scratch(setup)
    assert "not a regular file" not in proc.stdout, proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr


@pytest.mark.parametrize("kind", ["fifo", "dev-zero"])
def test_a_special_gateway_json_in_the_launch_home_is_one_error_line_in_under_5_seconds(kind):
    """Hermes' ``load_legacy_gateway_json`` would block on a FIFO and read ``/dev/zero`` until memory runs out."""

    def setup(home, _tmp):
        if kind == "fifo":
            os.mkfifo(home / "gateway.json")
        else:
            (home / "gateway.json").symlink_to("/dev/zero")

    started = time.monotonic()
    proc, home = in_scratch(setup)
    seconds = time.monotonic() - started
    shown = "FIFO" if kind == "fifo" else "character device"
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-1500:]
    assert error_lines(proc) == [f"error: hermes: {home}/gateway.json: not a regular file ({shown})"], proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr
    assert seconds < 5, seconds


def test_an_oversize_gateway_json_in_the_launch_home_is_refused_by_size():
    def setup(home, _tmp):
        with (home / "gateway.json").open("wb") as handle:
            handle.truncate((1 << 20) + 1)

    proc, home = in_scratch(setup)
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout
    assert error_lines(proc) == [f"error: hermes: {home}/gateway.json: larger than 1 MiB"], proc.stdout


def test_a_fifo_gateway_json_in_a_named_profile_launch_home_is_refused_under_that_home():
    """Hermes reads ``get_hermes_home()/gateway.json`` (the launch home), not the one of the Hermes root."""
    proc, home = in_scratch(lambda home, _tmp: os.mkfifo(home / "profiles" / "work" / "gateway.json"), "work")
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-1500:]
    assert error_lines(proc) == [f"error: hermes: {home}/profiles/work/gateway.json: not a regular file (FIFO)"]
    assert "Traceback" not in proc.stdout + proc.stderr
