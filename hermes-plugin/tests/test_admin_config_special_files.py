# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin`` config paths of unusual kinds (T1.325 QA): a socket, ``/dev/zero``, a multi-gigabyte sparse file,
a file nobody may read, a symlink loop, a FIFO that already holds a valid config, the default
``<home>/config.yaml`` named by ``--hermes-home`` or ``$HERMES_HOME`` instead of ``--config``, and ``config check
--live``. Each is refused with exit 2 and one ``error:`` line within seconds. Every case runs as a subprocess with a
hard timeout, so a regression fails the test and never hangs the suite.
"""

from __future__ import annotations

import os
import resource
import socket
import subprocess
import sys
from pathlib import Path

import pytest

from conftest import PLUGIN_ROOT, leaf_commands_with_a_config_flag

COMMANDS = {
    "config check": ["config", "check"],
    "crl": ["crl"],
    "crl --check": ["crl", "--check"],
    "revoke": ["revoke", "0123456789abcdef"],
    "list": ["list"],
}
HEAD = "gateway:\n  platforms:\n    glasses:\n      extra:\n        state_dir: /nonexistent/state\n"
GIB = 1 << 30


def run(
    argv: list[str], tmp_path: Path, *, env: dict[str, str] | None = None, mem_limit: int | None = None
) -> subprocess.CompletedProcess[str]:
    """``python -m glasses.admin ARGV`` with a scratch ``HOME``; at most 5 s, then the test fails."""
    full_env = {"PATH": "/usr/bin:/bin", "HOME": str(tmp_path), **(env or {})}
    cap = mem_limit or 0

    def limit() -> None:
        resource.setrlimit(resource.RLIMIT_AS, (cap, cap))

    try:
        return subprocess.run(
            [sys.executable, "-m", "glasses.admin", *argv],
            cwd=PLUGIN_ROOT,
            env=full_env,
            capture_output=True,
            text=True,
            timeout=5,
            preexec_fn=limit if mem_limit else None,
        )
    except subprocess.TimeoutExpired:
        pytest.fail(f"{argv} did not return within 5 s")


def refused(proc: subprocess.CompletedProcess[str], path: Path, reason: str) -> None:
    assert proc.returncode == 2, proc.stdout + proc.stderr
    assert proc.stdout.splitlines() == [f"error: {path}: {reason}"], proc.stdout
    assert proc.stderr == "", proc.stderr


def with_config(command: str, tmp_path: Path, path: Path) -> subprocess.CompletedProcess[str]:
    return run([*COMMANDS[command], "--config", str(path), "--hermes-home", str(tmp_path / "h")], tmp_path)


@pytest.mark.parametrize("command", COMMANDS)
def test_a_unix_socket_as_config_is_refused_in_time(tmp_path, monkeypatch, command):
    monkeypatch.chdir(tmp_path)  # a socket path is limited to about 100 bytes: bind by a relative name
    with socket.socket(socket.AF_UNIX) as sock:
        sock.bind("sock")
        proc = with_config(command, tmp_path, tmp_path / "sock")
    assert proc.returncode == 2, proc.stdout + proc.stderr
    (line,) = proc.stdout.splitlines()
    assert line.startswith(f"error: {tmp_path / 'sock'}: ") and "Traceback" not in proc.stdout + proc.stderr
    assert line.endswith((": not a regular file", ": cannot read (OSError)")), line


@pytest.mark.skipif(not os.path.exists("/dev/zero"), reason="no /dev/zero")
@pytest.mark.parametrize("command", COMMANDS)
def test_dev_zero_as_config_is_refused_without_reading(tmp_path, command):
    refused(with_config(command, tmp_path, Path("/dev/zero")), Path("/dev/zero"), "not a regular file")


@pytest.mark.parametrize("command", COMMANDS)
def test_a_sparse_file_of_gigabytes_is_refused_within_a_small_address_space(tmp_path, command):
    """3 GiB of sparse file under a 1 GiB address-space limit: reading it whole would die in ``MemoryError``."""
    path = tmp_path / "config.yaml"
    with path.open("wb") as fh:
        fh.truncate(3 * GIB)
    proc = run(
        [*COMMANDS[command], "--config", str(path), "--hermes-home", str(tmp_path / "h")], tmp_path, mem_limit=GIB
    )
    refused(proc, path, "larger than 1 MiB")


@pytest.mark.skipif(os.geteuid() == 0, reason="root reads any file")
@pytest.mark.parametrize("command", COMMANDS)
def test_a_config_nobody_may_read_keeps_its_unreadable_message(tmp_path, command):
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)
    path.chmod(0)
    refused(with_config(command, tmp_path, path), path, "cannot read (PermissionError)")


def test_a_symlink_loop_is_an_unreadable_config(tmp_path):
    a, b = tmp_path / "a.yaml", tmp_path / "b.yaml"
    a.symlink_to(b)
    b.symlink_to(a)
    refused(with_config("config check", tmp_path, a), a, "cannot read (OSError)")


@pytest.mark.parametrize("target", ["directory", "devnull"])
def test_a_symlink_to_a_non_file_is_refused_like_the_target(tmp_path, target):
    real = tmp_path / "real"
    if target == "directory":
        real.mkdir()
    link = tmp_path / "config.yaml"
    link.symlink_to(real if target == "directory" else Path(os.devnull))
    refused(with_config("config check", tmp_path, link), link, "not a regular file")


def test_a_fifo_holding_a_valid_config_and_a_writer_is_still_refused(tmp_path):
    """Only a regular file is a config, even when a FIFO has the bytes of one ready to read."""
    path = tmp_path / "config.yaml"
    os.mkfifo(path)
    fd = os.open(path, os.O_RDWR)  # keeps the FIFO writable and readable without blocking the test
    try:
        os.write(fd, HEAD.encode())
        refused(with_config("config check", tmp_path, path), path, "not a regular file")
        assert os.read(fd, 4096) == HEAD.encode()  # the CLI did not consume it
    finally:
        os.close(fd)


@pytest.mark.parametrize("how", ["hermes-home flag", "HERMES_HOME variable"])
@pytest.mark.parametrize("kind", ["fifo", "directory", "oversize"])
@pytest.mark.parametrize("command", COMMANDS)
def test_the_default_config_of_a_home_is_checked_like_config_flag(tmp_path, command, kind, how):
    home = tmp_path / "home"
    home.mkdir()
    path = home / "config.yaml"
    if kind == "fifo":
        os.mkfifo(path)
    elif kind == "directory":
        path.mkdir()
    else:
        path.write_text("#" * ((1 << 20) + 1))
    flag = how == "hermes-home flag"
    proc = run(
        [*COMMANDS[command], *(["--hermes-home", str(home)] if flag else [])],
        tmp_path,
        env=None if flag else {"HERMES_HOME": str(home)},
    )
    refused(proc, path, "larger than 1 MiB" if kind == "oversize" else "not a regular file")


@pytest.mark.parametrize("kind", ["fifo", "directory", "oversize"])
def test_config_check_live_refuses_the_home_config_before_it_imports_hermes(tmp_path, kind):
    home = tmp_path / "home"
    home.mkdir()
    path = home / "config.yaml"
    if kind == "fifo":
        os.mkfifo(path)
    elif kind == "directory":
        path.mkdir()
    else:
        path.write_text("#" * ((1 << 20) + 1))
    proc = run(["config", "check", "--live", "--hermes-home", str(home)], tmp_path)
    refused(proc, path, "larger than 1 MiB" if kind == "oversize" else "not a regular file")


def test_every_subcommand_with_a_config_flag_is_in_the_command_table():
    """A new subcommand with ``--config`` must get its rows here (the table is checked against ``build_parser()``)."""
    assert {name.split(" --")[0] for name in COMMANDS} == leaf_commands_with_a_config_flag()
