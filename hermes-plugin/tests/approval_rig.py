# SPDX-License-Identifier: Apache-2.0
"""Shared rig of the T1.354b approval tests: the frame schema, a fake loop that runs hops at once, a recording outbox
store, a fake of Hermes' gateway queue (``list_gateway_approvals`` / ``resolve_gateway_approval`` as pinned: by
``request_id``, else the FIFO head) and a bound ``StatusHub`` for one glasses session (no Hermes import)."""

from __future__ import annotations

import itertools
import json
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from pathlib import Path
from types import SimpleNamespace
from typing import Any, cast

from jsonschema import Draft202012Validator

from glasses import status_wiring
from glasses.status_wiring import CALLBACKS, HubDeps, StatusHub

SCHEMA = Draft202012Validator(
    json.loads((Path(status_wiring.__file__).parent / "generated" / "envelope.schema.json").read_text("utf-8"))
)
CHAT = "glasses:assistant"
MARKER = "ZQX-AGENT-MARKER-7731"
ALLOWLIST = {"approvalId", "source", "profile", "tool", "summary", "forText", "requestedAt", "cwd", "detail"}
ALLOWLIST |= {"choices", "expiresAt"}


class FakeLoop:
    def call_soon_threadsafe(self, fn: Callable[..., None], *args: object) -> None:
        fn(*args)

    def call_later(self, _delay: float, _fn: Callable[[], None]) -> SimpleNamespace:
        return SimpleNamespace(cancel=lambda: None)


@dataclass
class Rig:
    hub: StatusHub
    env: dict[str, str]
    sent: list[str] = field(default_factory=list)  # live frames (agent.status, error)
    stored: list[tuple[str, Callable[[str, int], str]]] = field(default_factory=list)
    resolved: list[tuple[str, str]] = field(default_factory=list)  # (session key, choice) per resolved entry
    decided: list[tuple[str, str]] = field(default_factory=list)  # (command, choice) of each entry Hermes resolved
    queue: dict[str, list[dict[str, Any]]] = field(default_factory=dict)  # Hermes' _gateway_queues, by session key
    ids: Iterator[int] = field(default_factory=itertools.count)

    def fire(self, name: str, **kwargs: object) -> None:
        CALLBACKS[name](**kwargs)

    def requests(self) -> list[dict[str, Any]]:
        frames = [json.loads(build("d1", 7 + n)) for n, (_lane, build) in enumerate(self.stored)]
        return [frame for frame in frames if frame["type"] == "approval.request"]  # not card.state (T1.354c)

    def every_frame(self) -> list[str]:
        return self.sent + [build("d1", 1) for _lane, build in self.stored]

    def enqueue(self, command: str, keys: tuple[str, ...] = ("tests",), session_key: str = "sk-1") -> dict[str, object]:
        """Hermes' ``_await_gateway_decision`` enqueue: the entry and the hook payload built from it."""
        entry = {"command": command, "pattern_key": keys[0], "pattern_keys": list(keys), "description": MARKER}
        entry["request_id"] = f"rq-{next(self.ids)}"
        self.queue.setdefault(session_key, []).append(entry)
        payload: dict[str, object] = {"command": command, "description": MARKER, "pattern_key": keys[0]}
        return payload | {"pattern_keys": list(keys), "session_key": session_key, "surface": "gateway"}

    def pending(self, session_key: str) -> list[dict[str, Any]]:
        return [dict(entry) for entry in self.queue.get(session_key, [])]  # list_gateway_approvals: copies

    def resolve(self, session_key: str, choice: str, request_id: str | None = None) -> int:
        """Pinned ``resolve_gateway_approval``: the entry with *request_id*, or the FIFO head without one."""
        queue = self.queue.get(session_key, [])
        if not queue:
            return 0
        targets = [e for e in queue if e["request_id"] == request_id] if request_id else [queue[0]]
        for entry in targets:
            queue.remove(entry)
            self.resolved.append((session_key, choice))
            self.decided.append((entry["command"], choice))
        return len(targets)


def make_rig() -> Rig:
    counter = iter(range(10**6))

    def header() -> tuple[str, str]:
        return f"01JABCDEFGHJKMNPQRSTV{next(counter):05d}", "2026-11-07T02:00:00Z"

    rig = Rig(cast(Any, None), {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": CHAT})
    cfg = cast(Any, SimpleNamespace(lanes=("assistant", "work"), approval_ttl_s=120))
    deps = HubDeps(cfg, SCHEMA, lambda: [], header, lambda: 0.0, lambda lane, build: rig.stored.append((lane, build)))
    rig.hub = StatusHub(deps, lambda _d, text: rig.sent.append(text) is None, cast(Any, FakeLoop()))
    status_wiring.set_session_reader(lambda name: rig.env.get(name, ""))
    status_wiring.set_resolver(rig.resolve, rig.pending)
    status_wiring.bind(rig.hub)
    return rig


def reset() -> None:
    status_wiring.unbind()
    status_wiring.set_session_reader(status_wiring._hermes_session_env)
    status_wiring.set_resolver(status_wiring._hermes_resolve)


def turn(method: str, message_id: str | None = None, chat_id: str = CHAT) -> None:
    status_wiring.on_turn(method, SimpleNamespace(source=SimpleNamespace(chat_id=chat_id), message_id=message_id))


def ask(
    rig: Rig, command: str = "make test", keys: tuple[str, ...] = ("tests",), session_key: str = "sk-1", **extra: object
) -> None:
    """Hermes enqueues the gateway entry, then fires ``pre_approval_request`` with its payload (+ *extra*)."""
    rig.fire("pre_approval_request", **(rig.enqueue(command, keys, session_key) | extra))
