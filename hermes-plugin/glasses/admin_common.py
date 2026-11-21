# SPDX-License-Identifier: Apache-2.0
"""Shared pieces of the ``glasses-admin`` subcommands (``admin.py`` and every ``admin_*.py`` import them at the
top): the exit codes, the Hermes home lookup, reading and validating the glasses platform of a Hermes config file,
and paths safe to print."""

from __future__ import annotations

import argparse
import sys
from collections.abc import Mapping
from pathlib import Path
from typing import NoReturn

from .config import PLATFORM_NAME, DependencyMissing, GlassesConfig, check
from .config_read import CONFIG_CAP as CONFIG_CAP  # re-exported: the CLI modules and their tests import these here
from .config_read import ConfigFileError as ConfigFileError
from .config_read import escape_code_point as escape_code_point  # re-exported: tests import it here
from .config_read import read_config_text
from .config_read import shown_path as shown_path
from .hermes_merge import LOCATIONS, PlatformView, platform_view

SECTION = ("gateway", "platforms", PLATFORM_NAME)
EXIT_OK, EXIT_FAILED, EXIT_UNREADABLE = 0, 1, 2


class SafeArgumentParser(argparse.ArgumentParser):
    """``ArgumentParser`` whose error text goes through ``shown_path`` (T1.331): argparse echoes the arguments it
    does not know (``unrecognized arguments: ...``) raw, and a shell glob can make one of them hold control bytes.
    Each space-separated token is escaped, or masked when it holds ``@`` or ``://`` (word by word: a part before a space
    of one argument is judged alone). Sub-parsers use this class too.
    The usage line, the exit code ``2`` and every other message are argparse's own."""

    def error(self, message: str) -> NoReturn:
        self.print_usage(sys.stderr)
        self.exit(2, f"{self.prog}: error: {' '.join(shown_path(token) for token in message.split(' '))}\n")


def backslash_streams() -> None:
    """stdout and stderr replace a character their encoding lacks with a backslash escape (``\\xNN`` up to U+00FF,
    ``\\uNNNN`` / ``\\UNNNNNNNN`` above; ``PYTHONIOENCODING=ascii``, a
    C locale): an error message never turns into a ``UnicodeEncodeError`` traceback."""
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            reconfigure(errors="backslashreplace")


class ConfigHasErrors(Exception):
    """The glasses config does not validate, so no state dir or signer setting can be resolved."""


def missing_cryptography(exc: ImportError) -> bool:
    """True when *exc* is the failed import of ``cryptography`` itself or one of its modules."""
    return (exc.name or "").partition(".")[0] == "cryptography"


def hermes_home(args: argparse.Namespace, env: Mapping[str, str]) -> Path:
    """``--hermes-home``, else ``$HERMES_HOME``, else ``~/.hermes``."""
    return Path(args.hermes_home or env.get("HERMES_HOME") or Path.home() / ".hermes")


def local_paths(args: argparse.Namespace, env: Mapping[str, str]) -> argparse.Namespace:
    """*args* with ``--config`` and ``--hermes-home`` as ``Path``s. ``Path`` collapses ``//``, so a URL in
    ``--config``, ``--hermes-home``, the ``$HERMES_HOME`` in use or the ``$HOME`` behind the default ``~/.hermes``
    is recognised on the raw string, before any conversion (``ConfigFileError``; the value is not shown). An empty
    ``$HERMES_HOME`` counts as unset, as in ``hermes_home``. Flags are declared as plain strings."""
    env_home = None if args.hermes_home is not None else env.get("HERMES_HOME") or None
    home_dir = env.get("HOME") if args.hermes_home is None and env_home is None else None
    sources = (("--config", args.config), ("--hermes-home", args.hermes_home), ("$HERMES_HOME", env_home))
    for name, value in (*sources, ("$HOME", home_dir)):
        if value is not None and "://" in str(value):
            raise ConfigFileError(f"{name}: not a local path (it contains '://'; the value is not shown)")
    paths = {key: None if getattr(args, key) is None else Path(getattr(args, key)) for key in ("config", "hermes_home")}
    return argparse.Namespace(**{**vars(args), **paths})


def glasses_config(args: argparse.Namespace, env: Mapping[str, str]) -> tuple[GlassesConfig, Path]:
    """The validated glasses config of ``--config`` (else ``<home>/config.yaml``) and the Hermes home."""
    home = hermes_home(args, env)
    cfg = check(read_platform_section(args.config or home / "config.yaml").extra).config
    if cfg is None:
        raise ConfigHasErrors("the glasses config has errors - run glasses-admin config check")
    return cfg, home


def read_platform_section(path: Path) -> PlatformView:
    """The glasses platform of a Hermes config file as the gateway merges it (``hermes_merge``);
    ``ConfigFileError`` otherwise.

    YAML errors are reported by position only: the offending line could hold a secret.
    """
    try:
        import yaml  # in the Hermes venv; only the CLI needs it
    except ImportError:
        raise DependencyMissing("PyYAML") from None

    where = shown_path(path)
    text = read_config_text(path, where)
    try:
        data = yaml.safe_load(text)
    except (yaml.YAMLError, RecursionError) as exc:  # a deeply nested file overflows the parser's stack
        mark = getattr(exc, "problem_mark", None)
        at = f" at line {mark.line + 1}, column {mark.column + 1}" if mark is not None else ""
        raise ConfigFileError(f"{where}: not valid YAML{at}") from None
    view = platform_view(data)
    if view is None:
        raise ConfigFileError(
            f"{where}: no {'.'.join(SECTION)} mapping (nor any other glasses block: {', '.join(LOCATIONS[1:])})"
        )
    return view
