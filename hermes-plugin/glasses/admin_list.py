# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin list``: the devices of the signer-published registry (T1.15f; display only, writes nothing).

    python -m glasses.admin list [--config FILE] [--hermes-home DIR]

Nothing here decides access. Prints the devices of the signer-published ``devices.json`` in registry order, read
through the T1.179 read-only reader (``registry_signer_file``: owner = the signer user, 0640 or stricter, regular
file, no symlink; fail closed), with ``$state_dir/last-seen.json`` and the deny overlay
``$state_dir/revoked-local.json``. Run it as the plugin's own user: those two state files must be owned by the
effective user, and ``devices.json`` must be readable by it (the signer's group); as another user (root, the
operator's login) it exits 1 with the ``RegistryPermissionError`` line below. One header line, one line per device,
columns separated by two spaces: ``<deviceId>  <state>  <last seen YYYY-MM-DD HH:MM UTC | never>
<created YYYY-MM-DD>  <lanes, comma-separated, - for none>  <name>``; state is ``active``, ``revoked`` (the signer's
file) or ``revoked-local`` (the overlay only). The name comes last and is escaped (``escape_name``: a backslash and
every character that is not ``str.isprintable()`` become ``\\xNN``, ``\\uNNNN`` or ``\\UNNNNNNNN``); the other
columns are shown only in their strict ASCII shape (a date that does not look like one prints ``?``). The last line
is ``<n> device(s), <m> active and never seen``, with `` - revoke any you do not recognise`` appended when m > 0
(R7). Never printed: a token, ``tokenSha256``, a certificate fingerprint or body, a path, file content. No
``--json``.

Exit status: 0 = printed (also with no devices); 1 = a file refused (one fixed line, no device line: the file name,
what kind of refusal, the error type): ``RegistryMissingError`` (``devices.json`` not published yet),
``RegistryPermissionError`` (not readable as this user, owner or mode wrong, symlink: not a corrupt file) or
``RegistryCorruptError`` (malformed, too large, not a regular file); also a config with errors or a ``signer.user``
the reader refuses; 2 = an unreadable config, a ``://`` in ``--config``/``--hermes-home``/``$HERMES_HOME``/``$HOME``,
``signer.public_dir`` or ``signer.user`` not set (the line names the key), a missing module or a usage error.
"""

from __future__ import annotations

import argparse
import re
from collections.abc import Callable, Mapping
from pathlib import Path
from typing import Any, TextIO, TypeVar

from . import registry_signer_file, signer_client
from . import signer_protocol as proto
from .admin_common import (
    EXIT_FAILED,
    EXIT_OK,
    EXIT_UNREADABLE,
    ConfigFileError,
    ConfigHasErrors,
    glasses_config,
    local_paths,
)
from .config import DependencyMissing, resolve_state_dir
from .config_read import escape_code_point
from .registry import Device, RegistryPermissionError
from .registry_parse import FILE_NAME, RegistryCorruptError, RegistryError

_T = TypeVar("_T")

_DATE_RE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}")  # not \d: that matches the digits of every script
# LastSeen._load drops a corrupt last-seen.json; the next write of the plugin replaces it
_SEEN_HINT = " - the plugin replaces it at the next device login"
_LIST_HEADER = "  ".join(["deviceId", "state", "last seen (UTC)", "created", "lanes", "name"])
_LIST_HELP = (
    "list the devices of the signer-published registry (read-only; no token, hash or fingerprint is printed; "
    "run it as the plugin's user; exit 0 printed; 1 a registry file refused (missing, not readable as this user, "
    "corrupt) or config errors; 2 unreadable config, a :// in --config/--hermes-home/$HERMES_HOME/$HOME, a signer "
    "key not set, a missing module or usage error)"
)


def escape_name(name: str) -> str:
    """*name* safe to print: a backslash and each unprintable character become ``\\xNN``, ``\\uNNNN`` or
    ``\\UNNNNNNNN`` (as ``str.isprintable`` decides)."""
    return "".join(char if char != "\\" and char.isprintable() else escape_code_point(char) for char in name)


def _device_row(device: Device, state: str, seen: str | None) -> str:
    """One output line; the id, lanes, time columns are shown in their validated shape only, the name escaped."""
    when = f"{seen[:10]} {seen[11:16]}" if seen is not None else "never"  # seen: _TIME_RE-checked by the reader
    created = device.created_at[:10] if _DATE_RE.fullmatch(device.created_at[:10]) else "?"
    columns = (device.device_id, state, when, created, ",".join(device.lanes) or "-", escape_name(device.name))
    return "  ".join(columns)


def _refusal_text(what: str, cause: Exception) -> str:
    """Fixed text for a refused file: which file, which kind of refusal, the error type; never the error text."""
    kind = type(cause).__name__
    if isinstance(cause, registry_signer_file.RegistryMissingError):
        return f"list: {what} is missing - the signer has not published it ({kind})"
    if isinstance(cause, RegistryPermissionError):
        return (
            f"list: {what} is not readable as this user, or its owner or mode is wrong ({kind}) - "
            "run list as the plugin's user (a member of the signer's group)"
        )
    if isinstance(cause, RegistryCorruptError):
        hint = _SEEN_HINT if what == registry_signer_file.LAST_SEEN_NAME else ""
        return f"list: {what} is malformed, too large or not a regular file ({kind}){hint}"
    return f"list: {what} is refused or unreadable ({kind})"


class ListRefused(Exception):
    """A file ``list`` reads is refused or unreadable; the message is fixed text (see ``_refusal_text``)."""

    def __init__(self, what: str, cause: Exception) -> None:
        super().__init__(_refusal_text(what, cause))


def _read_part(what: str, reader: Callable[[], _T]) -> _T:
    try:
        return reader()
    except RegistryError as exc:
        raise ListRefused(what, exc) from None


def _list_lines(state_dir: Path, registry: registry_signer_file.SignerFileRegistry) -> list[str]:
    """Every output line, or a ``ListRefused``; nothing is printed before all three files are read."""
    devices = _read_part(FILE_NAME, registry.list)
    overlay = _read_part(registry_signer_file.OVERLAY_NAME, lambda: registry_signer_file.DenyOverlay(state_dir))
    seen = _read_part(registry_signer_file.LAST_SEEN_NAME, lambda: registry_signer_file.load_last_seen(state_dir))
    lines, unseen = [_LIST_HEADER], 0
    for device in devices:
        state = "revoked" if device.revoked_at is not None else "active"
        if state == "active" and overlay.is_denied(device.device_id):
            state = "revoked-local"
        unseen += state == "active" and device.device_id not in seen
        lines.append(_device_row(device, state, seen.get(device.device_id)))
    note = " - revoke any you do not recognise" if unseen else ""
    lines.append(f"{len(devices)} device(s), {unseen} active and never seen{note}")
    return lines


def list_devices(args: argparse.Namespace, env: Mapping[str, str], out: TextIO) -> int:
    try:
        cfg, home = glasses_config(local_paths(args, env), env)
        registry = registry_signer_file.signer_file_registry(cfg, grant=False)  # no overlay, lanes as the signer stored
    except (ConfigFileError, DependencyMissing, signer_client.NotConfigured) as exc:
        print(f"error: {exc}", file=out)
        return EXIT_UNREADABLE
    except ConfigHasErrors as exc:
        print(f"error: list: {exc}", file=out)
        return EXIT_FAILED
    except proto.SignerError as exc:  # signer.user unknown, root or the plugin's own user: no reader can be made
        print(f"error: list: {exc.message}", file=out)
        return EXIT_FAILED
    try:
        lines = _list_lines(resolve_state_dir(cfg, home), registry)
    except ListRefused as exc:
        print(f"error: {exc}", file=out)
        return EXIT_FAILED
    print("\n".join(lines), file=out)
    return EXIT_OK


def register(commands: Any) -> None:
    """Add ``list`` to the ``glasses-admin`` subcommands (*commands* from ``add_subparsers``)."""
    cmd = commands.add_parser("list", help=_LIST_HELP, description=_LIST_HELP)
    cmd.add_argument("--config", help="Hermes config.yaml (default: $HERMES_HOME/config.yaml)")
    cmd.add_argument("--hermes-home", help="Hermes home (default: $HERMES_HOME, else ~/.hermes)")
    cmd.set_defaults(run=list_devices)
