# SPDX-License-Identifier: Apache-2.0
"""The one bounded read of a Hermes ``config.yaml`` (T1.325, shared since T1.328): the CLI's ``--config`` file
(``admin_common``) and the config of the launch home and of every routed profile that ``config check --live`` reads
(``hermes_refs``, ``hermes_facts``). It also owns the escaping of a path or name in a message (T1.330): ``shown_path``
and ``escape_code_point`` (re-exported by ``admin_common``; ``admin_list`` escapes device names with the latter).
File I/O, so it is an adapter (``.importlinter``: no core module imports it)."""

from __future__ import annotations

import contextlib
import os
import stat
from pathlib import Path
from typing import Any

from .config_core import may_hold_credentials

CONFIG_CAP = 1 << 20  # a Hermes config is a few KiB; more than 1 MiB is not one (and is never read whole into memory)


class ConfigFileError(Exception):
    """The Hermes config file cannot be read or has no glasses section (message names no value)."""


def escape_code_point(char: str) -> str:
    """One character as ``\\xNN`` (up to U+00FF), ``\\uNNNN`` (up to U+FFFF) or ``\\UNNNNNNNN``, lower-case hex."""
    code = ord(char)
    if code <= 0xFF:
        return f"\\x{code:02x}"
    return f"\\u{code:04x}" if code <= 0xFFFF else f"\\U{code:08x}"


def shown_path(path: Any) -> str:
    """*path* for a message, unless it contains ``@`` or ``://`` (it could carry credentials). Otherwise a
    backslash is doubled and every character ``str.isprintable`` refuses (C0, DEL, C1, line and paragraph
    separators, bidi and other format characters, non-ASCII spaces, tag characters, lone surrogates) becomes
    ``\\xNN`` / ``\\uNNNN`` / ``\\UNNNNNNNN``: no forged or repainted line. The output is injective as a string (two
    different paths without ``@`` or ``://`` never print the same text); on a screen two paths can still look alike
    (printable invisibles and combining marks pass ``isprintable``)."""
    text = str(path)
    if may_hold_credentials(text):
        return "<path not shown: it contains '@' or '://'>"
    return "".join("\\\\" if char == "\\" else char if char.isprintable() else escape_code_point(char) for char in text)


def read_config_text(path: Path, where: str, encoding: str = "utf-8") -> str:
    """The text of the regular file *path* of at most ``CONFIG_CAP`` bytes; ``ConfigFileError`` otherwise.

    The open is ``O_NONBLOCK`` (a FIFO named by ``--config`` or sitting in a profile must not block it) and follows
    symlinks, as before: a symlinked Hermes config is a normal setup. The kind is checked on the open descriptor, so
    a swap after the open changes nothing, and a directory or device is refused before any read. The descriptor is
    closed on every path.
    """
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NONBLOCK | os.O_CLOEXEC)
    except OSError as exc:
        raise ConfigFileError(f"{where}: cannot read ({type(exc).__name__})") from None
    try:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise ConfigFileError(f"{where}: not a regular file")
        chunks: list[bytes] = []
        left = CONFIG_CAP + 1  # one byte over the cap tells "exactly the cap" from "more"
        while left > 0 and (chunk := os.read(fd, left)):
            chunks.append(chunk)
            left -= len(chunk)
        if left <= 0:
            raise ConfigFileError(f"{where}: larger than {CONFIG_CAP >> 20} MiB")
        return b"".join(chunks).decode(encoding)
    except (OSError, UnicodeDecodeError) as exc:
        raise ConfigFileError(f"{where}: cannot read ({type(exc).__name__})") from None
    finally:
        with contextlib.suppress(OSError):  # the kernel frees the descriptor even when close(2) reports an error
            os.close(fd)
