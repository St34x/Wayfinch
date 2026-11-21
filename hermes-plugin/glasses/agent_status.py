# SPDX-License-Identifier: Apache-2.0
"""Ephemeral ``agent.status`` frames (T1.351a; protocol/README.md, Delivery).

Pure core: no I/O, no Hermes import; the clock, the encoder and the live send are injected.

* ``status_frame`` builds the frame: never a ``seq`` (``encode`` refuses one), only ``chatId``, a ``state`` from
  ``STATES`` and an optional plan step ``(n, of)``. The frame has no free string field; ``encode`` refuses an unknown
  state, an extra field or ``n`` > ``of``.
* ``StatusLimiter``: at most one frame per ``MIN_GAP_S`` per chat, newest wins (a state offered inside the gap waits
  in one pending slot per chat and is replaced by a newer one; ``due`` releases it once the gap has passed).
  ``snapshot`` gives the current state of each of a device's lanes (``idle`` when none was seen).
* ``StatusSender`` hands an encoded frame to the live connections of the devices holding the chat's lane; it has no
  outbox: a frame that cannot be sent is dropped, never stored or replayed.
* ``DeviceCap``: at most ``DEVICE_CAP`` frames per device in any ``DEVICE_WINDOW_S`` across its chats; a status over
  the cap is put back as its chat's pending one (``StatusLimiter.requeue``). The snapshot after ``welcome`` is exempt.

Wired by ``glasses.status_wiring`` (T1.351c): the Hermes hooks offer states, the snapshot follows ``welcome``.
"""

from __future__ import annotations

from collections import deque
from collections.abc import Callable, Iterable
from dataclasses import dataclass
from typing import Final, Literal, get_args

from .config_core import PLATFORM_NAME
from .generated.protocol_types import AgentStatusBody, AgentStatusFrame
from .outbound import DeviceView, recipients

State = Literal["thinking", "tool", "approval", "queued", "streaming", "idle"]
STATES: Final[tuple[str, ...]] = get_args(State)
MIN_GAP_S: Final = 0.35  # seconds between two frames of one chat (design: <= 1 per 350 ms per chat)
DEVICE_CAP: Final = 3  # frames per device in any DEVICE_WINDOW_S window, across its chats (snapshot exempt)
DEVICE_WINDOW_S: Final = 1.0


@dataclass(frozen=True)
class Status:
    """What one chat's agent is doing now; ``step`` = ``(n, of)`` of a plan, ``None`` when Hermes exposes none."""

    chat_id: str
    state: State
    step: tuple[int, int] | None = None


def status_frame(status: Status, header: tuple[str, str]) -> AgentStatusFrame:
    """The ``agent.status`` frame of *status*; *header* is ``(id, ts)``. No ``seq``: the frame is never outboxed."""
    frame_id, ts = header
    body: AgentStatusBody = {"chatId": status.chat_id, "state": status.state}
    if status.step is not None:
        body["step"] = {"n": status.step[0], "of": status.step[1]}
    return {"v": 1, "id": frame_id, "type": "agent.status", "ts": ts, "body": body}


class StatusLimiter:
    """Per-chat rate limit, newest wins; also remembers the latest state of every chat for the snapshot."""

    def __init__(self, clock: Callable[[], float]) -> None:
        self._clock = clock
        self._sent_at: dict[str, float] = {}
        self._pending: dict[str, Status] = {}
        self._latest: dict[str, Status] = {}

    def offer(self, status: Status) -> Status | None:
        """*status* when it may go now, else ``None`` (kept as the chat's pending status, replacing an older one)."""
        self._latest[status.chat_id] = status
        if not self._gap_passed(status.chat_id, self._clock()):
            self._pending[status.chat_id] = status
            return None
        self._pending.pop(status.chat_id, None)
        self._sent_at[status.chat_id] = self._clock()
        return status

    def due(self) -> list[Status]:
        """The pending statuses whose chat's gap has passed, now counted as sent."""
        now = self._clock()
        ready = [status for chat, status in self._pending.items() if self._gap_passed(chat, now)]
        for status in ready:
            del self._pending[status.chat_id]
            self._sent_at[status.chat_id] = now
        return ready

    def requeue(self, status: Status) -> None:
        """Put back a status that could not go (device cap); a newer pending one of the chat wins."""
        self._pending.setdefault(status.chat_id, status)

    def waiting(self) -> bool:
        """Whether any chat has a pending status."""
        return bool(self._pending)

    def current(self, chat_id: str) -> State | None:
        """The latest state offered for *chat_id*, ``None`` when none was."""
        status = self._latest.get(chat_id)
        return None if status is None else status.state

    def snapshot(self, lanes: Iterable[str]) -> list[Status]:
        """The latest status of the chat of each lane (``idle`` when none was seen), in the order of *lanes*."""
        chats = (f"{PLATFORM_NAME}:{lane}" for lane in lanes)
        return [self._latest.get(chat, Status(chat, "idle")) for chat in chats]

    def _gap_passed(self, chat_id: str, now: float) -> bool:
        sent_at = self._sent_at.get(chat_id)
        return sent_at is None or now - sent_at >= MIN_GAP_S


class DeviceCap:
    """At most ``DEVICE_CAP`` frames per device in any ``DEVICE_WINDOW_S`` window, across its chats."""

    def __init__(self, clock: Callable[[], float]) -> None:
        self._clock = clock
        self._sent: dict[str, deque[float]] = {}

    def room(self, device_ids: Iterable[str]) -> bool:
        """Whether every device in *device_ids* may take one more frame now."""
        now = self._clock()
        return all(self._recent(device_id, now) < DEVICE_CAP for device_id in device_ids)

    def note(self, device_ids: Iterable[str]) -> None:
        """Count one frame sent now to each device in *device_ids*."""
        now = self._clock()
        for device_id in device_ids:
            self._sent.setdefault(device_id, deque()).append(now)

    def _recent(self, device_id: str, now: float) -> int:
        times = self._sent.get(device_id)
        while times and now - times[0] >= DEVICE_WINDOW_S:
            times.popleft()
        return len(times) if times else 0


class StatusSender:
    """Live-only delivery: the devices holding the chat's lane get the encoded frame; a failed send is dropped."""

    def __init__(
        self,
        encode_text: Callable[[AgentStatusFrame], str],
        send: Callable[[str, str], bool],
        header: Callable[[], tuple[str, str]],
    ) -> None:
        self._encode = encode_text
        self._send = send
        self._header = header

    def deliver(self, status: Status, devices: Iterable[DeviceView]) -> int:
        """How many live connections took the frame of *status* (``encode`` raises before any send on a bad one)."""
        lane = status.chat_id.removeprefix(f"{PLATFORM_NAME}:")
        to, _revoked = recipients(devices, lane)
        text = self.frame_text(status)
        return sum(1 for device_id in to if self._send(device_id, text))

    def frame_text(self, status: Status) -> str:
        """The encoded frame of *status* with a fresh header (also the post-``welcome`` snapshot's frames)."""
        return self._encode(status_frame(status, self._header()))
