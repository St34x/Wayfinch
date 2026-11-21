# SPDX-License-Identifier: Apache-2.0
"""The environment side of ``glasses.hermes_facts``: ``<home>/.env`` read-only, the overlay it makes on
``os.environ`` while the pure config reads run, the one rule for a route name, and Hermes' log silence.

``<home>/.env`` is data, not code. The check does not evaluate an environment reference (``${VAR}``) of
``config.yaml``: it skips the field and prints one fixed line (``glasses.hermes_refs``). Nothing is masked or compared
with a value, because "this text equals / contains a value" would show in the output (an oracle for whoever edits
``config.yaml``); a name from a config file is printed only if it comes from a set that exists without any
environment value (``name_if_served``, the toolset table, the gate-line shape; see the ``glasses.admin`` docstring).
A name that makes Hermes load code or touch another directory (``PATH``, ``LD_*``, ``PYTHON*``, ``HOME``, the plugin
and managed-overlay switches ...) is not overlaid (``overlay_name_ok``). The file must be a regular file of at most
``MAX_ENV_FILE_BYTES`` (no FIFO that blocks the read, no symlink out of the home, no huge file), else it counts as
absent. The T1.45 contract-test list in ``glasses.hermes_facts`` names the Hermes pieces used here.
"""

from __future__ import annotations

import logging
import os
import re
import stat
import warnings
from collections.abc import Container, Iterator, Mapping
from contextlib import contextmanager
from pathlib import Path
from typing import Any

from .config_access import GATEWAY_ALLOW_ALL_ENV, HERMES_TRUTHY
from .config_read import shown_path

HOME_ENV = "HERMES_HOME"
MAX_ENV_FILE_BYTES = 1 << 20
# Not an identifier, so ``admin_names.shown_name`` never shows it.
HIDDEN_NAME = "<a profile name this gateway does not serve>"
# Names Hermes reads to find code or directories (plugin discovery, the managed overlay, the dynamic loader, the
# interpreter, the home): never overlaid, whatever the file says.
NOT_OVERLAID_NAMES = frozenset({
    "PATH",
    "HOME",
    "USERPROFILE",
    "TMPDIR",
    "TMP",
    "TEMP",
    "HERMES_BUNDLED_PLUGINS",
    "HERMES_ENABLE_PROJECT_PLUGINS",
    "HERMES_MANAGED_DIR",
})
NOT_OVERLAID_PREFIXES = ("LD_", "DYLD_", "PYTHON", "XDG_", "HERMES_PLUGINS_")
# ``$NAME`` (ASCII word characters) or ``${...}`` with any text up to a closing brace (an environment name can hold
# other characters): CPython's ``_varpattern`` with the closing brace required, since ``${NAME`` is never expanded.
# Tested on the text alone, whatever the environment holds.
VARIABLE_REFERENCE = re.compile(r"\$(\w+|\{[^}]*\})", re.ASCII)


def launch_home_text(home: Path) -> str:
    """The exact ``HERMES_HOME`` text ``hermes_home_env`` sets."""
    return str(Path(home).absolute())


def home_text_problem(home: Path) -> str | None:
    """Why ``--live`` refuses *home*, or ``None`` (T1.331). Pinned Hermes resolves ``HERMES_HOME`` with ``.strip()``
    and ``expandvars`` (``hermes_constants.get_process_hermes_home``), while the static half reads
    ``<home>/config.yaml`` literally: a text those two change would check another install than the one named. The
    ``$NAME`` / ``${...}`` test is on the text alone (``VARIABLE_REFERENCE``), never on the environment: a name that
    is unset here may be set by the ``.env`` the check overlays or by the environment Hermes starts with, and the
    answer must not depend on a file that is read only after this test. The third step, ``expanduser``, cannot
    change an absolute text (it only acts on a leading ``~``; ``absolute()`` puts the working directory in front),
    so it is not tested. Needs no Hermes import and reads no file."""
    text = launch_home_text(home)
    if text == text.strip() and not VARIABLE_REFERENCE.search(text):
        return None
    return (
        f"--live: Hermes would read the Hermes home {shown_path(home)} as another path (whitespace at its end, "
        f"or a $VARIABLE in it) — pass a home without them (nothing was read)"
    )


@contextmanager
def hermes_home_env(home: Path) -> Iterator[None]:
    """``HERMES_HOME=<home>`` in this process while the block runs (set before any Hermes import)."""
    before = os.environ.get(HOME_ENV)
    os.environ[HOME_ENV] = launch_home_text(home)
    try:
        yield
    finally:
        if before is None:
            os.environ.pop(HOME_ENV, None)
        else:
            os.environ[HOME_ENV] = before


@contextmanager
def silenced_hermes() -> Iterator[None]:
    """No log record and no warning of Hermes reaches stderr while the block runs: they quote config values (a
    rejected route's profile name, an expanded ``${VAR}``)."""
    previous = logging.root.manager.disable
    logging.disable(logging.CRITICAL)
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            yield
    finally:
        logging.disable(previous)


def overlay_name_ok(name: str, value: str) -> bool:
    """Whether ``name=value`` of a ``.env`` may be put on ``os.environ`` (not the home, not code-loading, and
    nothing ``os.environ`` itself refuses)."""
    if not name or name == HOME_ENV or "=" in name or "\x00" in name + value:
        return False
    return name not in NOT_OVERLAID_NAMES and not name.startswith(NOT_OVERLAID_PREFIXES)


def env_file_is_unsafe(home: Path) -> bool:
    """Whether ``<home>/.env`` exists but is not a regular file of at most ``MAX_ENV_FILE_BYTES``: opening it could
    block (FIFO), follow a link out of the home or read without end."""
    try:
        info = (Path(home) / ".env").lstat()
    except OSError:
        return False
    return not stat.S_ISREG(info.st_mode) or info.st_size > MAX_ENV_FILE_BYTES


def read_env_file(home: Path) -> dict[str, str]:
    """``<home>/.env`` as Hermes parses a profile's file (``agent.secret_scope.load_env_file``: read only, it
    never touches ``os.environ``), reduced to what may be overlaid (``overlay_name_ok``); absent, unreadable or
    unsafe (``env_file_is_unsafe``) = ``{}``. Hermes' own process-wide loader (``env_loader.load_hermes_dotenv``)
    normalises and rewrites the file: not used (T1.45).
    """
    path = Path(home) / ".env"
    if env_file_is_unsafe(home) or not path.is_file():
        return {}
    from agent.secret_scope import load_env_file

    return {k: v for k, v in load_env_file(path).items() if overlay_name_ok(k, v)}


@contextmanager
def environ_with(values: Mapping[str, str]) -> Iterator[None]:
    """``os.environ`` overlaid with *values* while the block runs; restored exactly afterwards."""
    saved = {name: os.environ.get(name) for name in values}
    try:
        os.environ.update(values)
        yield
    finally:
        for name, before in saved.items():
            if before is None:
                os.environ.pop(name, None)
            else:
                os.environ[name] = before


def name_if_served(name: str, served: Container[str]) -> str:
    """A routed profile *name* Hermes returned if this gateway serves it, else ``HIDDEN_NAME``, whatever the name
    looks like. A served name comes from Hermes' profile list, not from the config; any other name is config text (a
    ``${VAR}`` may have expanded to it) and is never printed. There is deliberately no other input: whether the name
    equals, contains or is padded around an environment value must not decide anything (T1.196a)."""
    return name if name in served else HIDDEN_NAME


def allow_all_granted(layers: Any) -> bool:
    """Whether ``config.yaml`` grants ``allow_all_users`` the way Hermes' bridge reads it
    (``gateway.config_loader.bridge_core_env_settings``): top-level key, else ``gateway.allow_all_users``;
    ``true``/``1``/``yes`` in any case. *layers* is ``gateway.config_loader.read_yaml_layers`` of the home."""
    if not isinstance(layers, dict):
        return False
    value = layers.get("allow_all_users")
    gateway = layers.get("gateway")
    if value is None and isinstance(gateway, dict):
        value = gateway.get("allow_all_users")
    return str(value).lower() in HERMES_TRUTHY


def allow_all_bridge(layers: Any) -> dict[str, str]:
    """What the bridge would put on ``os.environ`` at gateway start: ``GATEWAY_ALLOW_ALL_USERS=true`` for a grant
    in ``config.yaml``, unless the variable is already set (an explicit env var wins). Call it inside the launch
    ``.env`` overlay: that is the environment the bridge sees."""
    if os.environ.get(GATEWAY_ALLOW_ALL_ENV) or not allow_all_granted(layers):
        return {}
    return {GATEWAY_ALLOW_ALL_ENV: "true"}
