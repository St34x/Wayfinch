# SPDX-License-Identifier: Apache-2.0
"""QA of the T1.328 + T1.330 integration seams: the shared escape and the special-file guard together.

* ``admin_common`` re-exports ``shown_path`` / ``escape_code_point`` / ``CONFIG_CAP`` / ``ConfigFileError`` of
  ``config_read`` (the same objects, so the CLI's ``except ConfigFileError`` catches what the guard raises), and
  ``admin_list`` has no second copy of the escape rule.
* The error line of the guard names a path with control characters escaped, on one line; the ``@`` / ``://`` mask
  still wins over the escape; a path that cannot be shown as typed shows the same in the real ``config check --live``
  (pinned Hermes, ``.local/venv314``, skipped without it), where a FIFO ``gateway.json`` sits in a launch home
  whose directory name carries an escape sequence and a newline.
"""

from __future__ import annotations

import inspect
import os
import tempfile
from pathlib import Path

import pytest

from glasses import admin, admin_common, admin_list, config_read, profile_config_guard

import test_live_check_refuses_special_profile_config as refuses
from test_config_check_live import WORKTREE, scratch_home
from test_hermes_config_reads_file_kinds import make_kind

HOSTILE = "dir\x1b[2K\nOK: forged\u202e\x85end"
HOSTILE_SHOWN = "dir\\x1b[2K\\x0aOK: forged\\u202e\\x85end"
MASK = "<path not shown: it contains '@' or '://'>"


def test_admin_common_re_exports_the_objects_of_config_read():
    assert admin_common.shown_path is config_read.shown_path
    assert admin_common.escape_code_point is config_read.escape_code_point
    assert admin_common.CONFIG_CAP == config_read.CONFIG_CAP
    assert admin_common.ConfigFileError is config_read.ConfigFileError


def test_the_error_the_guard_raises_is_caught_as_the_error_of_the_admin_module(tmp_path):
    os.mkfifo(tmp_path / "gateway.json")
    with pytest.raises(admin_common.ConfigFileError):
        profile_config_guard.refuse_special_file(tmp_path / "gateway.json")


def test_the_device_name_escape_has_no_second_copy_of_the_rule():
    source = inspect.getsource(admin_list)
    assert "escape_code_point" in source
    assert ":02x}" not in source  # the hex format of the escape lives in config_read only


@pytest.mark.parametrize("char", ["\x00", "\x1b", "\n", "\x7f", "\x9b", "\u2028", "\u202e", "\u200b", "\U000e0041"])
def test_a_device_name_and_a_path_escape_an_unprintable_character_to_the_same_text(char):
    assert admin_list.escape_name(char) == config_read.shown_path(char) == config_read.escape_code_point(char)


def test_the_guard_error_line_shows_a_hostile_directory_name_escaped_on_one_line(tmp_path):
    directory = tmp_path / HOSTILE
    directory.mkdir()
    os.mkfifo(directory / "gateway.json")
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_special_file(directory / "gateway.json")
    assert str(caught.value) == f"{tmp_path}/{HOSTILE_SHOWN}/gateway.json: not a regular file (FIFO)"
    assert len(str(caught.value).splitlines()) == 1


def test_a_hostile_profile_directory_config_is_refused_escaped_whatever_the_kind(tmp_path):
    profile = tmp_path / HOSTILE
    profile.mkdir()
    make_kind("directory", profile / "config.yaml")
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_special_profile_configs([profile])
    assert str(caught.value) == f"{tmp_path}/{HOSTILE_SHOWN}/config.yaml: not a regular file (directory)"


def test_the_credential_mask_wins_over_the_escape_in_the_guard_error_line(tmp_path):
    directory = tmp_path / "user@host\x1b[31m"
    directory.mkdir()
    os.mkfifo(directory / "config.yaml")
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_special_profile_configs([directory])
    assert str(caught.value) == f"{MASK}: not a regular file (FIFO)"


def test_a_lone_surrogate_in_a_path_is_escaped_in_the_guard_error_line(tmp_path):
    directory = tmp_path / os.fsdecode(b"bad\xff")  # a byte that is no UTF-8 shows as \udcff
    directory.mkdir()
    os.mkfifo(directory / "gateway.json")
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_special_file(directory / "gateway.json")
    assert str(caught.value).endswith("/bad\\udcff/gateway.json: not a regular file (FIFO)")


def test_the_real_live_check_prints_the_escaped_launch_home_of_a_fifo_gateway_json_on_one_line():
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        plain = scratch_home(Path(tmp))
        home = plain.rename(plain.with_name("home\x1b[2K\nOK: forged"))
        os.mkfifo(home / "gateway.json")
        proc, seconds = refuses.run_live_check(home, tmp)
        shown = f"{tmp}/home\\x1b[2K\\x0aOK: forged"
    lines = proc.stdout.splitlines()
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    assert lines[:1] == [f"error: hermes: {shown}/gateway.json: not a regular file (FIFO)"], proc.stdout
    assert lines[-1] == "config check: FAILED (1 error(s), 0 warning(s))", proc.stdout
    assert not any(line.startswith("OK: forged") for line in lines), proc.stdout
    assert b"\x1b" not in proc.stdout.encode() + proc.stderr.encode(), proc.stdout
    assert seconds < refuses.TIMEOUT
