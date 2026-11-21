# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin list`` on hostile files: a corrupt registry or state file, a FIFO, a symlink, a file with the
wrong mode or owner. Exit 1, one fixed line, no device line, no traceback, nothing blocks."""

from __future__ import annotations

import os

import pytest
from admin_list_home import Home, entry, real
from admin_list_text import refusal

from glasses import registry_signer_file
from glasses.registry_parse import FILE_NAME


@pytest.fixture(autouse=True)
def own_uid_is_the_signer(monkeypatch):
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: os.geteuid())


@pytest.fixture
def home(tmp_path) -> Home:
    return Home(tmp_path)


# --- hostile files: exit 1, one fixed line, never a traceback ---------------------------------------------------


@pytest.mark.parametrize(
    "data",
    [
        b"",
        b"\x00" * 64,
        b"\xff\xfe\xfd not utf-8",
        b"[" * 200_000 + b"]" * 200_000,
        b'{"version": 1, "devices": []} trailing',
        b'{"version": 1, "version": 1, "devices": []}',
        b'{"version": true, "devices": []}',
        b'{"version": 1.0, "devices": []}',
        b'{"version": 1, "devices": {}}',
        b'["version", 1]',
        b"null",
    ],
    ids=[
        "empty",
        "nul",
        "bad-utf8",
        "deep-nesting",
        "trailing",
        "repeated-key",
        "bool-version",
        "float-version",
        "devices-not-list",
        "top-level-list",
        "null",
    ],
)
def test_a_corrupt_registry_is_one_fixed_line_through_the_real_cli(home, data):
    home.raw(home.public, FILE_NAME, data, 0o640)
    proc = real(home)
    assert proc.returncode == 1 and proc.stderr == "" and "Traceback" not in proc.stdout
    assert proc.stdout == refusal("devices.json", "RegistryCorruptError")


@pytest.mark.parametrize("name", ["last-seen.json", "revoked-local.json"])
@pytest.mark.parametrize(
    "data",
    [
        b"",
        b"\x00" * 32,
        b"\xff\xfe\xfd",
        b"[" * 200_000 + b"]" * 200_000,
        b'{"version": 1, "%b": {"zzzz": "2026-10-26T09:05:44Z"}}',
        b'{"version": 1, "%b": {"aaaaaaaaaaaaaaaa": "yesterday"}}',
        b'{"version": 1, "%b": []}',
        b'{"version": 2, "%b": {}}',
        b'{"version": 1, "%b": {}, "extra": 1}',
        b'{"version": 1, "%b": {"aaaaaaaaaaaaaaaa": 5}}',
    ],
    ids=["empty", "nul", "bad-utf8", "deep-nesting", "bad-id", "bad-time", "list", "version-2", "extra-key", "number"],
)
def test_a_corrupt_state_file_exits_1_with_its_name_and_prints_no_device_line(home, name, data):
    key = "seen" if name == "last-seen.json" else "revoked"
    home.publish(entry(1, "must-not-be-printed"))
    home.raw(home.state, name, data.replace(b"%b", key.encode()), 0o600)
    proc = real(home)
    assert proc.returncode == 1 and proc.stderr == ""
    assert proc.stdout == refusal(name, "RegistryCorruptError")


@pytest.mark.parametrize("name", ["devices.json", "last-seen.json", "revoked-local.json"])
def test_a_fifo_in_place_of_a_file_is_refused_at_once_and_never_blocks(home, name):
    home.publish(entry(1, "one"))
    target = (home.public if name == "devices.json" else home.state) / name
    target.unlink(missing_ok=True)
    os.mkfifo(target, 0o640)
    proc = real(home)  # 60 s subprocess timeout: a blocked open would raise TimeoutExpired
    assert proc.returncode == 1 and proc.stderr == ""
    assert proc.stdout == refusal(name, "RegistryCorruptError")


def test_a_symlinked_last_seen_is_refused_also_when_its_target_is_valid(home):
    home.publish(entry(1, "one"))
    target = home.raw(home.root, "elsewhere.json", b'{"version": 1, "seen": {}}', 0o600)
    (home.state / "last-seen.json").symlink_to(target)
    code, text = home.run()
    assert (code, text) == (1, refusal("last-seen.json", "RegistryPermissionError"))


def test_an_unreadable_last_seen_without_read_permission_is_refused_not_ignored(home):
    home.publish(entry(1, "one"))
    path = home.state_file("last-seen.json", "seen", {})
    path.chmod(0)
    code, text = home.run()
    path.chmod(0o600)
    assert code == 1 and text == refusal("last-seen.json", "RegistryPermissionError")


def test_a_group_writable_state_file_is_refused(home):
    home.publish(entry(1, "one"))
    path = home.state_file("last-seen.json", "seen", {})
    path.chmod(0o620)
    assert home.run() == (1, refusal("last-seen.json", "RegistryPermissionError"))


def test_the_registry_is_checked_before_the_state_files_and_a_bad_overlay_wins_over_a_bad_last_seen(home):
    home.publish(entry(1, "one"), mode=0o666)
    home.raw(home.state, "last-seen.json", b"nope", 0o600)
    home.raw(home.state, "revoked-local.json", b"nope", 0o600)
    assert home.run()[1] == refusal("devices.json", "RegistryPermissionError")
    home.publish(entry(1, "one"))
    assert home.run()[1] == refusal("revoked-local.json", "RegistryCorruptError")
