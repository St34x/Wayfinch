# SPDX-License-Identifier: Apache-2.0
"""One live approval card per Hermes session, ``card.state`` and the ``pendingApprovals`` count (T1.354c; protocol
README, Message types; SEC delta GS-18, GS-24, GS-28). Pure: no Hermes import, no I/O; the ``Desk`` holds the clock.

* ``ask`` queues a Hermes prompt per session key; a session shows at most one card: the next queued prompt is shown
  only after the live card closes (answered, expired, decided elsewhere). A queued prompt whose Hermes entry is gone by
  then binds to nothing and is dropped (``Refused``, code ``unbound``). Refused asks (surface, source, coalesced
  follower, empty summary) never queue.
* ``answer``: ``card.state`` ``answered`` after an accepted (or unoffered-denied) answer, ``expired`` after an answer
  past ``expiresAt``, ``answered_elsewhere`` when Hermes resolved none; a resolve port error closes the card without
  a state (the outcome code is audited). Unknown or foreign answers, and answers with a ``via`` other than ``phone``,
  change nothing.
* ``close`` (Hermes' ``post_approval_response``) acts only on surface ``gateway`` (REV I-R2-2); every card it drops
  gets ``answered_elsewhere``. ``expire`` drops the cards past ``expiresAt`` with ``expired``.
* A ``card.state`` names only an ``approvalId`` this plugin issued (separate id namespace from root-side cards, GS-12).
* ``count(lanes)`` is the number of live cards of the lanes' chats, 0-99 (``hud.state.pendingApprovals``).
"""

from __future__ import annotations

from collections import deque
from collections.abc import Iterable
from dataclasses import dataclass
from typing import Final, Literal

from .approval_request import (
    ACCEPTED,
    DENIED_UNOFFERED,
    EXPIRED,
    GONE,
    SURFACES,
    Ask,
    BuildRefused,
    Desk,
    refusal,
)
from .generated.protocol_types import ApprovalRequestBody, ApprovalResponseBody, CardStateBody, CardStateFrame

CardStateName = Literal["answered", "expired", "answered_elsewhere"]
PENDING_MAX, MAX_WAITING = 99, 16
STATES: Final[dict[str, CardStateName]] = {
    ACCEPTED: "answered",
    DENIED_UNOFFERED: "answered",
    EXPIRED: "expired",
    GONE: "answered_elsewhere",
}


@dataclass(frozen=True)
class Shown:
    """Send this ``approval.request`` to the chat's lane."""

    chat_id: str
    body: ApprovalRequestBody


@dataclass(frozen=True)
class Closed:
    """Send ``card.state`` *state* of *approval_id* to the chat's lane."""

    chat_id: str
    approval_id: str
    state: CardStateName


@dataclass(frozen=True)
class Refused:
    """A queued prompt got no card; *reason* is a fixed code."""

    reason: str


Event = Shown | Closed | Refused


def card_state_frame(closed: Closed, seq: int, header: tuple[str, str]) -> CardStateFrame:
    """The sequenced ``card.state`` frame of *closed*; *header* is ``(id, ts)``."""
    body: CardStateBody = {"approvalId": closed.approval_id, "state": closed.state}
    return {"v": 1, "id": header[0], "type": "card.state", "ts": header[1], "seq": seq, "body": body}


class Cards:
    """The per-session queues over one ``Desk``; on the adapter's loop."""

    def __init__(self, desk: Desk) -> None:
        self.desk = desk
        self._waiting: dict[str, deque[tuple[str, Ask]]] = {}

    def ask(self, chat_id: str, ask: Ask) -> list[Event]:
        """Queue *ask*; the events of showing what may be shown now. Raises ``BuildRefused`` for a refused ask."""
        reason = refusal(ask)
        if reason is not None:
            raise BuildRefused(reason)
        self._waiting.setdefault(ask.session_key, deque(maxlen=MAX_WAITING)).append((chat_id, ask))
        return self._promote(ask.session_key)

    def answer(self, device_lanes: Iterable[str], body: ApprovalResponseBody) -> tuple[str, str, list[Event]]:
        """``Desk.answer`` plus the card's ``card.state`` and the session's next card."""
        approval_id = body["approvalId"]
        pending = self.desk.card(approval_id)
        outcome, line = self.desk.answer(device_lanes, body)
        if pending is None or self.desk.card(approval_id) is not None:
            return outcome, line, []
        state = STATES.get(outcome)
        events: list[Event] = [] if state is None else [Closed(pending.chat_id, approval_id, state)]
        return outcome, line, events + self._promote(pending.session_key)

    def close(self, decided: Ask) -> list[Event]:
        """Hermes decided an approval on the gateway: ``answered_elsewhere`` for each dropped card, then the next."""
        if decided.surface not in SURFACES:
            return []
        closed = self.desk.close(decided)
        events: list[Event] = [Closed(p.chat_id, approval_id, "answered_elsewhere") for approval_id, p in closed]
        return events + self._promote(decided.session_key)

    def expire(self) -> list[Event]:
        """``expired`` for each card past ``expiresAt``, then each such session's next card."""
        due = self.desk.expire_due()
        events: list[Event] = [Closed(p.chat_id, approval_id, "expired") for approval_id, p in due]
        for session_key in dict.fromkeys(p.session_key for _approval_id, p in due):
            events += self._promote(session_key)
        return events

    def count(self, lanes: Iterable[str]) -> int:
        """``pendingApprovals`` for a device with *lanes*: live cards, 0-99."""
        return max(0, min(self.desk.count(lanes), PENDING_MAX))

    def _promote(self, session_key: str) -> list[Event]:
        queue = self._waiting.get(session_key)
        events: list[Event] = []
        while queue and not self.desk.live(session_key):
            chat_id, ask = queue.popleft()
            try:
                events.append(Shown(chat_id, self.desk.ask(chat_id, ask)))
            except BuildRefused as exc:
                events.append(Refused(exc.reason))
        if queue is not None and not queue:
            del self._waiting[session_key]
        return events
