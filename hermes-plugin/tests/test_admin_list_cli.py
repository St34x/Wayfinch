# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin list`` through the real CLI (a fresh interpreter, argv, both streams): the table, the
default config, usage and config errors, empty and huge registries, and proof that the command changes no
file."""

from __future__ import annotations

import os
import pwd
import subprocess
import sys

import pytest
from admin_list_home import HEADER, NOTE, Home, dev_id, entry, real
from admin_list_text import refusal

from glasses import registry_signer_file
from glasses.registry_parse import FILE_NAME, MAX_FILE_BYTES
from glasses.registry_signer_file import DenyOverlay

from conftest import PLUGIN_ROOT


@pytest.fixture(autouse=True)
def own_uid_is_the_signer(monkeypatch):
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: os.geteuid())


@pytest.fixture
def home(tmp_path) -> Home:
    return Home(tmp_path)


# --- the real CLI -------------------------------------------------------------------------------------------


def test_the_real_cli_prints_the_table_on_stdout_only_and_exits_0(home):
    home.publish(entry(1, "one", lanes=["main", "meeting"]), entry(2, "two", lanes=[]))
    home.state_file("last-seen.json", "seen", {dev_id(1): "2026-10-26T09:05:44Z"})
    proc = real(home)
    assert proc.returncode == 0 and proc.stderr == ""
    assert proc.stdout.splitlines() == [
        HEADER,
        f"{dev_id(1)}  active  2026-10-26 09:05  2026-10-01  main,meeting  one",
        f"{dev_id(2)}  active  never  2026-10-01  -  two",
        "2 device(s), 1 active and never seen" + NOTE,
    ]


def test_the_real_cli_follows_hermes_home_for_the_default_config_and_ignores_the_tz(home):
    home.publish(entry(1, "one"))
    home.state_file("last-seen.json", "seen", {dev_id(1): "2026-10-26T23:59:59Z"})
    proc = home.cli(signer_uid=os.geteuid(), env={"HERMES_HOME": str(home.root), "TZ": "Pacific/Auckland"})
    assert proc.returncode == 0 and proc.stderr == ""
    assert f"{dev_id(1)}  active  2026-10-26 23:59  2026-10-01  main  one" in proc.stdout.splitlines()


def test_the_real_cli_with_the_real_uid_check_refuses_the_plugins_own_user_and_a_foreign_owner(home):
    home.publish(entry(1, "one"))
    own = pwd.getpwuid(os.geteuid()).pw_name
    home.write_config(f"          public_dir: {home.public}", f"          user: {own}")
    proc = home.cli("--config", str(home.config))
    assert (proc.returncode, proc.stdout, proc.stderr) == (
        1,
        "error: list: signer.user is unknown, root or the plugin's own user\n",
        "",
    )
    home.write_config(f"          public_dir: {home.public}", "          user: nobody")
    proc = home.cli("--config", str(home.config))  # nobody exists, the file is ours: not the signer's
    assert (proc.returncode, proc.stderr) == (1, "")
    assert proc.stdout == refusal("devices.json", "RegistryPermissionError")


def test_the_real_cli_help_names_the_command_and_offers_no_json(home):
    proc = home.cli("--help")
    assert proc.returncode == 0 and "--json" not in proc.stdout and "--config" in proc.stdout
    top = subprocess.run(
        [sys.executable, "-m", "glasses.admin", "--help"], cwd=PLUGIN_ROOT, capture_output=True, text=True, check=False
    )
    assert top.returncode == 0 and "list" in top.stdout.split("{")[1].split("}")[0]


def test_the_real_cli_exits_2_on_a_usage_error_and_on_a_missing_signer_key_with_no_traceback(home):
    proc = home.cli("--bogus", signer_uid=os.geteuid())
    assert proc.returncode == 2 and "Traceback" not in proc.stderr
    home.write_config("          user: nobody")
    proc = real(home)
    assert (proc.returncode, proc.stdout, proc.stderr) == (
        2,
        "error: signer.public_dir is not set in the glasses config\n",
        "",
    )


# --- empty, huge, maximal ------------------------------------------------------------------------------------


def test_an_empty_registry_prints_the_header_and_zero_counts_through_the_real_cli(home):
    home.publish()
    proc = real(home)
    assert (proc.returncode, proc.stdout, proc.stderr) == (0, f"{HEADER}\n0 device(s), 0 active and never seen\n", "")


def test_a_registry_one_byte_over_the_size_cap_is_refused_and_the_cap_is_not_read_into_memory(home):
    path = home.publish()
    with path.open("r+b") as fh:
        fh.truncate(MAX_FILE_BYTES + 1)  # sparse: no disk used
    proc = real(home)
    assert proc.returncode == 1 and proc.stderr == ""
    assert proc.stdout == refusal("devices.json", "RegistryCorruptError")


def test_a_state_file_over_the_size_cap_is_refused_and_named(home):
    home.publish(entry(1, "one"))
    path = home.state_file("last-seen.json", "seen", {})
    with path.open("r+b") as fh:
        fh.truncate(MAX_FILE_BYTES + 1)
    code, text = home.run()
    assert (code, text) == (1, refusal("last-seen.json", "RegistryCorruptError"))


def test_a_registry_of_three_thousand_devices_prints_every_line_and_the_exact_footer(home):
    count = 3000
    home.publish(*(entry(n, f"device {n}") for n in range(1, count + 1)))
    home.state_file("last-seen.json", "seen", {dev_id(n): "2026-10-26T09:05:44Z" for n in range(1, count + 1, 2)})
    code, text = home.run()
    lines = text.splitlines()
    assert code == 0 and len(lines) == count + 2 and lines[0] == HEADER
    assert lines[1] == f"{dev_id(1)}  active  2026-10-26 09:05  2026-10-01  main  device 1"
    assert lines[2] == f"{dev_id(2)}  active  never  2026-10-01  main  device 2"
    assert lines[-1] == f"{count} device(s), {count // 2} active and never seen" + NOTE


# --- configuration -------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "extra",
    [("        bridge_port: nope",), ("        lanes: 5",), ("        bridge_port: 99999",)],
    ids=["port", "lanes-not-a-list", "port-out-of-range"],
)
def test_a_config_with_errors_exits_1_through_the_real_cli_also_when_the_signer_keys_are_missing(home, extra):
    home.publish(entry(1, "one"))
    home.write_config(extra=extra)  # no signer.* keys either: the config errors are reported first
    proc = real(home)
    assert (proc.returncode, proc.stderr) == (1, "")
    assert proc.stdout == "error: list: the glasses config has errors - run glasses-admin config check\n"


def test_a_config_that_is_not_yaml_or_is_a_directory_exits_2_with_one_line(home):
    for content in ("a: [unclosed", "\x00\x01"):
        home.config.write_text(content, encoding="utf-8")
        proc = real(home)
        assert proc.returncode == 2 and proc.stderr == "" and proc.stdout.count("\n") == 1
        assert "Traceback" not in proc.stdout and str(home.root) not in proc.stdout.replace(str(home.config), "")
    home.config.unlink()
    home.config.mkdir()
    proc = real(home)
    assert proc.returncode == 2 and proc.stdout.count("\n") == 1 and proc.stderr == ""


# --- read-only ---------------------------------------------------------------------------------------------------


def test_the_real_cli_changes_no_file_mode_mtime_owner_inode_or_directory_entry(home):
    home.publish(entry(1, "one"), entry(2, "two", tokenSha256=None, revokedAt="2026-10-05T10:00:00Z"))
    home.state_file("last-seen.json", "seen", {dev_id(1): "2026-10-26T09:05:44Z"})
    DenyOverlay(home.state).deny(dev_id(1))
    before = home.snapshot()
    modes = {p: oct(p.stat().st_mode & 0o7777) for p in (home.public, home.state, home.public / FILE_NAME)}
    for _ in range(3):
        assert real(home).returncode == 0
    assert home.snapshot() == before
    assert {p: oct(p.stat().st_mode & 0o7777) for p in modes} == modes
    assert modes[home.public] == "0o750" and modes[home.state] == "0o700" and modes[home.public / FILE_NAME] == "0o640"


def test_a_refused_run_changes_nothing_either_and_a_missing_state_dir_stays_missing(home):
    home.publish(entry(1, "one"), mode=0o666)
    home.raw(home.state, "last-seen.json", b"garbage", 0o600)
    before = home.snapshot()
    assert real(home).returncode == 1
    assert home.snapshot() == before
    home.publish(entry(1, "one"))
    (home.state / "last-seen.json").unlink()
    home.state.rmdir()
    before = home.snapshot()
    assert real(home).returncode == 0 and not home.state.exists()
    assert home.snapshot() == before
