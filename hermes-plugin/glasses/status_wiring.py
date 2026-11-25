# SPDX-License-Identifier: Apache-2.0
"""Hermes hooks drive ``agent.status`` and the typed provider ``error`` (T1.351c; protocol/README.md, Delivery).

* The callbacks (``CALLBACKS``, registered by ``glasses.register``) only hop: the session filter (platform
  ``glasses`` and a configured lane in ``HERMES_SESSION_CHAT_ID``), then ``loop.call_soon_threadsafe`` of one hub
  method. They never block, always return ``None`` (a ``pre_tool_call`` return would block a tool, a ``pre_llm_call``
  return would enter the prompt), catch every exception and log it at DEBUG by class only. They read no free text:
  ``api_request_error`` keeps only a known ``reason`` and an integer ``status_code``.
* ``StatusHub`` lives on the adapter's loop: per-chat limiter, per-device cap, a ``MIN_GAP_S`` flush timer, the held
  provider failure per chat (cleared at turn start and by ``post_api_request``, sent at turn end, live only).
* One hub per process: ``bind`` (adapter start) / ``unbind`` (disconnect); no bound hub: every callback is a no-op.
* Approvals (T1.354b, ``glasses.approval_request``): ``pre_approval_request`` also hops an ``Ask`` (command, surface,
  session key and pattern keys only, plus the session's profile that ``approval_profile`` takes from Hermes' session
  context and route table, never from the kwargs) to ``hub.approval``, which builds the ``approval.request`` and
  stores it in the outbox for the lane's devices (``HubDeps.store``); ``post_approval_response`` closes the cards
  whose entry is gone.
  ``note_msg_in`` (the router's ``msg.in``) and the turn hooks give ``forText``;
  ``answer`` (the router's ``approval.response``) checks the answer and resolves the card's own Hermes gateway entry
  by ``request_id`` (looked up in ``list_gateway_approvals``; never ``resolve_gateway_approval`` without one).
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Callable, Coroutine, Iterable
from dataclasses import dataclass, field, replace

from .agent_status import MIN_GAP_S, DeviceCap, State, Status, StatusLimiter, StatusSender
from .approval_cards import Cards, Closed, Event, Refused, Shown, card_state_frame
from .approval_profile import ProfileOf, session_profile
from .approval_profile import profile_reader as profile_reader  # the adapter builds HubDeps.profile with it
from .approval_request import UNKNOWN, Ask, BuildRefused, Desk, DeskPorts, ask_of, request_frame
from .config import PLATFORM_NAME, GlassesConfig
from .envelope import FrameSchema
from .envelope_encode import encode
from .generated.protocol_types import ApprovalResponseBody
from .outbound import DeviceView, lane_of_chat, recipients
from .provider_errors import REASON_CODES, ProviderFailure, encode_provider_error

logger = logging.getLogger(__name__)
_audit = logging.getLogger(f"{__package__}.approval_request")  # the approval audit line, by code only (T1.354b)

SessionReader = Callable[[str], str]
Build = Callable[[str, int], str]
Store = Callable[[str, Build], None]  # (lane, build per device and seq): stores the frame for the lane's devices
EXPIRY_SLACK_S = 1.0  # the expiry sweep runs this long after a card's TTL (wall and loop clocks differ slightly)


def _hermes_session_env(name: str) -> str:
    from gateway.session_context import get_session_env  # imports Hermes; only inside the gateway

    return str(get_session_env(name, ""))


def _hermes_pending(session_key: str) -> object:
    from tools.approval import list_gateway_approvals  # imports Hermes; only inside the gateway

    return list_gateway_approvals(session_key)


def _hermes_resolve(session_key: str, choice: str, request_id: str) -> object:
    """Resolve one entry by *request_id*; never without one (Hermes would resolve the session's oldest entry)."""
    if not request_id:
        return 0
    from tools.approval import resolve_gateway_approval  # imports Hermes; only inside the gateway

    return resolve_gateway_approval(session_key, choice, request_id=request_id)


@dataclass
class HubDeps:
    """What the hub needs: settings, frame schema, registry list, frame header ``(id, ts)``, the clock, the outbox
    store for ``approval.request`` (None: no request is sent) and the session -> profile lookup (None: no profile)."""

    cfg: GlassesConfig
    schema: FrameSchema
    devices: Callable[[], Iterable[DeviceView]]
    header: Callable[[], tuple[str, str]]
    clock: Callable[[], float]
    store: Store | None = None
    profile: ProfileOf | None = None


@dataclass
class _Bound:
    hub: StatusHub | None = None
    loop: asyncio.AbstractEventLoop | None = None
    read: SessionReader = field(default=_hermes_session_env)
    pending: Callable[[str], object] = field(default=_hermes_pending)
    resolve: Callable[[str, str, str], object] = field(default=_hermes_resolve)


_bound = _Bound()


class StatusHub:
    """Per-chat states and held provider failures; every method runs on the adapter's loop."""

    def __init__(self, deps: HubDeps, send: Callable[[str, str], bool], loop: asyncio.AbstractEventLoop) -> None:
        self.deps, self._send, self.loop = deps, send, loop
        self._limiter, self._cap = StatusLimiter(deps.clock), DeviceCap(deps.clock)
        self._sender = StatusSender(lambda frame: encode(frame, deps.schema), send, deps.header)
        self._held: dict[str, ProviderFailure] = {}
        self._timer: asyncio.TimerHandle | None = None
        pending, resolve = (lambda key: _bound.pending(key)), (lambda key, pick, rid: _bound.resolve(key, pick, rid))
        ports = DeskPorts(time.time, lambda: deps.header()[0], pending, resolve, float(deps.cfg.approval_ttl_s))
        self.cards = Cards(Desk(ports))  # the card's life is the approval_ttl_s setting
        self._expiry: dict[str, asyncio.TimerHandle] = {}

    @property
    def desk(self) -> Desk:
        return self.cards.desk

    @desk.setter
    def desk(self, desk: Desk) -> None:  # tests swap the clock / ports
        self.cards = Cards(desk)

    def approval(self, chat_id: str, ask: Ask) -> None:
        """Offer ``approval``, queue the chat's ``approval.request`` (one live card per session, T1.354c) and store
        what may be shown for the lane's devices; a refused one is logged by code."""
        self.offer(chat_id, "approval")
        if self.deps.store is None:
            return
        try:
            self._emit(self.cards.ask(chat_id, ask))
        except BuildRefused as exc:
            logger.info("glasses approval request not built (%s)", exc.reason)

    def approval_closed(self, chat_id: str, decided: Ask) -> None:
        """Offer ``tool``; the session's decided cards are closed (``answered_elsewhere``), the next one is shown."""
        self.offer(chat_id, "tool")
        self._emit(self.cards.close(decided))

    def approval_answer(self, device_lanes: Iterable[str], body: ApprovalResponseBody) -> tuple[str, str]:
        outcome, line, events = self.cards.answer(device_lanes, body)
        _audit.info("%s", line)  # SEC I4: before the frame store, so a store error cannot drop the audit line
        self._emit(events)
        return outcome, line

    def approval_expire(self) -> None:
        self._emit(self.cards.expire())

    def _emit(self, events: list[Event]) -> None:
        """Store each shown request / ``card.state`` for its chat's lane (a shown card arms its expiry timer, a closed
        one cancels it); a refused queued prompt is logged by code."""
        for event in events:
            if isinstance(event, Refused) or self.deps.store is None:
                logger.info("glasses approval request not built (%s)", getattr(event, "reason", "store"))
                continue
            if isinstance(event, Shown):
                delay = self.desk.ttl_s + EXPIRY_SLACK_S
                self._expiry[event.body["approvalId"]] = self.loop.call_later(delay, self.approval_expire)
            else:
                timer = self._expiry.pop(event.approval_id, None)
                if timer is not None:
                    timer.cancel()
            self.deps.store(event.chat_id.removeprefix(f"{PLATFORM_NAME}:"), _builder(event, self.deps))

    def offer(self, chat_id: str, state: State) -> None:
        """Offer *state* for the chat; the same state twice in a row is not offered again."""
        if self._limiter.current(chat_id) == state:
            return
        status = self._limiter.offer(Status(chat_id, state))
        if status is not None:
            self._deliver(status)
        self._arm()

    def fail(self, chat_id: str, failure: ProviderFailure) -> None:
        self._held[chat_id] = failure

    def recovered(self, chat_id: str) -> None:
        self._held.pop(chat_id, None)

    def turn_start(self, chat_id: str) -> None:
        self._held.pop(chat_id, None)
        self.offer(chat_id, "thinking")

    def turn_end(self, chat_id: str) -> None:
        """Send the held provider failure, if any, live to the lane's devices; then offer ``idle``."""
        failure = self._held.pop(chat_id, None)
        if failure is not None:
            text = encode_provider_error(failure, self.deps.header(), self.deps.schema)
            for device_id in self._to(chat_id):
                self._send(device_id, text)
        self.offer(chat_id, "idle")

    def snapshot(self, device: DeviceView) -> list[str]:
        """The encoded current status of each of *device*'s lanes (exempt from the device cap)."""
        lanes = getattr(device, "lanes", ())
        frames = self._limiter.snapshot(lanes)
        return [self._sender.frame_text(status) for status in frames]

    def flush(self) -> None:
        self._timer = None
        for status in self._limiter.due():
            self._deliver(status)
        self._arm()

    def close(self) -> None:
        if self._timer is not None:
            self._timer.cancel()
            self._timer = None
        for timer in self._expiry.values():
            timer.cancel()
        self._expiry.clear()

    def _deliver(self, status: Status) -> None:
        to = self._to(status.chat_id)
        if not self._cap.room(to):
            self._limiter.requeue(status)
            return
        self._cap.note(to)
        self._sender.deliver(status, list(self.deps.devices()))

    def _to(self, chat_id: str) -> list[str]:
        return recipients(self.deps.devices(), chat_id.removeprefix(f"{PLATFORM_NAME}:"))[0]

    def _arm(self) -> None:
        if self._timer is None and self._limiter.waiting():
            self._timer = self.loop.call_later(MIN_GAP_S, self.flush)


def bind(hub: StatusHub) -> None:
    _bound.hub, _bound.loop = hub, hub.loop


def snapshot(device: DeviceView) -> list[str]:
    """The bound hub's post-``welcome`` snapshot for *device*; ``[]`` without a hub or on any error (logged)."""
    try:
        return [] if _bound.hub is None else _bound.hub.snapshot(device)
    except Exception as exc:  # noqa: BLE001 - the snapshot never breaks a hello
        logger.debug("glasses status snapshot skipped (%s)", type(exc).__name__)
        return []


def unbind() -> None:
    hub, _bound.hub, _bound.loop = _bound.hub, None, None
    if hub is not None:
        hub.close()


def set_session_reader(read: SessionReader) -> None:
    """Replace the session reader (tests; the default reads Hermes' ``gateway.session_context``)."""
    _bound.read = read


def session_chat(cfg: GlassesConfig) -> str | None:
    """The hooks' session filter: this turn's chat when it is platform ``glasses`` and a configured lane, else None."""
    if _bound.read("HERMES_SESSION_PLATFORM") != PLATFORM_NAME:
        return None
    chat_id = _bound.read("HERMES_SESSION_CHAT_ID")
    return chat_id if lane_of_chat(chat_id, cfg) is not None else None


def _hop(method: str, *args: object) -> None:
    """Run ``hub.<method>(chat, *args)`` on the hub's loop when this is a glasses session; never raises."""
    try:
        hub, loop = _bound.hub, _bound.loop
        if hub is None or loop is None:
            return
        chat_id = session_chat(hub.deps.cfg)
        if chat_id is not None:
            loop.call_soon_threadsafe(getattr(hub, method), chat_id, *args)
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the agent turn
        logger.debug("glasses status hook skipped (%s)", type(exc).__name__)


def on_turn(method: str, event: object) -> None:
    """``turn_start`` / ``turn_end`` for ``event.source.chat_id`` from the adapter's processing hooks (on the loop);
    never raises."""
    try:
        hub, chat_id = _bound.hub, getattr(getattr(event, "source", None), "chat_id", None)
        if hub is not None and lane_of_chat(chat_id, hub.deps.cfg) is not None:
            getattr(hub, method)(chat_id)
            if method == "turn_start":  # forText only when this plugin's own msg.in started the turn
                hub.desk.turn_start(str(chat_id), getattr(event, "message_id", None))
            else:
                hub.desk.turn_end(str(chat_id))
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the delivery path
        logger.debug("glasses status turn hook skipped (%s)", type(exc).__name__)


def note_msg_in(chat_id: str, message_id: str, text: str) -> None:
    """The router hands a device's ``msg.in`` on (on the loop): its text may become the turn's ``forText``."""
    if _bound.hub is not None:
        _bound.hub.desk.note_msg_in(chat_id, message_id, text)


def answer(device_lanes: Iterable[str], body: ApprovalResponseBody) -> str:
    """The router's ``approval.response`` (on the loop): the outcome code, one audit line (logger
    ``glasses.approval_request``); ``unknown`` and no line without a hub."""
    if _bound.hub is None:
        return UNKNOWN
    outcome, _line = _bound.hub.approval_answer(device_lanes, body)  # the hub writes the audit line (SEC I4)
    return outcome


def _builder(event: Shown | Closed, deps: HubDeps) -> Build:
    """The per-device frame builder of a shown request or a ``card.state``."""

    def build(_device_id: str, seq: int) -> str:
        if isinstance(event, Shown):
            return encode(request_frame(event.body, seq, deps.header()), deps.schema)
        return encode(card_state_frame(event, seq, deps.header()), deps.schema)

    return build


Resolver = Callable[[str, str, str], object]  # (session key, choice, request id) -> number resolved


def set_resolver(resolve: Resolver, pending: Callable[[str], object] = _hermes_pending) -> None:
    """Replace the Hermes resolver and pending-list reader (tests; the defaults call ``tools.approval``'s
    ``resolve_gateway_approval(..., request_id=...)`` and ``list_gateway_approvals``)."""
    _bound.resolve, _bound.pending = resolve, pending


def outbox_store(send: Callable[[str, Build], Coroutine[object, object, bool]]) -> Store:
    """A ``Store`` over the outbox's async ``send(lane, build)``: a task on the running loop, a failure logged."""

    def done(task: asyncio.Task[bool]) -> None:
        if not task.cancelled() and task.exception() is not None:
            logger.warning("glasses approval request not stored (%s)", type(task.exception()).__name__)

    def store(lane: str, build: Build) -> None:
        task = asyncio.get_running_loop().create_task(send(lane, build))
        _tasks.add(task)
        task.add_done_callback(_tasks.discard)
        task.add_done_callback(done)

    return store


_tasks: set[asyncio.Task[bool]] = set()


def _failure(kwargs: dict[str, object]) -> ProviderFailure:
    reason, status = kwargs.get("reason"), kwargs.get("status_code")
    known = reason if isinstance(reason, str) and reason in REASON_CODES else None
    code = status if isinstance(status, int) and not isinstance(status, bool) and 0 <= status <= 999 else None
    return ProviderFailure(known, code)


def _state_hook(state: State) -> Callable[..., None]:
    def callback(**_kwargs: object) -> None:
        _hop("offer", state)

    return callback


def _api_request_error(**kwargs: object) -> None:
    try:
        failure = _failure(kwargs)
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the agent turn
        logger.debug("glasses status hook skipped (%s)", type(exc).__name__)
        return
    _hop("fail", failure)


def _post_api_request(**_kwargs: object) -> None:
    _hop("recovered")


def _pre_approval_request(**kwargs: object) -> None:
    """One hop: ``approval`` state, then the request; only command, surface, session key and pattern keys leave the
    agent thread, plus the session's profile from Hermes' session context (``approval_profile``), never from kwargs."""
    try:
        hub = _bound.hub
        ask = replace(ask_of(kwargs), profile=session_profile(_bound.read, hub.deps.profile if hub else None))
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the agent turn
        logger.debug("glasses approval hook skipped (%s)", type(exc).__name__)
        return
    _hop("approval", ask)


def _post_approval_response(**kwargs: object) -> None:
    """One hop: the decided command's cards are closed (session key, command and pattern keys only)."""
    try:
        decided = ask_of(kwargs)
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the agent turn
        logger.debug("glasses approval hook skipped (%s)", type(exc).__name__)
        return
    _hop("approval_closed", decided)


CALLBACKS: dict[str, Callable[..., None]] = {
    "pre_llm_call": _state_hook("thinking"),
    "pre_tool_call": _state_hook("tool"),
    "post_tool_call": _state_hook("thinking"),
    "pre_approval_request": _pre_approval_request,
    "post_approval_response": _post_approval_response,
    "on_stream_start": _state_hook("streaming"),
    "api_request_error": _api_request_error,
    "post_api_request": _post_api_request,
}
