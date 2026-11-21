# SPDX-License-Identifier: Apache-2.0
"""Refuse a profile ``config.yaml`` that Hermes must not open, before Hermes opens it (T1.328).

``hermes_cli.profiles.profiles_to_serve`` calls ``profile_is_standalone`` for every named profile, which ``stat``s
``<profile>/config.yaml`` and then opens it with a blocking ``open()``: a FIFO there hangs ``config check --live``
for ever (pinned Hermes ``bf0203a7``; KB hermes-profiles-to-serve-blocks-on-fifo-config). That read is Hermes code, so
the check stats the same paths first and raises the ``ConfigFileError`` of ``config_read`` (one error line, the kind
named) for anything that is not a regular file of at most ``CONFIG_CAP`` bytes. ``stat`` never opens or blocks.

The launch home's ``gateway.json`` gets the same stat (T1.328 round 1): Hermes' ``load_legacy_gateway_json`` does
``exists()``, then a blocking ``open()`` and ``json.load`` of the whole file, so a FIFO blocks and a symlink to
``/dev/zero`` is read until memory runs out. A profile is refused whether or not it is served or routed (the
check does not know which profiles Hermes will open). The Hermes root's ``config.yaml`` is not stat'ed here:
``profiles_to_serve`` only tests the parked marker of the root, and Hermes opens a ``config.yaml`` of the launch
home only when the root is the launch home, after our bounded read of it (``config_read``) has accepted it. A
procfs/sysfs file reports ``st_size`` 0 and passes the size test.

Copied Hermes behaviour, pinned by ``tests/test_profile_config_guard_contract.py`` (T1.45 list): ``named_profile_dirs``
equals ``hermes_cli.profiles._iter_named_profile_dirs``, the stat-before-open of ``profile_is_standalone``, and
``load_legacy_gateway_json`` opens exactly ``<get_hermes_home()>/gateway.json``.

Residual (plain): the stat and Hermes' later open are two steps. A process of the same uid that swaps a good file for
a FIFO between them still blocks the check; it can do worse to that uid anyway, and the check is a read-only
operator tool. An absent file, a dangling symlink and any other ``stat`` error are skipped, as Hermes skips them.

T1.332 swept the other Hermes-home paths (KB hermes-home-reads-special-files, table test
``tests/test_hermes_home_special_file_table.py``): none of those needs a guard. The one blocking Hermes read left is
the managed-scope dir, outside every Hermes home: ``refuse_special_managed_files`` stats its ``config.yaml`` and
``.env`` (the directory through Hermes' public ``hermes_cli.managed_scope.get_managed_dir``) before
``hermes_cli.config`` and ``gateway.*`` are imported (Hermes reads the files at that import; the light modules the
guard itself imports open no file); ``tests/test_profile_config_guard_managed_contract.py`` pins the directory choice
and the two file names against ``load_managed_config`` / ``load_managed_env``.
"""

from __future__ import annotations

import os
import stat
from collections.abc import Iterable
from pathlib import Path

from .config_read import CONFIG_CAP, ConfigFileError, shown_path

MANAGED_FILES = ("config.yaml", ".env")  # what managed_scope.load_managed_config / load_managed_env read
_KINDS = (
    (stat.S_ISDIR, "directory"),
    (stat.S_ISFIFO, "FIFO"),
    (stat.S_ISSOCK, "socket"),
    (stat.S_ISCHR, "character device"),
    (stat.S_ISBLK, "block device"),
)


def _refusal(path: Path) -> str | None:
    """Why Hermes must not open *path* (``None``: it may, or it does not open it either)."""
    try:
        mode = os.stat(path)  # follows symlinks, as Hermes' open does; a FIFO is only stat'ed, never opened
    except OSError:
        return None
    if stat.S_ISREG(mode.st_mode):
        return f"larger than {CONFIG_CAP >> 20} MiB" if mode.st_size > CONFIG_CAP else None
    kind = next((name for test, name in _KINDS if test(mode.st_mode)), "unknown kind")
    return f"not a regular file ({kind})"


def refuse_special_file(path: Path) -> None:
    """Raise ``ConfigFileError`` when *path* is not a regular file within the cap (absent: fine)."""
    if (why := _refusal(path)) is not None:
        raise ConfigFileError(f"{shown_path(path)}: {why}")


def refuse_special_profile_configs(profile_dirs: Iterable[Path]) -> None:
    """Raise ``ConfigFileError`` for the first ``<dir>/config.yaml`` that is not a regular file within the cap."""
    for directory in profile_dirs:
        refuse_special_file(Path(directory) / "config.yaml")


def named_profile_dirs(root: Path) -> list[Path]:
    """The profile directories ``<root>/profiles/*`` that ``profiles_to_serve`` can list, by Hermes' own rule
    (``hermes_cli.profiles._iter_named_profile_dirs``: a directory with a valid id, not ``default``, carrying an
    identity marker file, not tombstoned), through the public names of ``hermes_constants``."""
    from hermes_constants import PROFILE_ID_RE, named_profile_has_identity, named_profile_is_deleted

    try:
        entries = sorted((root / "profiles").iterdir())
    except OSError:  # no profiles directory (the usual case); an unreadable one is Hermes' own error to report
        return []
    return [
        entry
        for entry in entries
        if entry.is_dir()
        and entry.name != "default"
        and PROFILE_ID_RE.fullmatch(entry.name.removesuffix("\n"))  # Hermes' `$` also admits one trailing newline
        and named_profile_has_identity(entry)
        and not named_profile_is_deleted(entry)
    ]


def refuse_unsafe_profile_configs() -> None:
    """The check for the Hermes home of this process (``HERMES_HOME``). Call it before the first Hermes import that
    loads ``hermes_cli.config`` (Hermes reads the managed-scope files at that import), so also before
    ``profiles_to_serve`` and ``read_gateway_config``. First the managed-scope ``config.yaml`` and ``.env``, then
    every named profile's ``config.yaml`` under the Hermes root, then the launch home's ``gateway.json`` (Hermes'
    ``load_legacy_gateway_json`` opens it with a blocking ``open()``)."""
    from hermes_constants import get_default_hermes_root, get_hermes_home

    refuse_special_managed_files()
    refuse_special_profile_configs(named_profile_dirs(get_default_hermes_root()))
    refuse_special_file(Path(get_hermes_home()) / "gateway.json")


def refuse_special_managed_files() -> None:
    """Hermes' managed scope (``$HERMES_MANAGED_DIR``, else ``/etc/hermes``; outside every Hermes home) reads its
    ``config.yaml`` and ``.env`` with a blocking ``read_text`` after a stat, at the import of ``hermes_cli.config``
    and in ``build_profile_secret_scope``. The directory is Hermes' own ``get_managed_dir()``; absent files skip."""
    from hermes_cli.managed_scope import get_managed_dir

    if (managed := get_managed_dir()) is not None:
        for name in MANAGED_FILES:
            refuse_special_file(managed / name)
