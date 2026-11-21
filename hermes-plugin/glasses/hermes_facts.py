# SPDX-License-Identifier: Apache-2.0
"""Facts of a Hermes install for ``glasses-admin config check --live`` (``glasses.admin``), read without writing
anything into the Hermes home.

Hermes is imported only inside the functions of ``hermes_facts``, ``hermes_read`` (the readers moved out of this
module, T1.335) and ``hermes_env.read_env_file``; they must run with the Hermes venv's python after the caller has
pointed ``HERMES_HOME`` at the Hermes home being checked (``hermes_home_env``). The env-dependent facts see
``<home>/.env`` (``glasses.hermes_env``). Hermes' own loaders
create the home skeleton and a ``config.yaml.good`` backup, and importing ``hermes_cli.config``
already runs a config load: so Hermes is imported under a throwaway home (``quarantined_import``), and the
configs are read by ``read_gateway_config``/``read_profile_config``, which rebuild what the loaders return from
their pure helpers. Each routed profile is read under the public ``hermes_constants.set_hermes_home_override``.
An unexpected shape raises ``HermesContractError``.

T1.45 contract-test list -- private Hermes APIs and copied Hermes behaviour (pinned bf0203a794), each to
be pinned by a contract test so a Hermes bump fails loudly instead of drifting:

* ``hermes_cli.tools_config._get_platform_tools(config, platform) -> set[str]`` (private; design D5a).
* ``tools.transcription_tools._resolve_stt_language`` -- copied in ``hermes_facts.stt_language``:
  ``stt.<provider>.language`` (+ ``language_code`` for elevenlabs, tools/transcription_cloud.py:346) >
  ``stt.language`` > env ``tools.transcription_common.LOCAL_STT_LANGUAGE_ENV`` (imported, not copied).
* ``tools.approval_context._get_approval_timeout`` -- copied in ``hermes_facts.approvals_timeout``:
  ``int(approvals.timeout)``, 300 when missing or not a number (its upper clamp does not affect ``<= 0``).
* ``gateway.config._coerce_bool`` (private) -- copied in ``hermes_facts.gateway_enabled``, with ``_TRUTHY_STRINGS``
  (``1``/``true``/``yes``/``on``) from ``gateway/config.py``: how ``PlatformConfig.from_dict`` reads ``enabled``.
* ``gateway.platforms._shared`` -- imported for its side effect: ``glasses.gate`` then reads every profile.
* ``glasses.hermes_merge.platform_view`` -- copy of ``gateway.config_loader.merge_platform_sections``,
  ``PlatformConfig.from_dict`` (private ``PlatformConfig._TYPED_KEYS``) and the root-block bridge
  (``_bridged_keys``); differential test in tests/test_config_check_merge.py.
* ``hermes_read.read_profile_config`` -- copy of the pure steps of ``hermes_cli.config._load_config_impl``
  (``load_config_readonly`` writes the home skeleton and a backup): ``DEFAULT_CONFIG`` deep-merged
  (``_deep_merge``) with ``<home>/config.yaml``, ``_canonicalize_config``, ``_expand_env_vars``,
  ``_merge_managed_overlay`` (all private). Its ``max_turns`` relocation and last-known-good fallback are not
  copied (no fact here depends on them); a ``config.yaml`` that does not parse raises.
* ``hermes_read.read_gateway_config`` -- copy of the layers of ``gateway.config.load_gateway_config`` that
  carry ``multiplex_profiles`` and ``profile_routes``: ``gateway.config_loader.load_legacy_gateway_json``,
  ``read_yaml_layers``, ``bridge_toplevel_keys`` and ``GatewayConfig.from_dict``; its plugin discovery and
  platform env overrides are not copied (discovery loads the config, which writes).
* ``hermes_read.read_allow_all_bridge`` -- copy of the read in ``gateway.config_loader.bridge_core_env_settings``
  (private): ``allow_all_users`` at the top level of ``config.yaml``, else ``gateway.allow_all_users``, true
  for ``true``/``1``/``yes`` (any case) while ``GATEWAY_ALLOW_ALL_USERS`` is unset, becomes
  ``GATEWAY_ALLOW_ALL_USERS=true`` in ``os.environ`` and ``gateway.config_loader._BRIDGED_ALLOW_ALL_USERS`` (private
  module flag; the default profile's secret scope reads the grant through it) around ``glasses.gate.violations``
  (``allow_all_bridged``), so the gate sees what the gateway sees. The layers come from
  ``gateway.config_loader.read_yaml_layers``. Without it a config granting every sender access passed the check.
  Tests: tests/test_config_check_allow_all.py.
* ``hermes_read.known_toolsets`` -- ``toolsets.TOOLSETS`` and ``hermes_cli.tools_config.CONFIGURABLE_TOOLSETS``
  (module-level tables): the only tool names a message shows.
* ``hermes_read.quarantined_import`` -- relies on importing ``hermes_cli.config`` running a config load
  (``_inject_profile_env_vars``) under the home the context resolves; the throwaway home swallows it. The
  ``_get_platform_tools`` call (plugin discovery loads a config too) runs under it as well, so plugins
  installed under a profile's own home are not discovered by this check.
* ``hermes_env.read_env_file`` / ``environ_with`` -- ``agent.secret_scope.load_env_file`` (Hermes' ``.env``
  tokenizer; read only, never touches ``os.environ``) replaces ``hermes_cli.env_loader.load_hermes_dotenv``,
  which sanitises and rewrites the file. The file must be a regular file of at most 1 MiB; names that load code
  or move directories (``PATH``, ``LD_*``, ``PYTHON*``, ``HOME``, ``HERMES_PLUGINS_*`` ...) are not overlaid.
  ``hermes_facts`` overlays ``<home>/.env`` on the process environment around ``read_gateway_config``, the allow-all
  gate and each profile's ``read_profile_config`` only (never around Hermes' plugin discovery), and each profile
  read overlays that profile's own ``.env`` on top for its ``${VAR}`` refs (the gateway resolves a routed profile's
  refs against its secret scope). ``HERMES_LOCAL_STT_LANGUAGE`` comes from the launch ``.env``, else the launch
  environment. Not loaded: ``.op.env``, the managed ``.env``, external secret sources. The environment is
  restored afterwards. Environment references are not evaluated by the check (T1.196a): a field of ``config.yaml``
  that holds ``${`` is not compared with anything and prints one fixed line (``glasses.hermes_refs``, decided from
  the raw text); nothing is masked, and a route profile that is not served is the fixed ``HIDDEN_NAME``.
* ``hermes_env.silenced_hermes`` -- ``logging.disable`` and a warnings filter around every Hermes call (quoted values).
* ``profile_config_guard`` -- copy of ``_iter_named_profile_dirs``, of ``profile_is_standalone``'s stat-before-open,
  of ``load_legacy_gateway_json``'s file and of the managed files; test_profile_config_guard{,_managed}_contract.py.
* Shapes asserted at run time (``HermesContractError``, a clear error, never a silent default):
  the profile config is a mapping, its ``stt``/``approvals`` are mappings or null,
  ``_get_platform_tools`` returns a set of names.

Public Hermes APIs used instead of copies: ``hermes_constants.set/reset_hermes_home_override`` and
``get_hermes_home``, ``tools.clarify_gateway.resolve_clarify_timeout``, ``hermes_cli.managed_scope.get_managed_dir``,
``gateway.profile_routing.match_profile_route``, ``hermes_cli.profiles.profiles_to_serve``.
"""

from __future__ import annotations

import os
from collections.abc import Mapping
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from . import hermes_refs as refs
from . import profile_config_guard
from .config import PLATFORM_NAME, GlassesConfig
from .hermes_env import (  # noqa: F401 - re-exported: the tests use hermes_facts.HOME_ENV and .hermes_home_env
    HOME_ENV,
    environ_with,
    hermes_home_env,
    name_if_served,
    read_env_file,
    silenced_hermes,
)
from .hermes_read import (
    HermesContractError,
    allow_all_bridged,
    known_toolsets,
    merged_profile_config,
    quarantined_import,
    read_allow_all_bridge,
    read_gateway_config,
    read_profile_config,
    section,
    unsafe_env_problems,
)

DEFAULT_PROFILE = "default"
DEFAULT_APPROVALS_TIMEOUT = 300  # tools/approval_context.py _get_approval_timeout at the pin
# Per-provider aliases of stt.<provider>.language (tools/transcription_cloud.py:346 at the pin).
STT_LANGUAGE_ALIASES: Mapping[str, tuple[str, ...]] = {"elevenlabs": ("language_code",)}


@dataclass(frozen=True)
class ProfileFacts:
    """What --live needs from one Hermes profile, resolved the way Hermes resolves it."""

    stt_provider: str
    stt_language: str
    glasses_tools: frozenset[str]
    api_server_tools: frozenset[str] | None  # the glasses parity source (design D5a); None: no such YAML list set
    clarify_timeout: int
    approvals_timeout: int
    # Fields config.yaml writes as an environment reference (``glasses.hermes_refs``): not evaluated, and the field
    # above holds the value that raises no problem (stt_provider a placeholder, no language, equal empty
    # tool sets, clarify timeout 0, approvals timeout 1); ``glasses.admin`` prints one fixed line per name.
    unchecked: tuple[str, ...] = ()


@dataclass(frozen=True)
class HermesFacts:
    served: frozenset[str]  # profiles this gateway serves
    # lane -> profile of its glasses:<lane> route (absent = default): a served profile, else ``HIDDEN_NAME``
    routes: Mapping[str, str]
    profiles: Mapping[str, ProfileFacts]
    gate_problems: tuple[str, ...] = ()
    known_toolsets: frozenset[str] = frozenset()  # the only tool names a message may show (anything else: a count)
    # Always empty and ignored since T1.196a (``admin_names.mask_lines`` no longer masks): no environment value is
    # kept in the facts. Dropped together with the ``mask_lines`` call of ``glasses.admin``.
    env_values: frozenset[str] = frozenset()
    # Gateway fields written as an environment reference (``glasses.hermes_refs``): routing is then not evaluated
    # (no served profile, no route, no profile facts) and ``glasses.admin`` prints one fixed line per name.
    unchecked: tuple[str, ...] = ()


def lanes_to_route(cfg: GlassesConfig) -> tuple[str, ...]:
    """The configured lanes, or the home lane when only per-device lanes are used."""
    return cfg.lanes or ((cfg.home_lane,) if cfg.home_lane else ())


GATEWAY_TRUE_STRINGS = frozenset({"1", "true", "yes", "on"})  # gateway/config.py _TRUTHY_STRINGS at the pin


def gateway_enabled(value: Any) -> bool:
    """Whether the gateway starts a platform whose ``enabled`` is *value* (copy of ``gateway.config._coerce_bool``
    with default ``False``, T1.45 list): absent = no; a string is true only for ``1``/``true``/``yes``/``on``
    (any case, stripped; the falsy and unrecognised tokens are false); any other value is its truthiness."""
    if value is None:
        return False
    if isinstance(value, str):
        return value.strip().lower() in GATEWAY_TRUE_STRINGS
    return bool(value)


def approvals_timeout(config: Mapping[str, Any]) -> int:
    try:  # copy of tools/approval_context.py _get_approval_timeout (T1.45 list)
        return int(section(config, "approvals").get("timeout", DEFAULT_APPROVALS_TIMEOUT))
    except (TypeError, ValueError):
        return DEFAULT_APPROVALS_TIMEOUT


def stt_language(stt: Mapping[str, Any], provider: str, env_language: str = "") -> str:
    """The language hint Hermes uses (copy of tools/transcription_tools.py ``_resolve_stt_language``, T1.45
    list): first non-empty of ``stt.<provider>.language`` (+ aliases), ``stt.language`` and
    ``HERMES_LOCAL_STT_LANGUAGE`` (*env_language*); ``""`` = auto-detect."""
    per = stt.get(provider) if provider else None
    keys = ("language", *STT_LANGUAGE_ALIASES.get(provider, ()))
    candidates = [per.get(k) for k in keys] if isinstance(per, Mapping) else []
    candidates += [stt.get("language"), env_language]
    return next((c.strip() for c in candidates if isinstance(c, str) and c.strip()), "")


def _tool_names(tools: Any) -> frozenset[str]:
    if not isinstance(tools, (set, frozenset)) or not all(isinstance(t, str) for t in tools):
        raise HermesContractError(f"_get_platform_tools returned a {type(tools).__name__}, not a set of names")
    return frozenset(tools)


def profile_facts(home: Path, launch_env: Mapping[str, str] | None = None) -> ProfileFacts:
    """One profile, read the way Hermes reads it (defaults, canonical keys, env expansion, managed overlay).

    The whole read runs under a throwaway Hermes home: ``_get_platform_tools`` discovers plugins, which loads the
    config of the home it resolves (and creates its skeleton); the profile's own files are read by path. Plugins
    installed under the profile's home are therefore not discovered (T1.45 list). ``${VAR}`` in the profile's
    config.yaml sees the process environment overlaid with *launch_env* (the launch home's ``.env``, see
    ``hermes_facts``) and the profile's own ``.env``: the gateway resolves a routed profile's refs against that
    profile's secret scope. The overlay covers the config read only, never the plugin discovery.

    A field the raw ``config.yaml`` writes as an environment reference is not evaluated (``glasses.hermes_refs``).
    """
    launch_env = launch_env or {}
    with quarantined_import():
        from hermes_cli.tools_config import _get_platform_tools
        from tools.clarify_gateway import resolve_clarify_timeout
        from tools.transcription_common import LOCAL_STT_LANGUAGE_ENV

        env_language = launch_env.get(LOCAL_STT_LANGUAGE_ENV, os.environ.get(LOCAL_STT_LANGUAGE_ENV, ""))
        skip = refs.profile_unchecked(merged_profile_config(home))
        with environ_with({**launch_env, **read_env_file(home)}):
            config = read_profile_config(home)
        stt = section(config, "stt")
        provider = str(stt.get("provider") or "")

        def tools(platform: str) -> frozenset[str]:
            return _tool_names(_get_platform_tools(config, platform))

        def parity() -> frozenset[str] | None:  # never the telegram list, nor Hermes' default for a missing list
            return tools(refs.PARITY_SOURCE) if refs.saved_list(config, refs.PARITY_SOURCE) else None

        return ProfileFacts(
            stt_provider=refs.unless_unchecked(refs.STT_PROVIDER, skip, refs.NOT_CHECKED_PLACEHOLDER, lambda: provider),
            stt_language=refs.unless_unchecked(
                refs.STT_LANGUAGE, skip, "", lambda: stt_language(stt, provider, env_language)
            ),
            glasses_tools=refs.unless_unchecked(refs.TOOLSETS, skip, frozenset(), lambda: tools(PLATFORM_NAME)),
            api_server_tools=refs.unless_unchecked(refs.TOOLSETS, skip, frozenset(), parity),
            clarify_timeout=refs.unless_unchecked(refs.CLARIFY, skip, 0, lambda: resolve_clarify_timeout(config)),
            approvals_timeout=refs.unless_unchecked(refs.APPROVALS, skip, 1, lambda: approvals_timeout(config)),
            unchecked=tuple(sorted(skip)),
        )


def hermes_facts(cfg: GlassesConfig) -> HermesFacts:
    """Facts from the Hermes install of ``HERMES_HOME``, read without writing (Hermes imported here only).

    Env-dependent facts (``${VAR}`` in config.yaml, ``HERMES_LOCAL_STT_LANGUAGE``, the ``allow_all_users``
    bridge) are evaluated against the environment the gateway sees: the process environment overlaid with
    ``<home>/.env`` (the gateway's startup load overrides the shell with it), around the pure config reads and the
    allow-all gate only, restored when each returns. Hermes' log records and warnings are silenced: they quote
    config values."""
    with silenced_hermes():
        return _hermes_facts(cfg)


def _hermes_facts(cfg: GlassesConfig) -> HermesFacts:
    profile_config_guard.refuse_unsafe_profile_configs()  # first: Hermes opens these files while it is imported
    with quarantined_import():
        import agent.secret_scope  # noqa: F401 - glasses.gate reads every profile scope through it
        import gateway.config_loader  # noqa: F401 - imported here, read_gateway_config needs it
        import gateway.platforms._shared  # noqa: F401 - once loaded, glasses.gate reads every profile scope
        from gateway.profile_routing import match_profile_route
        from hermes_cli.profiles import profiles_to_serve
        from hermes_constants import get_hermes_home

        known = known_toolsets()
    from . import gate

    home = get_hermes_home()
    launch_env = read_env_file(home)
    unchecked = refs.gateway_unchecked(refs.read_raw_yaml(home))  # from the raw text: the environment is not looked at
    routing = not unchecked & refs.ROUTING_FIELDS
    with environ_with(launch_env):
        gw = read_gateway_config(home) if routing else None
        bridge = {} if refs.ALLOW_ALL in unchecked else read_allow_all_bridge(home)
    served: dict[str, Path] = {}
    routes: dict[str, str] = {}
    if gw is not None:
        served = {name: Path(path) for name, path in profiles_to_serve(bool(gw.multiplex_profiles))}
        for lane in lanes_to_route(cfg):
            route = match_profile_route(gw.profile_routes or [], PLATFORM_NAME, chat_id=f"{PLATFORM_NAME}:{lane}")
            routes[lane] = name_if_served(route.profile if route else DEFAULT_PROFILE, served)
    profiles = {name: profile_facts(served[name], launch_env) for name in set(routes.values()) if name in served}
    unsafe = unsafe_env_problems(lambda: profiles_to_serve(True, include_standalone=True, include_parked=True))
    with environ_with(launch_env), allow_all_bridged(bridge):  # the gate also reads every profile's .env itself
        problems = unsafe or tuple(gate.violations())
    problems += (refs.ALLOW_ALL_PROBLEM,) if refs.ALLOW_ALL in unchecked else ()
    return HermesFacts(
        frozenset(served), routes, profiles, problems, known, unchecked=tuple(sorted(unchecked & refs.ROUTING_FIELDS))
    )
