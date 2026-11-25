# SPDX-License-Identifier: Apache-2.0
"""Reply-channel delivery: a final answer of a ``glasses:<lane>`` chat goes to the channel the operator chose
(``glasses.reply_channel``); the app then gets one stub. Adapter module: imports Hermes, only inside the gateway.

``builds`` is the one seam of ``GlassesAdapter.send()``; it returns the ``msg.out`` encoders the adapter stores:

* The choice is read when ``send()`` runs (``ReplyChannels.state``). The app (``glasses``), no bound channel state, or
  a send carrying Hermes' mid-turn marker: the answer as today, and the gateway runner is never looked up.
* Otherwise the destination is ONE profile's pair (adapter, home channel), never a mix: the lane's profile from the
  route table (``lane_agents.profile_of``, never ``HERMES_HOME``; only a profile this gateway serves) when it has its
  OWN live adapter for the platform (not the default's bot, which a shared-bot profile borrows) AND a home channel
  with a chat id in its server config; else the default profile's adapter and home channel. The whole text is sent
  once to the home chat, with only the home channel's own ``thread_id``; nothing of the answer's ``reply_to``,
  metadata or text chooses the target.
* Sent: one ``msg.out`` with the ``reply_channel.stub_text`` (``{channel}`` = the label) and ``longRef``
  ``{id, channel, profile, status sent}`` (``fullText`` only for ``reply_channel.app_copy`` ``full``). Failed (no
  runner, a missing Hermes name, no adapter, no home channel, an error result, a raise, also after a partial send): one
  ``notice`` ``system`` with ``reply_channel.failed_text``, then the full answer as today; never retried here.
* One log line per forwarded or failed answer: ``reply channel delivered platform= lane= profile= outcome=``, the
  outcome ``sent`` or ``failed:<code>`` with ``<code>`` from ``CODES``; never a text, chat id or error text.

Every private Hermes name the plugin uses for this lives here and nowhere else (pinned ``bf0203a794``; the contract
test ``test_reply_delivery_pinned_hermes.py`` pins each one; a missing one fails closed to the app):
``gateway.run._gateway_runner_ref`` (``gateway/run.py:3078``, set ``:3472``),
``runner._authorization_adapter(platform, profile)`` (``gateway/authz_mixin.py:205-235``: ``None`` for a secondary
without an adapter), ``runner._profile_configs`` (``gateway/run.py:3470``, filled ``gateway/run_adapters.py:1260-1263``)
and the ``_interim_send`` metadata marker (``gateway/run.py:486-493``). Public: ``runner.config.get_home_channel``
(``gateway/config.py:690-691``), ``HomeChannel`` ``chat_id`` / ``thread_id`` (``:340-346``) and ``Platform``.
"""

from __future__ import annotations

import json
import logging
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from typing import Any, Protocol, cast

from . import lane_agents, outbound
from . import reply_channel as rc
from .config_core import PLATFORM_NAME, ReplyChannelConfig
from .envelope import FrameSchema
from .envelope_encode import encode
from .generated.protocol_types import MsgOutFrame
from .lane_routes import DEFAULT_PROFILE
from .server import _ulid

logger = logging.getLogger(__name__)

CODES = ("no_runner", "no_adapter", "no_home", "send_error", "send_raised", "internal_missing")
Build = Callable[[str, int], str]


class RouterView(Protocol):
    """The parts of the adapter's frame router this module reads (``adapter_router._FrameRouter``)."""

    replies: Any  # reply_channel_io.ReplyChannels | None
    names: lane_agents.AgentNames
    _schema: FrameSchema | None

    def answer(self, chat_id: str, content: str, reply_to: str | None) -> list[Build]: ...


def live_runner() -> object | None:
    """The running ``GatewayRunner`` (a weak reference the gateway sets), or ``None``."""
    import gateway.run  # private Hermes module, here only

    return cast(Callable[[], object | None], gateway.run._gateway_runner_ref)()


def platform_key(name: str) -> object:
    """Hermes' ``Platform`` for a platform name (the key of its adapter maps and home channels)."""
    from gateway.config import Platform

    return Platform(name)


@dataclass(frozen=True)
class Lookups:
    """How the runner and a platform key are found (the live gateway by default; fakes in tests)."""

    runner: Callable[[], object | None] = live_runner
    platform: Callable[[str], object] = platform_key


@dataclass(frozen=True)
class Answer:
    """One ``send()`` of a ``glasses:<lane>`` chat, as the gateway called it."""

    chat_id: str
    content: str
    reply_to: str | None = None
    metadata: Mapping[str, object] | None = None


class _Failed(Exception):
    def __init__(self, code: str) -> None:
        super().__init__(code)
        self.code = code


def _home_chat(home: object) -> str:
    return str(getattr(home, "chat_id", "") or "")


def _pair(runner: Any, key: object, profile: str | None) -> tuple[object | None, object | None]:
    """``(adapter, home channel)`` of one profile (``None`` = the default profile); either may be ``None``."""
    adapter = runner._authorization_adapter(key, profile)
    config = runner.config if profile is None else runner._profile_configs.get(profile)
    return adapter, (None if config is None else config.get_home_channel(key))


def destination(runner: object, key: object, profile: str | None) -> tuple[Any, object, str | None]:
    """``(adapter, home channel, profile)`` of ONE profile: *profile*'s own pair, else the default's (``None``)."""
    default = _pair(runner, key, None)
    if profile is not None:
        adapter, home = _pair(runner, key, profile)
        if adapter is not None and adapter is not default[0] and _home_chat(home):
            return adapter, home, profile
    if default[0] is None:
        raise _Failed("no_adapter")
    if not _home_chat(default[1]):
        raise _Failed("no_home")
    return default[0], default[1], None


def _lookup(lookups: Lookups, platform: str, profile: str | None) -> tuple[Any, object, str | None]:
    try:
        runner = lookups.runner()
        if runner is None:
            raise _Failed("no_runner")
        return destination(runner, lookups.platform(platform), profile)
    except _Failed:
        raise
    except Exception as exc:  # a moved or changed Hermes internal fails closed to the app
        raise _Failed("internal_missing") from exc


async def forward(lookups: Lookups, platform: str, profile: str | None, text: str) -> str | None:
    """Send *text* once to the destination; the profile used (``None`` = the default), or raise ``_Failed``."""
    adapter, home, used = _lookup(lookups, platform, profile)
    thread = getattr(home, "thread_id", None)
    try:
        result = await adapter.send(
            _home_chat(home), text, reply_to=None, metadata={"thread_id": thread} if thread else None
        )
    except Exception as exc:  # a raise, also after a partial send, is a failure: the app gets it all
        raise _Failed("send_raised") from exc
    if not getattr(result, "success", False):
        raise _Failed("send_error")
    return used


def _choice(router: RouterView, metadata: Mapping[str, object] | None) -> tuple[str, tuple[rc.Offer, ...]]:
    """The channel in effect now; the app for a mid-turn send, without channel state, or on any read error."""
    if (metadata or {}).get("_interim_send") or router.replies is None:
        return rc.APP, ()
    try:
        return cast(tuple[str, tuple[rc.Offer, ...]], router.replies.state())
    except Exception as exc:  # noqa: BLE001 - an unreadable choice is the app
        logger.debug("reply channel not read (%s)", type(exc).__name__)
        return rc.APP, ()


def _lane_profile(routes: lane_agents.Routes | None, lane: str) -> str | None:
    """The lane's own profile from the route table; ``None`` for the default profile or without a table."""
    profile = None if routes is None else lane_agents.profile_of(routes, lane, "")
    return None if routes is None or profile in (None, routes.home) else profile


def _reshaped(builds: list[Build], shape: Callable[[MsgOutFrame], MsgOutFrame], schema: FrameSchema) -> list[Build]:
    def _wrap(build: Build) -> Build:
        return lambda device_id, seq: encode(shape(json.loads(build(device_id, seq))), schema)

    return [_wrap(build) for build in builds]


def _app_frames(router: RouterView, answer: Answer, outcome: tuple[str, str, str], label: str) -> list[Build]:
    """The app's frames after a forward: *outcome* ``(result, channel id, profile)``; ``result`` ``sent`` = the stub;
    *label* is the channel's ``{channel}`` text."""
    result, channel, profile = outcome
    settings, schema = cast(ReplyChannelConfig, router.replies.cfg.reply_channel), router._schema
    if schema is None:
        raise RuntimeError("glasses adapter: frame router not bound")
    if result != "sent":
        notice = router.answer(answer.chat_id, outbound.channel_text(settings.failed_text, label), None)
        return _reshaped(notice, outbound.as_system_notice, schema) + router.answer(*_whole(answer))
    ref = outbound.long_ref((_ulid(), channel, profile), answer.content if settings.app_copy == "full" else None)
    stub = outbound.channel_text(settings.stub_text, label, outbound.STUB_BUDGET)
    return _reshaped(
        router.answer(answer.chat_id, stub, answer.reply_to), lambda f: outbound.with_long_ref(f, ref), schema
    )


def _whole(answer: Answer) -> tuple[str, str, str | None]:
    return answer.chat_id, answer.content, answer.reply_to


async def builds(router: RouterView, answer: Answer, lookups: Lookups | None = None) -> list[Build]:
    """The ``msg.out`` encoders ``send()`` stores for *answer* (see the module text)."""
    channel, offers = _choice(router, answer.metadata)
    if channel == rc.APP:
        return router.answer(*_whole(answer))
    lane, routes = answer.chat_id.removeprefix(f"{PLATFORM_NAME}:"), router.names.routes
    try:
        used, result = await forward(lookups or Lookups(), channel, _lane_profile(routes, lane), answer.content), "sent"
    except _Failed as failed:
        used, result = None, f"failed:{failed.code}"
    profile = used or (routes.home if routes is not None else DEFAULT_PROFILE)
    logger.info("reply channel delivered platform=%s lane=%s profile=%s outcome=%s", channel, lane, profile, result)
    return _app_frames(router, answer, (result, channel, profile), rc.channel_name(channel, offers, channel))
