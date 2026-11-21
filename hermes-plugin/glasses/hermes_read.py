# SPDX-License-Identifier: Apache-2.0
"""The Hermes readers behind ``glasses.hermes_facts`` (T1.335, moved code only): the quarantined Hermes import, the
profile and gateway config reads, the ``allow_all_users`` bridge, the unsafe-``.env`` problems and the toolset names.

Every function that imports Hermes does so inside its body and must run with the Hermes venv's python after the caller
has pointed ``HERMES_HOME`` at the Hermes home being checked. The T1.45 contract-test list in
``glasses.hermes_facts`` names the Hermes pieces each function copies or relies on. ``glasses.hermes_facts`` imports
these names, so ``hermes_facts.read_profile_config`` etc. stay valid; a patch on one of them must target the module
that calls it (``hermes_facts`` for the callers there, this module for the callers here).
"""

from __future__ import annotations

import copy
import os
import tempfile
from collections.abc import Callable, Iterable, Iterator, Mapping
from contextlib import contextmanager
from importlib import import_module
from pathlib import Path
from typing import Any

from . import hermes_refs as refs
from .config import PLATFORM_NAME
from .hermes_env import MAX_ENV_FILE_BYTES, allow_all_bridge, env_file_is_unsafe, environ_with

BRIDGED_FLAG = "_BRIDGED_ALLOW_ALL_USERS"  # gateway.config_loader at the pin


class HermesContractError(RuntimeError):
    """Hermes returned a shape this check does not know (names keys and types only, never values)."""


def section(config: Any, key: str) -> Mapping[str, Any]:
    """``config[key]`` as a mapping (missing/null = empty); ``HermesContractError`` for any other shape."""
    if not isinstance(config, Mapping):
        raise HermesContractError(f"the Hermes config is a {type(config).__name__}, not a mapping")
    value = config.get(key)
    if value is None:
        return {}
    if not isinstance(value, Mapping):
        raise HermesContractError(f"Hermes config section {key!r} is a {type(value).__name__}, not a mapping")
    return value


@contextmanager
def quarantined_import() -> Iterator[None]:
    """Run the block with a throwaway Hermes home (public ``set_hermes_home_override``).

    Importing ``hermes_cli.config`` (and so ``hermes_cli.tools_config``, ``gateway.config``) runs a config load,
    which creates the home skeleton and a backup in the home it resolves; under this override it does that in
    a temporary directory that is removed afterwards, never in the Hermes home being checked.
    """
    from hermes_constants import reset_hermes_home_override, set_hermes_home_override

    with tempfile.TemporaryDirectory(prefix="glasses-admin-") as scratch:
        token = set_hermes_home_override(scratch)
        try:
            yield
        finally:
            reset_hermes_home_override(token)


def merged_profile_config(home: Path) -> dict[str, Any]:
    """``DEFAULT_CONFIG`` deep-merged with ``<home>/config.yaml``, canonical keys, NOT expanded: the first steps of
    ``_load_config_impl`` (copy of its pure steps, T1.45 list). A file that does not parse raises."""
    user = refs.read_home_yaml(home)  # the bounded read first: a refused config.yaml needs no Hermes import (T1.328)
    from hermes_cli.config import DEFAULT_CONFIG, _canonicalize_config, _deep_merge

    if user is not None and not isinstance(user, dict):
        raise HermesContractError(f"a Hermes config.yaml is a {type(user).__name__}, not a mapping")
    merged = _deep_merge(copy.deepcopy(DEFAULT_CONFIG), user or {})
    return dict(_canonicalize_config(merged))


def read_profile_config(home: Path) -> dict[str, Any]:
    """The config of the profile at *home* as ``hermes_cli.config.load_config_readonly`` builds it, minus its
    writes: ``merged_profile_config`` with ``${VAR}`` expanded and the managed overlay (T1.45 list)."""
    from hermes_cli.config import _expand_env_vars, _merge_managed_overlay

    expanded, _managed = _merge_managed_overlay(_expand_env_vars(merged_profile_config(home)))
    return dict(expanded)


def read_gateway_config(home: Path) -> Any:
    """``gateway.config.load_gateway_config()`` for the data the check needs (``multiplex_profiles``,
    ``profile_routes``), minus its plugin discovery and config loads, which write (T1.45 list): the legacy
    ``gateway.json`` layer, the ``config.yaml`` layer with the managed overlay, the top-level key bridge."""
    from gateway import config_loader
    from gateway.config import GatewayConfig

    data = config_loader.load_legacy_gateway_json(Path(home))
    layers = config_loader.read_yaml_layers(Path(home))
    if layers:
        config_loader.bridge_toplevel_keys(layers, layers.get("gateway"), data)
    return GatewayConfig.from_dict(data)


def read_allow_all_bridge(home: Path) -> dict[str, str]:
    """The ``GATEWAY_ALLOW_ALL_USERS`` Hermes' bridge exports for ``allow_all_users`` of ``config.yaml`` (T1.45
    list): ``{}`` or ``{"GATEWAY_ALLOW_ALL_USERS": "true"}``. Run it inside the launch ``.env`` overlay."""
    from gateway import config_loader

    return allow_all_bridge(config_loader.read_yaml_layers(Path(home)))


@contextmanager
def allow_all_bridged(bridge: Mapping[str, str]) -> Iterator[None]:
    """What Hermes' bridge leaves behind at gateway start while the block runs: the environment variable and
    ``gateway.config_loader._BRIDGED_ALLOW_ALL_USERS`` (private; the default profile's secret scope seeds the grant
    from it, ``agent.secret_scope.build_profile_secret_scope``). Nothing when *bridge* is empty; restored."""
    from gateway import config_loader

    missing = object()
    before = getattr(config_loader, BRIDGED_FLAG, missing)
    with environ_with(bridge):
        try:
            if bridge:
                setattr(config_loader, BRIDGED_FLAG, True)
            yield
        finally:
            if bridge and before is missing:
                delattr(config_loader, BRIDGED_FLAG)
            elif bridge:
                setattr(config_loader, BRIDGED_FLAG, before)


def unsafe_env_problems(installed: Callable[[], Iterable[tuple[str, str | os.PathLike[str]]]]) -> tuple[str, ...]:
    """Gate problems for the installed profiles (*installed*: the list ``glasses.gate`` reads) whose ``.env`` is
    unsafe to open. Hermes' own reader would open it (a FIFO blocks for ever), so the gate is not run: it could
    not be checked. A profile list that cannot be read is left to the gate, which reports that itself."""
    from .gate import SCOPE_ERRORS

    try:
        listed = list(installed())
    except SCOPE_ERRORS:
        return ()
    return tuple(
        f"profile {name}: .env is not a regular file of at most {MAX_ENV_FILE_BYTES} bytes - "
        "the allow-all gate was not checked, fix or remove it"
        for name, path in listed
        if env_file_is_unsafe(Path(path))
    )


def known_toolsets() -> frozenset[str]:
    """The tool names a message may show: Hermes' static toolset table, the configurable ones and this plugin's own
    platform toolset (T1.45 list). A name from a config file that is none of them is only counted."""
    from hermes_cli.tools_config import CONFIGURABLE_TOOLSETS

    table = import_module("toolsets").TOOLSETS  # a top-level Hermes module: by name, the dev venv has no stub
    return frozenset(table) | {key for key, _label, _desc in CONFIGURABLE_TOOLSETS} | {f"hermes-{PLATFORM_NAME}"}
