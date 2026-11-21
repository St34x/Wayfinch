# SPDX-License-Identifier: Apache-2.0
"""The Hermes hooks drive ``agent.status`` for a glasses session only, through the hub on the adapter's loop.

Fake loop (``call_soon_threadsafe`` runs at once, ``call_later`` waits for the fake clock), fake device table recording
``(device_id, text)``; the session reader is injected, so no Hermes import.
"""

from __future__ import annotations

import json
import logging
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from pathlib import Path
from types import SimpleNamespace
from typing import Any, cast

import pytest
from jsonschema import Draft202012Validator

from glasses import status_wiring
from glasses.status_wiring import CALLBACKS, HubDeps, StatusHub

SCHEMA = Draft202012Validator(
    json.loads((Path(status_wiring.__file__).parent / "generated" / "envelope.schema.json").read_text("utf-8"))
)
CHAT = "glasses:assistant"
TURN_ORDER = (
    "pre_llm_call", "pre_tool_call", "pre_approval_request", "post_approval_response", "post_tool_call",
    "on_stream_start",
)  # fmt: skip


class Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


@dataclass
class Timer:
    at: float
    fn: Callable[[], None]
    cancelled: bool = False

    def cancel(self) -> None:
        self.cancelled = True


@dataclass
class FakeLoop:
    clock: Clock
    timers: list[Timer] = field(default_factory=list)
    closed: bool = False

    def call_soon_threadsafe(self, fn: Callable[..., None], *args: object) -> None:
        if self.closed:
            raise RuntimeError("Event loop is closed")
        fn(*args)

    def call_later(self, delay: float, fn: Callable[[], None]) -> Timer:
        timer = Timer(self.clock.now + delay, fn)
        self.timers.append(timer)
        return timer

    def advance(self, seconds: float) -> None:
        end = self.clock.now + seconds
        while True:
            live = sorted((t for t in self.timers if not t.cancelled and t.at <= end), key=lambda t: t.at)
            if not live:
                break
            timer = live[0]
            self.timers.remove(timer)
            self.clock.now = max(self.clock.now, timer.at)
            timer.fn()
        self.clock.now = end


@dataclass
class Wire:
    sent: list[tuple[str, str, float]] = field(default_factory=list)
    clock: Clock | None = None

    def send(self, device_id: str, text: str) -> bool:
        self.sent.append((device_id, text, self.clock.now if self.clock else 0.0))
        return True

    def bodies(self, kind: str = "agent.status") -> list[dict[str, Any]]:
        frames = [json.loads(text) for _d, text, _t in self.sent]
        return [f for f in frames if f["type"] == kind]


@dataclass
class Rig:
    clock: Clock
    loop: FakeLoop
    wire: Wire
    hub: StatusHub
    env: dict[str, str]

    def fire(self, name: str, **kwargs: object) -> object:
        return CALLBACKS[name](**kwargs)

    def turn(self, method: str, chat_id: str = CHAT) -> None:
        status_wiring.on_turn(method, SimpleNamespace(source=SimpleNamespace(chat_id=chat_id)))


def device(device_id: str, *lanes: str) -> SimpleNamespace:
    return SimpleNamespace(device_id=device_id, lanes=tuple(lanes), revoked_at=None)


def make_rig(devices: list[SimpleNamespace], lanes: tuple[str, ...] = ("assistant", "work", "other")) -> Rig:
    clock = Clock()
    loop, wire = FakeLoop(clock), Wire(clock=clock)
    counter = iter(range(10**6))
    header = lambda: (f"01JABCDEFGHJKMNPQRSTV{next(counter):05d}", "2026-11-03T02:00:00Z")  # noqa: E731 - a one-line stand-in header factory
    deps = HubDeps(cast(Any, SimpleNamespace(lanes=lanes, approval_ttl_s=120)), SCHEMA, lambda: devices, header, clock)
    hub = StatusHub(deps, wire.send, cast(Any, loop))
    env = {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": CHAT}
    status_wiring.set_session_reader(lambda name: env.get(name, ""))
    status_wiring.bind(hub)
    return Rig(clock, loop, wire, hub, env)


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    status_wiring.unbind()
    status_wiring.set_session_reader(status_wiring._hermes_session_env)


def run_turn(rig: Rig, gap: float) -> None:
    rig.turn("turn_start")
    for name in TURN_ORDER:
        rig.loop.advance(gap)
        rig.fire(name, args={"x": 1})
    rig.loop.advance(gap)
    rig.turn("turn_end")


def test_a_turn_sends_each_state_in_order_without_step_or_seq() -> None:
    rig = make_rig([device("d1", "assistant")])
    run_turn(rig, 0.4)
    frames = rig.wire.bodies()
    assert [f["body"]["state"] for f in frames] == [
        "thinking",
        "tool",
        "approval",
        "tool",
        "thinking",
        "streaming",
        "idle",
    ]
    assert all(f["body"] == {"chatId": CHAT, "state": f["body"]["state"]} and "seq" not in f for f in frames)
    assert {d for d, _t, _s in rig.wire.sent} == {"d1"}


def test_fast_events_are_limited_per_chat_and_the_flush_sends_the_last_idle() -> None:
    rig = make_rig([device("d1", "assistant")])
    run_turn(rig, 0.05)
    rig.loop.advance(2.0)  # no further event: only the flush timer runs
    times = [t for _d, _x, t in rig.wire.sent]
    assert all(b - a >= 0.35 - 1e-9 for a, b in zip(times, times[1:], strict=False))
    assert rig.wire.bodies()[-1]["body"]["state"] == "idle"


@pytest.mark.parametrize(
    "env",
    [
        {"HERMES_SESSION_PLATFORM": "telegram", "HERMES_SESSION_CHAT_ID": CHAT},
        {},
        {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": "glasses:nolane"},
        {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": "glasses:Bad"},
    ],
)
def test_other_sessions_send_nothing_and_change_nothing(env: dict[str, str]) -> None:
    rig = make_rig([device("d1", "assistant")])
    rig.env.clear()
    rig.env.update(env)
    for name in CALLBACKS:
        rig.fire(name, reason="billing")
    rig.loop.advance(2.0)
    assert rig.wire.sent == [] and rig.hub._held == {} and rig.hub._limiter.current(CHAT) is None


@pytest.mark.parametrize("name", sorted(CALLBACKS))
@pytest.mark.parametrize(
    "kwargs", [{}, {"reason": 7, "status_code": "x", "args": None}, {"reason": "r" * 10**6, "status_code": 10**30}]
)
def test_every_callback_returns_none(name: str, kwargs: dict[str, object]) -> None:
    make_rig([device("d1", "assistant")])
    assert CALLBACKS[name](**kwargs) is None


def test_a_raising_hub_a_closed_loop_or_no_hub_never_raises(caplog: pytest.LogCaptureFixture) -> None:
    rig = make_rig([device("d1", "assistant")])
    caplog.set_level(logging.DEBUG, logger="glasses.status_wiring")
    rig.loop.closed = True
    assert rig.fire("pre_tool_call") is None
    rig.loop.closed = False
    rig.hub.offer = cast(Any, lambda *_a: (_ for _ in ()).throw(ValueError("marker-hub")))
    assert rig.fire("pre_tool_call") is None
    status_wiring.unbind()
    assert rig.fire("pre_tool_call") is None
    lines = [r.getMessage() for r in caplog.records]
    assert lines == ["glasses status hook skipped (RuntimeError)", "glasses status hook skipped (ValueError)"]


def test_32_chats_stay_under_the_device_cap_and_end_on_their_newest_state() -> None:
    lanes = tuple(f"l{i}" for i in range(32))
    rig = make_rig([device("d1", *lanes)], lanes)
    states = ("thinking", "tool", "streaming")
    for step in range(40):  # every 50 ms for 2 s
        for lane in lanes:
            rig.hub.offer(f"glasses:{lane}", states[(step + lanes.index(lane)) % 3])
        rig.loop.advance(0.05)
    rig.loop.advance(30.0)
    times = sorted(t for _d, _x, t in rig.wire.sent)
    assert all(len([t for t in times if s <= t < s + 1.0]) <= 3 for s in times)
    last = {f["body"]["chatId"]: f["body"]["state"] for f in rig.wire.bodies()}
    assert last == {f"glasses:{lane}": states[(39 + i) % 3] for i, lane in enumerate(lanes)}


def test_snapshot_lists_the_device_lanes_only_with_idle_for_unseen() -> None:
    rig = make_rig([device("d1", "assistant", "work")])
    rig.hub.offer(CHAT, "tool")
    rig.loop.advance(0.4)
    rig.hub.offer(CHAT, "thinking")
    rig.hub.offer("glasses:other", "tool")
    texts = status_wiring.snapshot(cast(Any, device("d1", "assistant", "work")))
    assert [json.loads(t)["body"] for t in texts] == [
        {"chatId": CHAT, "state": "thinking"},
        {"chatId": "glasses:work", "state": "idle"},
    ]
    status_wiring.unbind()
    assert status_wiring.snapshot(cast(Any, device("d1", "assistant"))) == []
