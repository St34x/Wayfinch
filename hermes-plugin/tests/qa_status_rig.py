# SPDX-License-Identifier: Apache-2.0
"""Rig of the QA tests of the Hermes status hooks: fake clock and loop, a fake device table recording
``(device_id, text, time)``, the real adapter's processing hooks (stand-in Hermes) and the injected session reader."""

from __future__ import annotations

import asyncio
import json
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from types import ModuleType, SimpleNamespace
from typing import Any, cast

import pytest
from server_helpers import SCHEMA

from glasses import status_wiring
from glasses.status_wiring import CALLBACKS, HubDeps, StatusHub

CHAT = "glasses:assistant"
LANES = ("assistant", "work", "other")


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
            self.timers.remove(live[0])
            self.clock.now = max(self.clock.now, live[0].at)
            live[0].fn()
        self.clock.now = end


@dataclass
class Wire:
    clock: Clock
    sent: list[tuple[str, str, float]] = field(default_factory=list)

    def send(self, device_id: str, text: str) -> bool:
        self.sent.append((device_id, text, self.clock.now))
        return True

    def frames(self, device_id: str = "d1", kind: str | None = None) -> list[tuple[dict[str, Any], float]]:
        out = [(json.loads(t), at) for d, t, at in self.sent if d == device_id]
        return [(f, at) for f, at in out if kind is None or f["type"] == kind]

    def states(self, device_id: str = "d1", chat: str | None = None) -> list[str]:
        return [
            f["body"]["state"] for f, _ in self.frames(device_id, "agent.status") if chat in (None, f["body"]["chatId"])
        ]


def device(device_id: str, *lanes: str) -> SimpleNamespace:
    return SimpleNamespace(device_id=device_id, lanes=tuple(lanes), revoked_at=None)


@dataclass
class Rig:
    clock: Clock
    loop: FakeLoop
    wire: Wire
    hub: StatusHub
    env: dict[str, str]
    adapter: Any
    devices: list[Any]

    def fire(self, name: str, **kwargs: object) -> object:
        return CALLBACKS[name](**kwargs)

    def start(self, chat: str = CHAT) -> None:
        asyncio.run(self.adapter.on_processing_start(SimpleNamespace(source=SimpleNamespace(chat_id=chat))))

    def end(self, outcome: str = "SUCCESS", chat: str = CHAT) -> None:
        asyncio.run(self.adapter.on_processing_complete(SimpleNamespace(source=SimpleNamespace(chat_id=chat)), outcome))

    def at(self, chat: str) -> None:
        self.env["HERMES_SESSION_CHAT_ID"] = chat


def build_rig(
    adapter_module: ModuleType, devices: list[Any], lanes: tuple[str, ...] = LANES, *, bind: bool = True
) -> Rig:
    from test_adapter import new_adapter

    clock = Clock()
    loop, wire = FakeLoop(clock), Wire(clock)
    counter = iter(range(10**6))
    header = lambda: (f"01JABCDEFGHJKMNPQRSTV{next(counter):05d}", "2026-11-03T02:00:00Z")  # noqa: E731 - a one-line stand-in header factory
    deps = HubDeps(cast(Any, SimpleNamespace(lanes=lanes, approval_ttl_s=120)), SCHEMA, lambda: devices, header, clock)
    hub = StatusHub(deps, wire.send, cast(Any, loop))
    env = {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": CHAT}
    status_wiring.set_session_reader(lambda name: env.get(name, ""))
    if bind:
        status_wiring.bind(hub)
    return Rig(clock, loop, wire, hub, env, new_adapter(adapter_module), devices)


@pytest.fixture
def standin(adapter_module: ModuleType, monkeypatch: pytest.MonkeyPatch) -> Iterator[ModuleType]:
    """The adapter module over the stand-in Hermes, whose base gets no-op processing hooks like the pinned base."""
    base = adapter_module.BasePlatformAdapter

    async def noop(self: object, *args: object) -> None:
        return None

    monkeypatch.setattr(base, "on_processing_start", noop, raising=False)
    monkeypatch.setattr(base, "on_processing_complete", noop, raising=False)
    try:
        yield adapter_module
    finally:
        status_wiring.unbind()
        status_wiring.set_session_reader(status_wiring._hermes_session_env)
