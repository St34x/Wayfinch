# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin --config`` reads a regular file of at most ``CONFIG_CAP`` bytes and nothing else (T1.325): a FIFO,
a directory or a character device is refused as "not a regular file" and a bigger file as "larger than 1 MiB", both
with exit 2 within seconds, never a hang or an unbounded read. Symlinks are followed (a symlinked Hermes config is a
normal setup). Every CLI case runs as a subprocess with a hard timeout, so a regression fails the test and never
hangs the suite; nothing here opens a FIFO in the test process.
"""

from __future__ import annotations

import contextlib
import errno
import os
import subprocess
import sys
from pathlib import Path

import pytest

from glasses.admin_common import CONFIG_CAP, ConfigFileError, read_platform_section

from conftest import PLUGIN_ROOT, leaf_commands_with_a_config_flag

DEVICE_ID = "0123456789abcdef"
COMMANDS = {
    "config check": ["config", "check"],
    "crl": ["crl"],
    "crl --check": ["crl", "--check"],
    "revoke": ["revoke", DEVICE_ID],
    "list": ["list"],
}
SECRET = "SECRET-must-not-show-7b2d"
HEAD = "gateway:\n  platforms:\n    glasses:\n      extra:\n        state_dir: /nonexistent/state\n"


def cli(argv: list[str], tmp_path: Path, config: Path | str) -> subprocess.CompletedProcess[str]:
    """``python -m glasses.admin ARGV --config CONFIG`` under a scratch home; at most 5 s, then the test fails."""
    env = {"PATH": "/usr/bin:/bin", "HOME": str(tmp_path)}
    full = [sys.executable, "-m", "glasses.admin", *argv, "--config", str(config), "--hermes-home", str(tmp_path / "h")]
    try:
        return subprocess.run(full, cwd=PLUGIN_ROOT, env=env, capture_output=True, text=True, timeout=5)
    except subprocess.TimeoutExpired:
        pytest.fail(f"{argv} --config {Path(config).name} did not return within 5 s")


def config_of_size(path: Path, size: int, head: str = HEAD) -> Path:
    """A valid config of exactly *size* bytes (YAML comment lines pad it)."""
    pad = size - len(head)
    assert pad >= 2
    path.write_text(head + "#" * (pad - 1) + "\n")
    assert path.stat().st_size == size
    return path


def make_kind(kind: str, tmp_path: Path) -> Path:
    if kind == "dev-null":
        return Path(os.devnull)
    path = tmp_path / "config.yaml"
    if kind == "fifo":
        os.mkfifo(path)
    elif kind == "directory":
        path.mkdir()
    return path


@pytest.mark.parametrize("kind", ["fifo", "directory", "dev-null"])
@pytest.mark.parametrize("command", COMMANDS)
def test_a_config_that_is_not_a_regular_file_is_refused_in_time(tmp_path, command, kind):
    path = make_kind(kind, tmp_path)
    proc = cli(COMMANDS[command], tmp_path, path)
    assert proc.returncode == 2, proc.stdout + proc.stderr
    assert proc.stdout.splitlines() == [f"error: {path}: not a regular file"], proc.stdout
    assert proc.stderr == "" and "Traceback" not in proc.stdout


def test_a_symlink_to_a_fifo_is_a_fifo(tmp_path):
    fifo = tmp_path / "fifo"
    os.mkfifo(fifo)
    link = tmp_path / "config.yaml"
    link.symlink_to(fifo)
    proc = cli(["config", "check"], tmp_path, link)
    assert proc.returncode == 2 and proc.stdout.splitlines() == [f"error: {link}: not a regular file"]


@pytest.mark.parametrize("command", COMMANDS)
def test_a_file_over_the_cap_is_refused_without_echoing_content(tmp_path, command):
    path = tmp_path / "config.yaml"
    path.write_text(f"secret_key: {SECRET}\n" + "#" * CONFIG_CAP)
    proc = cli(COMMANDS[command], tmp_path, path)
    assert proc.returncode == 2, proc.stdout + proc.stderr
    assert proc.stdout.splitlines() == [f"error: {path}: larger than 1 MiB"]
    assert SECRET not in proc.stdout + proc.stderr and proc.stderr == ""


def test_the_cap_is_one_mebibyte():
    assert CONFIG_CAP == 1 << 20


def test_a_file_of_exactly_the_cap_is_read(tmp_path):
    path = config_of_size(tmp_path / "config.yaml", CONFIG_CAP)
    assert read_platform_section(path).extra == {"state_dir": "/nonexistent/state"}
    proc = cli(["config", "check"], tmp_path, path)
    assert "larger than" not in proc.stdout and "not a regular file" not in proc.stdout, proc.stdout


def test_a_file_one_byte_over_the_cap_is_refused(tmp_path):
    path = config_of_size(tmp_path / "config.yaml", CONFIG_CAP + 1)
    with pytest.raises(ConfigFileError, match="config.yaml: larger than 1 MiB$"):
        read_platform_section(path)


def test_a_symlink_to_a_valid_config_is_followed(tmp_path):
    real = tmp_path / "real.yaml"
    real.write_text(HEAD)
    link = tmp_path / "config.yaml"
    link.symlink_to(real)
    assert read_platform_section(link).extra == read_platform_section(real).extra == {"state_dir": "/nonexistent/state"}
    proc = cli(["config", "check"], tmp_path, link)
    assert "not a regular file" not in proc.stdout and "cannot read" not in proc.stdout, proc.stdout


@pytest.mark.parametrize("command", COMMANDS)
def test_a_missing_file_keeps_its_message(tmp_path, command):
    path = tmp_path / "missing.yaml"
    proc = cli(COMMANDS[command], tmp_path, path)
    assert proc.returncode == 2
    assert proc.stdout.splitlines() == [f"error: {path}: cannot read (FileNotFoundError)"]


def test_a_dangling_symlink_is_a_missing_file(tmp_path):
    link = tmp_path / "config.yaml"
    link.symlink_to(tmp_path / "nowhere")
    with pytest.raises(ConfigFileError, match=r"cannot read \(FileNotFoundError\)$"):
        read_platform_section(link)


def test_a_file_that_is_not_utf8_keeps_its_message(tmp_path):
    path = tmp_path / "config.yaml"
    path.write_bytes(b"\xff\xfe" + HEAD.encode())
    with pytest.raises(ConfigFileError, match=r"cannot read \(UnicodeDecodeError\)$"):
        read_platform_section(path)


@pytest.mark.parametrize("kind", ["fifo", "directory", "oversize"])
def test_the_new_messages_hide_a_path_that_may_hold_credentials(tmp_path, kind):
    name = f"user@{SECRET}"  # a path with "://" never gets this far: ``local_paths`` refuses it first
    path = tmp_path / name
    if kind == "fifo":
        os.mkfifo(path)
    elif kind == "directory":
        path.mkdir()
    else:
        path.write_text("#" * (CONFIG_CAP + 1))
    proc = cli(["config", "check"], tmp_path, path)
    assert proc.returncode == 2 and SECRET not in proc.stdout + proc.stderr, proc.stdout
    assert proc.stdout.startswith("error: <path not shown: it contains '@' or '://'>: "), proc.stdout


@pytest.mark.parametrize("kind", ["directory", "dev-null", "oversize", "valid", "not-utf8", "missing"])
def test_the_file_descriptor_is_closed_on_every_path(tmp_path, kind):
    """No kind of config leaves a descriptor behind (checked in the process, none of them can block)."""
    path = tmp_path / "config.yaml"
    if kind == "directory":
        path.mkdir()
    elif kind == "dev-null":
        path = Path(os.devnull)
    elif kind == "oversize":
        path.write_text("#" * (CONFIG_CAP + 1))
    elif kind == "valid":
        path.write_text(HEAD)
    elif kind == "not-utf8":
        path.write_bytes(b"\xff\xfe")
    before = sorted(os.listdir("/proc/self/fd"))
    with contextlib.suppress(ConfigFileError):
        read_platform_section(path)
    assert sorted(os.listdir("/proc/self/fd")) == before


def test_the_open_never_blocks_and_never_leaks_into_children(monkeypatch, tmp_path):
    """The flags of the one ``os.open``: ``O_NONBLOCK`` (a FIFO must not block the open) and ``O_CLOEXEC``."""
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)
    seen: list[int] = []
    real_open = os.open

    def spy(p, flags, *rest, **kw):
        if p == path:
            seen.append(flags)
        return real_open(p, flags, *rest, **kw)

    monkeypatch.setattr(os, "open", spy)
    read_platform_section(path)
    assert len(seen) == 1
    assert seen[0] & os.O_NONBLOCK and seen[0] & os.O_CLOEXEC and not seen[0] & os.O_NOFOLLOW


def test_every_subcommand_with_a_config_flag_is_in_the_command_table():
    """A new subcommand with ``--config`` must get its rows here (the table is checked against ``build_parser()``)."""
    assert {name.split(" --")[0] for name in COMMANDS} == leaf_commands_with_a_config_flag()


@pytest.fixture
def close_reports_eio(monkeypatch):
    """``os.close`` of a descriptor opened by the config reader closes it, then raises ``EIO`` (a flush error on a
    FUSE or NFS mount); the descriptors of everything else close as usual."""
    mine: set[int] = set()
    real_open, real_close = os.open, os.close

    def spy_open(p, flags, *rest, **kw):
        fd = real_open(p, flags, *rest, **kw)
        if Path(p).name == "config.yaml":
            mine.add(fd)
        return fd

    def failing_close(fd):
        real_close(fd)
        if fd in mine:
            mine.discard(fd)
            raise OSError(errno.EIO, "EIO on close")

    monkeypatch.setattr(os, "open", spy_open)
    monkeypatch.setattr(os, "close", failing_close)


def test_a_failing_close_does_not_hide_the_refusal(tmp_path, close_reports_eio):
    path = tmp_path / "config.yaml"
    path.mkdir()
    with pytest.raises(ConfigFileError, match="config.yaml: not a regular file$"):
        read_platform_section(path)


def test_a_failing_close_does_not_fail_a_good_read(tmp_path, close_reports_eio):
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)
    assert read_platform_section(path).extra == {"state_dir": "/nonexistent/state"}
