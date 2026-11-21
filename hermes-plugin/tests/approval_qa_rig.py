# SPDX-License-Identifier: Apache-2.0
"""Rig of the QA approval tests: an own harness over the public ``status_wiring`` / ``approval_request`` API (not the
Developer's ``approval_rig``). The frame schema is the repo's ``protocol/envelope.schema.json``; time is a settable
clock; Hermes' resolver is a recorder. No Hermes import."""

from __future__ import annotations

import itertools
import json
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from types import SimpleNamespace
from typing import Any, cast

from jsonschema import Draft202012Validator

from glasses import status_wiring
from glasses.approval_request import Desk, DeskPorts
from glasses.status_wiring import CALLBACKS, HubDeps, StatusHub

ROOT = Path(__file__).resolve().parents[2]
SCHEMA = Draft202012Validator(json.loads((ROOT / "protocol" / "envelope.schema.json").read_text("utf-8")))
CHAT = "glasses:assistant"
OTHER_CHAT = "glasses:work"
T0 = 1_793_000_000.0  # 2026-10-26T07:33:20Z
MARKER = "QAZ-MARK-5519"
ALLOWED_KEYS = {"approvalId", "source", "profile", "tool", "summary", "forText", "requestedAt", "cwd", "detail"}
ALLOWED_KEYS |= {"choices", "expiresAt"}


class Loop:
    """Runs a hop at once, as the adapter's loop would on the next tick."""

    def call_soon_threadsafe(self, fn: Callable[..., None], *args: object) -> None:
        fn(*args)

    def call_later(self, _delay: float, _fn: Callable[[], None]) -> SimpleNamespace:
        return SimpleNamespace(cancel=lambda: None)


@dataclass
class QaRig:
    hub: StatusHub
    env: dict[str, str]
    now: list[float] = field(default_factory=lambda: [T0])
    live: list[str] = field(default_factory=list)  # agent.status and other live frames
    stored: list[tuple[str, Callable[[str, int], str]]] = field(default_factory=list)
    resolved: list[tuple[str, str]] = field(default_factory=list)  # (session key, choice) per entry Hermes resolved
    decided: list[tuple[str, str]] = field(default_factory=list)  # (command, choice) per entry Hermes resolved
    queue: dict[str, list[dict[str, Any]]] = field(default_factory=dict)  # Hermes' gateway queue per session key
    calls: list[tuple[str, str, str | None]] = field(default_factory=list)  # every resolve call (key, choice, id)
    seq: itertools.count[int] = field(default_factory=lambda: itertools.count(1))
    issued: int = 0  # approval ids handed out by the Desk's id source (a refused card consumes one too)

    def next_id(self) -> str:
        self.issued += 1
        return f"appr-{self.issued}"

    def enqueue(self, command: str, session_key: str = "sk-1", keys: tuple[str, ...] | None = None) -> dict[str, Any]:
        """Hermes' own queue entry (with a request id), as ``_await_gateway_decision`` makes it; returns the entry."""
        keys = keys if keys is not None else (f"pk:{command}",)
        entry = {"command": command, "pattern_key": keys[0], "pattern_keys": list(keys), "description": MARKER}
        entry["request_id"] = f"rq-{next(self.seq)}"
        self.queue.setdefault(session_key, []).append(entry)
        return entry

    def pending(self, session_key: str) -> list[dict[str, Any]]:
        return [dict(e) for e in self.queue.get(session_key, [])]

    def resolve(self, session_key: str, choice: str, request_id: str | None = None) -> int:
        """Hermes' ``resolve_gateway_approval`` as pinned: the entry with *request_id*, else the FIFO head."""
        self.calls.append((session_key, choice, request_id))
        queue = self.queue.get(session_key, [])
        targets = [e for e in queue if e["request_id"] == request_id] if request_id else queue[:1]
        for entry in targets:
            queue.remove(entry)
            self.resolved.append((session_key, choice))
            self.decided.append((entry["command"], choice))
        return len(targets)

    def fire(self, name: str, **kwargs: object) -> None:
        CALLBACKS[name](**kwargs)

    def requests(self) -> list[dict[str, Any]]:
        """The stored ``approval.request`` frames (not ``card.state``), built for device d1 with seq 1, 2, ..."""
        frames = [json.loads(build("d1", n + 1)) for n, (_lane, build) in enumerate(self.stored)]
        return [frame for frame in frames if frame["type"] == "approval.request"]

    def card_states(self) -> list[dict[str, Any]]:
        """The stored ``card.state`` bodies (T1.354c), in order."""
        frames = [json.loads(build("d1", n + 1)) for n, (_lane, build) in enumerate(self.stored)]
        return [frame["body"] for frame in frames if frame["type"] == "card.state"]

    def every_frame(self) -> list[str]:
        return self.live + [build("d1", n + 1) for n, (_lane, build) in enumerate(self.stored)]

    def ids(self) -> list[str]:
        return [frame["body"]["approvalId"] for frame in self.requests()]


def make_rig(lanes: tuple[str, ...] = ("assistant", "work")) -> QaRig:
    header_n = itertools.count(1)

    def header() -> tuple[str, str]:
        return f"01J8ZQ0000000000000000{next(header_n):04d}", "2026-11-07T04:00:00Z"

    rig = QaRig(cast(Any, None), {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": CHAT})
    deps = HubDeps(
        cast(Any, SimpleNamespace(lanes=lanes, approval_ttl_s=120)),
        SCHEMA,
        lambda: [],
        header,
        lambda: rig.now[0],
        lambda lane, build: rig.stored.append((lane, build)),
    )
    rig.hub = StatusHub(deps, lambda _device, text: rig.live.append(text) is None, cast(Any, Loop()))
    # an own Desk on the settable clock and a deterministic id source; Hermes' resolver is the recorder
    rig.hub.desk = Desk(DeskPorts(lambda: rig.now[0], lambda: rig.next_id(), lambda key: rig.pending(key), rig.resolve))
    status_wiring.set_session_reader(lambda name: rig.env.get(name, ""))
    status_wiring.bind(rig.hub)
    return rig


def reset() -> None:
    status_wiring.unbind()
    status_wiring.set_session_reader(status_wiring._hermes_session_env)
    status_wiring.set_resolver(status_wiring._hermes_resolve)


def turn(method: str, message_id: object = None, chat_id: str = CHAT) -> None:
    event = SimpleNamespace(source=SimpleNamespace(chat_id=chat_id), message_id=message_id)
    status_wiring.on_turn(method, event)


def prompt(rig: QaRig, command: str = "make test", session_key: str = "sk-1", **extra: object) -> dict[str, Any]:
    """Hermes queues the entry, then fires ``pre_approval_request`` with the payload built from it (+ *extra*)."""
    keys = extra.get("pattern_keys")
    entry = rig.enqueue(command, session_key, tuple(keys) if isinstance(keys, list) else None)
    hook: dict[str, object] = {
        "command": command,
        "pattern_key": entry["pattern_key"],
        "pattern_keys": entry["pattern_keys"],
    }
    rig.fire("pre_approval_request", **(hook | {"surface": "gateway", "session_key": session_key} | extra))
    return entry


def decide(rig: QaRig, entry: dict[str, Any], choice: str = "deny", session_key: str = "sk-1") -> None:
    """Another surface (Telegram, CLI, timeout) decides *entry*: Hermes pops it and fires ``post_approval_response``."""
    rig.resolve(session_key, choice, entry["request_id"])
    hook = {"command": entry["command"], "pattern_keys": entry["pattern_keys"], "session_key": session_key}
    rig.fire("post_approval_response", **(hook | {"choice": choice, "surface": "gateway"}))  # T1.354c: gateway only


def answer_live(rig: QaRig, choice: str = "deny", lanes: tuple[str, ...] = ("assistant",)) -> str:
    """Answer the newest shown card (T1.354c: a session shows its next card only after the live one closes)."""
    return respond(rig.ids()[-1], choice, lanes)


def respond(
    approval_id: str,
    choice: str = "once",
    lanes: tuple[str, ...] = ("assistant",),
    via: str = "phone",
) -> str:
    body = cast(Any, {"approvalId": approval_id, "choice": choice, "via": via})
    return status_wiring.answer(lanes, body)


CONSENT = "Allow the MCP server to delete the repository?"


def mcp_consent(rig: QaRig, session_key: str = "sk-1") -> dict[str, object]:
    """An MCP elicitation consent: queued in the same Hermes queue, hook fired with its own surface (no card)."""
    entry = rig.enqueue(CONSENT, session_key, ("mcp_elicitation",))
    issued = rig.issued
    rig.fire(
        "pre_approval_request",
        command=CONSENT,
        surface="mcp-elicitation",
        session_key=session_key,
        pattern_keys=["mcp_elicitation"],
    )
    rig.issued = issued  # the refused card burned an id from the Desk's source; keep appr-N = the Nth card
    return entry


def queued(rig: QaRig, session_key: str = "sk-1") -> list[str]:
    return [e["command"] for e in rig.queue.get(session_key, [])]
