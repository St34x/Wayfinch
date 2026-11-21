# SPDX-License-Identifier: Apache-2.0
"""The ``profile`` of an ``approval.request`` (protocol/README.md, Message types): the Hermes profile whose session
asks for the approval. Imports Hermes only inside ``profile_reader`` (an adapter module: only inside the gateway).

The name comes from Hermes' own state, never from the ``pre_approval_request`` kwargs or any agent text:

* ``profile_reader(runner)`` takes the gateway's route table once, when the edge starts (``adapter._start_edge``, with
  the adapter's ``gateway_runner``): ``runner.config.multiplex_profiles`` and ``profile_routes``, the served set of
  ``hermes_cli.profiles.profiles_to_serve`` and the gateway's own profile ``get_active_profile_name``. No runner, or
  any failure while reading it: ``None``, so no request ever carries a profile (one WARNING, by type).
* The returned ``ProfileOf(chat_id, user_id)`` routes the session the way the pinned Hermes routes its source
  (``GatewayRunner._profile_name_for_source``, gateway/run.py:4162-4212 at bf0203a794, called from
  ``BasePlatformAdapter.build_source``, gateway/platforms/base.py:4805-4817): routes apply only when the gateway
  multiplexes; ``match_profile_route`` with the chat and user id; no match = the gateway's own profile. The name
  then passes ``hermes_env.name_if_served`` (a profile this gateway does not serve becomes ``HIDDEN_NAME``) and
  ``approval_request.wire_profile`` (wire pattern, not a reserved word); anything else is ``""``.
* ``session_profile(read, profile_of)`` reads the asking session's platform, chat id and user id from Hermes'
  session context (``gateway.session_context.get_session_env``, the reader ``status_wiring`` already uses; the
  gateway binds them per turn, gateway/run.py:3975-4005) and never raises: ``""`` outside a glasses session, without
  a table or on any error.
"""

from __future__ import annotations

import logging
from collections.abc import Callable

from .approval_request import wire_profile
from .config_core import PLATFORM_NAME
from .hermes_env import name_if_served

logger = logging.getLogger(__name__)

ProfileOf = Callable[[str, str], str]  # (session chat id, session user id) -> profile name, "" = none
_DEFAULT = "default"  # get_active_profile_name() of the default Hermes home


def profile_reader(runner: object) -> ProfileOf | None:
    """The session -> profile lookup over *runner*'s route table (module docstring); ``None``: no profile at all."""
    config = getattr(runner, "config", None)
    if runner is None or config is None:
        return None
    try:
        return _table(config)
    except Exception as exc:  # noqa: BLE001 - adapter boundary: no profile on any request, never a failed start
        logger.warning("glasses approvals: no profile on requests (route table not read: %s)", type(exc).__name__)
        return None


def _table(config: object) -> ProfileOf:
    from gateway.profile_routing import match_profile_route
    from hermes_cli.profiles import get_active_profile_name, profiles_to_serve

    multiplexed = bool(getattr(config, "multiplex_profiles", False))
    routes = list(getattr(config, "profile_routes", None) or []) if multiplexed else []
    served = frozenset(str(name) for name, _home in profiles_to_serve(multiplexed))
    home = str(get_active_profile_name() or _DEFAULT)

    def _profile_of(chat_id: str, user_id: str) -> str:
        found = match_profile_route(routes, PLATFORM_NAME, chat_id=chat_id, user_id=user_id or None) if routes else None
        name = home if found is None else str(found.profile)
        return wire_profile(name_if_served(name, served))

    return _profile_of


def session_profile(read: Callable[[str], str], profile_of: ProfileOf | None) -> str:
    """The profile of the session asking now (Hermes' session context through *read*), or ``""``; never raises."""
    try:
        if profile_of is None or read("HERMES_SESSION_PLATFORM") != PLATFORM_NAME:
            return ""
        return wire_profile(profile_of(read("HERMES_SESSION_CHAT_ID"), read("HERMES_SESSION_USER_ID")))
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the agent turn; the card goes out without a profile
        logger.debug("glasses approval profile skipped (%s)", type(exc).__name__)
        return ""
