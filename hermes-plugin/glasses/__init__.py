# SPDX-License-Identifier: Apache-2.0
"""Hermes gateway platform plugin ``glasses`` (Wayfinch).

``register(ctx)`` registers the ``glasses`` platform with the gateway. Importing this package
and calling ``register`` must not import Hermes: the adapter module (which subclasses Hermes'
``BasePlatformAdapter``) is imported only when the gateway builds the adapter.

User allowlist: ``GLASSES_ALLOWED_USERS`` (comma-separated device ids, never ``*``). There is no
allow-all switch: ``allow_all_env`` is deliberately **not** registered, so the gateway never
consults ``GLASSES_ALLOW_ALL_USERS``; if it is set anyway (in any profile's ``.env``) the platform
is refused at build time and the adapter refuses connections and events at runtime
(``glasses.gate``).
"""

from __future__ import annotations

import importlib.util
import logging
from collections.abc import Callable
from typing import TYPE_CHECKING, Protocol

from . import config as _config
from . import handoff_guard as _handoff_guard
from . import reply_channel_io as _reply_channel_io
from . import status_wiring as _status_wiring
from .config import ALLOWED_USERS_ENV, MAX_MESSAGE_LENGTH, PLATFORM_NAME, validate_config

if TYPE_CHECKING:  # the adapter imports Hermes; never at run time outside the gateway
    from .adapter import GlassesAdapter, HermesPlatformConfig

logger = logging.getLogger(__name__)


class PluginContext(Protocol):
    """The part of Hermes' plugin context ``register`` uses (``hermes_cli.plugins``)."""

    def register_platform(
        self,
        name: str,
        label: str,
        adapter_factory: Callable[[HermesPlatformConfig], GlassesAdapter],
        check_fn: Callable[[], bool],
        **entry_kwargs: object,
    ) -> object:
        """Register a gateway platform; extra keywords go to Hermes' ``PlatformEntry``."""

    def register_hook(self, hook_name: str, callback: Callable[..., dict[str, str] | None]) -> None:
        """Register a lifecycle hook (``pre_tool_call`` is the hand-off loop guard, T1.154)."""


__all__ = ["register", "check_requirements", "validate_config", "is_connected"]

LABEL = "Glasses"
# Libraries the plugin may use, from the Hermes venv (ENGINEERING.md section 8; jsonschema needs Hermes' `mcp`
# extra); nothing is installed.
REQUIRED_MODULES = ("aiohttp", "jsonschema", "cryptography")

PLATFORM_HINT = (
    "The user reads replies on a small smart-glasses display. Start with a one- or two-sentence "
    "answer that stands on its own. If more detail is needed, give it in full after that."
)


def check_requirements() -> bool:
    """PASSIVE dependency probe (``check_fn``): importable right now? Never installs anything."""
    try:
        return all(importlib.util.find_spec(name) is not None for name in REQUIRED_MODULES)
    except (ImportError, ValueError):
        return False


def is_connected(platform_config: object) -> bool:
    """Configured for use: explicitly enabled in YAML and a valid config (no env auto-enable).

    Status screens call this repeatedly, so reasons are logged at DEBUG here (WARNING on build).
    """
    return bool(getattr(platform_config, "enabled", False)) and validate_config(
        platform_config, log_level=logging.DEBUG
    )


def _create_adapter(platform_config: HermesPlatformConfig) -> GlassesAdapter:
    from .adapter import GlassesAdapter  # imports Hermes; only inside the gateway

    return GlassesAdapter(platform_config)


def register(ctx: PluginContext) -> None:
    """Plugin entry point called by the Hermes plugin manager."""
    ctx.register_platform(
        name=PLATFORM_NAME,
        label=LABEL,
        adapter_factory=_create_adapter,
        check_fn=check_requirements,
        validate_config=validate_config,
        required_env=[],
        install_hint="aiohttp (Hermes messaging extras), jsonschema (Hermes mcp extra), cryptography",
        is_connected=is_connected,
        allowed_users_env=ALLOWED_USERS_ENV,
        # allow_all_env deliberately absent: registering it makes the gateway honour the switch
        # per event (gateway/authz_mixin.py:667-670).
        # send_message tool chunk size (tools/send_message_tool.py:608-615); the adapter class
        # carries the same value as MAX_MESSAGE_LENGTH for the gateway's own chunking (config.py).
        max_message_length=MAX_MESSAGE_LENGTH,
        platform_hint=PLATFORM_HINT,
        emoji="\U0001f453",
        allow_update_command=False,
    )
    logger.debug("glasses platform registered (config keys: %s)", ", ".join(_config.DEFAULTS))
    ctx.register_hook("pre_tool_call", _handoff_guard.pre_tool_call)
    for name, callback in _status_wiring.CALLBACKS.items():  # agent.status and provider errors (T1.351c)
        ctx.register_hook(name, callback)
    ctx.register_hook("pre_llm_call", _reply_channel_io.pre_llm_call)  # the second one: the reply-channel line
