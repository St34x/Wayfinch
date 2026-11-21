# SPDX-License-Identifier: Apache-2.0
"""The gateway's route table for ``lane_agents`` (adapter; imports Hermes, so only inside the running gateway).

``read(runner)`` takes the table once from the running ``GatewayRunner`` (the adapter's ``gateway_runner``, set by
the gateway before ``connect()``) when the frame router is bound: ``runner.config.multiplex_profiles`` and
``profile_routes``, matched with ``gateway.profile_routing.match_profile_route`` (the matcher Hermes routes a glasses
source with, ``_profile_name_for_source``; with the device id as ``user_id``, as the inbound source carries it), the
served set of ``hermes_cli.profiles.profiles_to_serve`` and the gateway's own profile ``get_active_profile_name``
(where a turn no route claims runs). Never ``HERMES_HOME`` per answer: a direct reply runs under the default home,
whatever the lane. A route or served-profile change takes effect at the next
start of the edge, as the gateway's own config does. No runner, or any failure while reading: no names at all (one
WARNING by type); a name is never guessed.
"""

from __future__ import annotations

import logging

from .config_core import PLATFORM_NAME
from .lane_agents import Routes

logger = logging.getLogger(__name__)

DEFAULT_PROFILE = "default"  # get_active_profile_name() when HERMES_HOME is the default home


def read(runner: object) -> Routes | None:
    """The route table of *runner* (``None``: no names; see the module text)."""
    config = getattr(runner, "config", None)
    if runner is None or config is None:
        return None
    try:
        return _routes(config)
    except Exception as exc:  # noqa: BLE001 - adapter boundary: no names, never a failed start
        logger.warning("glasses adapter: no agent names (route table not read: %s)", type(exc).__name__)
        return None


def _routes(config: object) -> Routes:
    from gateway.profile_routing import match_profile_route
    from hermes_cli.profiles import get_active_profile_name, profiles_to_serve

    multiplexed = bool(getattr(config, "multiplex_profiles", False))
    table = list(getattr(config, "profile_routes", None) or []) if multiplexed else []
    served = frozenset(str(name) for name, _home in profiles_to_serve(multiplexed))
    home = str(get_active_profile_name() or DEFAULT_PROFILE)

    def route(chat_id: str, user_id: str) -> str | None:
        if not table:  # not multiplexed: Hermes ignores the routes and runs every turn in its own profile
            return None
        try:
            matched = match_profile_route(table, PLATFORM_NAME, chat_id=chat_id, user_id=user_id)
        except Exception:  # noqa: BLE001 - Hermes rejects such a source too (ProfileRouteRejected): no name
            return ""
        return None if matched is None else str(matched.profile)

    return Routes(route, served, home)
