# SPDX-License-Identifier: Apache-2.0
"""The stat-only pre-check of the profile ``config.yaml`` files Hermes' ``profiles_to_serve`` opens (T1.328).

It never opens a file (a FIFO would block), refuses anything that is not a regular file of at most ``CONFIG_CAP``
bytes with the ``ConfigFileError`` text of the bounded read plus the kind, and lists the profiles by Hermes' rule.
"""

from __future__ import annotations

import builtins
import os
import re
import socket
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

from glasses import config_read, profile_config_guard

from test_hermes_config_reads_file_kinds import make_kind

CAP = config_read.CONFIG_CAP
SECRET = "SECRET-must-not-show-9c4e"
KINDS = {
    "fifo": "FIFO",
    "symlink-to-fifo": "FIFO",
    "directory": "directory",
    "dev-null": "character device",
    "oversize": None,
}


def profile_with(tmp_path: Path, kind: str) -> tuple[Path, Path]:
    profile = tmp_path / "profiles" / "work"
    profile.mkdir(parents=True)
    make_kind(kind, profile / "config.yaml")
    return profile, profile / "config.yaml"


@pytest.fixture
def never_opens(monkeypatch):
    """Call it after the files are made: any ``open``/``os.open`` after that fails the test (a FIFO would block)."""

    def refuse(*_a, **_k):
        raise AssertionError("the pre-check must stat, not open")

    def arm():
        monkeypatch.setattr(os, "open", refuse)
        monkeypatch.setattr(builtins, "open", refuse)
        monkeypatch.setattr(Path, "open", refuse)

    return arm


@pytest.mark.parametrize("kind", sorted(KINDS))
def test_a_profile_config_that_is_not_a_small_regular_file_is_refused_without_opening_it(tmp_path, kind, never_opens):
    profile, config = profile_with(tmp_path, kind)
    why = f"not a regular file ({KINDS[kind]})" if KINDS[kind] else "larger than 1 MiB"
    never_opens()
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_special_profile_configs([profile])
    assert str(caught.value) == f"{config}: {why}"


def test_a_socket_profile_config_is_refused_by_kind(tmp_path, monkeypatch, never_opens):
    profile = tmp_path / "p"
    profile.mkdir()
    monkeypatch.chdir(profile)  # a relative name keeps the path under the 108-byte AF_UNIX limit
    with socket.socket(socket.AF_UNIX) as sock:
        sock.bind("config.yaml")
        never_opens()
        with pytest.raises(config_read.ConfigFileError, match=r"not a regular file \(socket\)$"):
            profile_config_guard.refuse_special_profile_configs([profile])


def test_a_small_regular_file_a_file_of_exactly_the_cap_and_a_symlink_to_one_pass(tmp_path, never_opens):
    exact, link, plain = (tmp_path / n for n in ("exact", "link", "plain"))
    for profile in (exact, link, plain):
        profile.mkdir()
    (exact / "config.yaml").write_text("#" * CAP)
    (plain / "config.yaml").write_text("gateway: {}\n")
    (link / "config.yaml").symlink_to(plain / "config.yaml")
    never_opens()
    profile_config_guard.refuse_special_profile_configs([exact, link, plain])


def test_an_absent_config_and_a_dangling_symlink_pass_as_for_hermes(tmp_path, never_opens):
    absent, dangling = tmp_path / "absent", tmp_path / "dangling"
    absent.mkdir()
    dangling.mkdir()
    (dangling / "config.yaml").symlink_to(tmp_path / "nowhere")
    never_opens()
    profile_config_guard.refuse_special_profile_configs([absent, dangling, tmp_path / "no-such-profile-dir"])


def test_the_first_refusal_is_the_only_one_and_a_credential_path_is_not_shown(tmp_path):
    bad = tmp_path / f"user@{SECRET}" / "profiles" / "a"
    bad.mkdir(parents=True)
    make_kind("fifo", bad / "config.yaml")
    second = tmp_path / "b"
    second.mkdir()
    make_kind("directory", second / "config.yaml")
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_special_profile_configs([bad, second])
    assert str(caught.value) == "<path not shown: it contains '@' or '://'>: not a regular file (FIFO)"
    assert SECRET not in str(caught.value)


@pytest.fixture
def fake_hermes_constants(tmp_path):
    """The four names of ``hermes_constants`` the discovery uses, with the pinned Hermes' bodies."""
    markers = ("config.yaml", ".env", "SOUL.md", "profile.yaml", "auth.json", "state.db")

    def has_identity(home):
        return any((Path(home) / m).is_file() or (Path(home) / m).is_symlink() for m in markers)

    def is_deleted(home):
        return (Path(home).parent / ".deleted" / Path(home).name).exists()

    module = SimpleNamespace(
        PROFILE_ID_RE=re.compile(r"^[a-z0-9][a-z0-9_-]{0,63}$"),
        named_profile_has_identity=has_identity,
        named_profile_is_deleted=is_deleted,
        get_default_hermes_root=lambda: tmp_path,
        get_hermes_home=lambda: tmp_path,
    )
    module.managed_dir = None  # the directory Hermes' ``get_managed_dir`` returns (None: no managed scope)
    managed = SimpleNamespace(get_managed_dir=lambda: module.managed_dir)
    with pytest.MonkeyPatch.context() as mp:  # undone before the autouse no-Hermes-imports check looks
        mp.setitem(sys.modules, "hermes_constants", module)
        mp.setitem(sys.modules, "hermes_cli", SimpleNamespace(managed_scope=managed))
        mp.setitem(sys.modules, "hermes_cli.managed_scope", managed)
        yield module


def test_the_profiles_are_listed_by_the_rule_of_hermes(tmp_path, fake_hermes_constants):
    root = tmp_path / "profiles"
    for name in ("work", "alpha", "default", "Bad Name", "ghost", "gone", "fifo-config-only"):
        (root / name).mkdir(parents=True)
    for name in ("work", "alpha", "default", "Bad Name", "gone"):
        (root / name / ".env").write_text("")
    (root / ".deleted").mkdir()
    (root / ".deleted" / "gone").mkdir()
    (root / "a-file").write_text("")
    os.mkfifo(root / "fifo-config-only" / "config.yaml")  # no marker besides it: is_file() is False, no profile
    assert [p.name for p in profile_config_guard.named_profile_dirs(tmp_path)] == ["alpha", "work"]
    assert profile_config_guard.named_profile_dirs(tmp_path / "no-root") == []


def test_the_entry_point_refuses_the_profile_of_the_hermes_root(tmp_path, fake_hermes_constants, never_opens):
    profile = tmp_path / "profiles" / "work"
    profile.mkdir(parents=True)
    (profile / ".env").write_text("")
    os.mkfifo(profile / "config.yaml")
    never_opens()
    with pytest.raises(config_read.ConfigFileError, match=r"work/config\.yaml: not a regular file \(FIFO\)$"):
        profile_config_guard.refuse_unsafe_profile_configs()


def test_a_named_profile_as_launch_home_still_checks_the_profiles_of_the_hermes_root(
    tmp_path, fake_hermes_constants, never_opens
):
    """The root is ``get_default_hermes_root``, not the home being checked: a FIFO in a sibling is found."""
    for name in ("work", "other"):
        (tmp_path / "profiles" / name).mkdir(parents=True)
        (tmp_path / "profiles" / name / ".env").write_text("")
    os.mkfifo(tmp_path / "profiles" / "other" / "config.yaml")
    fake_hermes_constants.get_hermes_home = lambda: tmp_path / "profiles" / "work"
    never_opens()
    with pytest.raises(config_read.ConfigFileError, match=r"other/config\.yaml: not a regular file \(FIFO\)$"):
        profile_config_guard.refuse_unsafe_profile_configs()


@pytest.mark.parametrize("kind", sorted(KINDS))
def test_the_entry_point_refuses_a_special_gateway_json_of_the_launch_home_without_opening_it(
    tmp_path, kind, fake_hermes_constants, never_opens
):
    make_kind(kind, tmp_path / "gateway.json")
    why = f"not a regular file ({KINDS[kind]})" if KINDS[kind] else "larger than 1 MiB"
    never_opens()
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_unsafe_profile_configs()
    assert str(caught.value) == f"{tmp_path}/gateway.json: {why}"


def test_a_fifo_gateway_json_is_found_under_the_launch_home_not_under_the_hermes_root(
    tmp_path, fake_hermes_constants, never_opens
):
    """Hermes opens ``get_hermes_home()/gateway.json``; with a named profile as launch home that is not the root's."""
    launch = tmp_path / "profiles" / "work"
    launch.mkdir(parents=True)
    os.mkfifo(launch / "gateway.json")
    (tmp_path / "gateway.json").write_text("{}")  # a good file under the root must not hide the FIFO
    fake_hermes_constants.get_hermes_home = lambda: launch
    never_opens()
    with pytest.raises(config_read.ConfigFileError, match=r"work/gateway\.json: not a regular file \(FIFO\)$"):
        profile_config_guard.refuse_unsafe_profile_configs()


def test_a_symlink_to_dev_zero_as_gateway_json_is_a_character_device(tmp_path, fake_hermes_constants, never_opens):
    (tmp_path / "gateway.json").symlink_to("/dev/zero")
    never_opens()
    with pytest.raises(config_read.ConfigFileError, match=r"gateway\.json: not a regular file \(character device\)$"):
        profile_config_guard.refuse_unsafe_profile_configs()


def test_an_absent_or_small_gateway_json_passes(tmp_path, fake_hermes_constants, never_opens):
    (tmp_path / "small").write_text("{}")
    never_opens()
    profile_config_guard.refuse_unsafe_profile_configs()  # absent
    (tmp_path / "gateway.json").symlink_to(
        tmp_path / "small"
    )  # symlink to a small file, made after the arming: no open
    profile_config_guard.refuse_unsafe_profile_configs()


@pytest.mark.parametrize("name", profile_config_guard.MANAGED_FILES)
@pytest.mark.parametrize("kind", sorted(KINDS))
def test_a_special_managed_scope_file_is_refused_without_opening_it(
    tmp_path, kind, name, fake_hermes_constants, never_opens
):
    managed = tmp_path / "managed"
    managed.mkdir()
    make_kind(kind, managed / name)
    fake_hermes_constants.managed_dir = managed
    why = f"not a regular file ({KINDS[kind]})" if KINDS[kind] else "larger than 1 MiB"
    never_opens()
    with pytest.raises(config_read.ConfigFileError) as caught:
        profile_config_guard.refuse_unsafe_profile_configs()
    assert str(caught.value) == f"{managed}/{name}: {why}"


def test_no_managed_scope_or_absent_or_regular_managed_files_pass(tmp_path, fake_hermes_constants, never_opens):
    managed = tmp_path / "managed"
    managed.mkdir()
    for name in profile_config_guard.MANAGED_FILES:  # written before the arming: the guard itself must not open
        (tmp_path / f"small-{name}").write_text("")
    never_opens()
    profile_config_guard.refuse_unsafe_profile_configs()  # no managed scope: get_managed_dir() is None
    fake_hermes_constants.managed_dir = managed
    profile_config_guard.refuse_unsafe_profile_configs()  # a managed dir without files
    for name in profile_config_guard.MANAGED_FILES:
        (managed / name).symlink_to(tmp_path / f"small-{name}")
    profile_config_guard.refuse_unsafe_profile_configs()  # links to small regular files
