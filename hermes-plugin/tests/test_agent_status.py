# SPDX-License-Identifier: Apache-2.0
"""T1.351a: the ephemeral ``agent.status`` frame (protocol/README.md, Delivery).

The frame never carries ``seq`` and never enters the outbox; ``encode`` refuses an unknown state, a field outside the
schema (a free string such as a label, path or argument), ``n`` > ``of`` and a ``seq``; the device may not send it;
status frames are limited to one per 350 ms per chat, newest wins; they go only to devices holding the chat's lane.
"""

from __future__ import annotations

import ast
import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator

from glasses import agent_status
from glasses.agent_status import MIN_GAP_S, STATES, Status, StatusLimiter, StatusSender, status_frame
from glasses.envelope import InvalidSeq, decode
from glasses.envelope_encode import EncodeRefused, encode

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
VALIDATOR = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))
HEADER = ("01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-10-03T18:00:00Z")


def frame_of(status: Status) -> dict[str, Any]:
    return dict(status_frame(status, HEADER))


@pytest.mark.parametrize("state", STATES)
def test_every_state_encodes_without_seq(state: str) -> None:
    text = encode(status_frame(Status("glasses:assistant", state), HEADER), VALIDATOR)  # type: ignore[arg-type]
    assert "seq" not in json.loads(text) and json.loads(text)["body"]["state"] == state


def test_states_are_the_schema_enum() -> None:
    schema = json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8"))
    assert list(STATES) == schema["$defs"]["body.agent.status"]["properties"]["state"]["enum"]


def test_a_step_encodes_and_n_past_of_is_refused() -> None:
    assert json.loads(encode(status_frame(Status("glasses:work", "tool", (3, 3)), HEADER), VALIDATOR))["body"][
        "step"
    ] == {"n": 3, "of": 3}
    with pytest.raises(EncodeRefused) as caught:
        encode(status_frame(Status("glasses:work", "tool", (4, 3)), HEADER), VALIDATOR)
    assert caught.value.reason == "step_order"


@pytest.mark.parametrize(
    "change",
    [
        lambda f: f["body"].update(state="sleeping"),
        lambda f: f["body"].update(label="run tests"),
        lambda f: f["body"].update(path="/etc/passwd"),
        lambda f: f["body"].update(argument="--force"),
        lambda f: f["body"].update(step={"n": 1, "of": 2, "label": "x"}),
        lambda f: f["body"].update(step={"n": 0, "of": 2}),
        lambda f: f["body"].update(step={"n": 1, "of": 100}),
        lambda f: f["body"].update(step={"n": "1", "of": 2}),
        lambda f: f["body"].update(step={"n": True, "of": 2}),
        lambda f: f["body"].update(chatId="glasses:Work"),
        lambda f: f.update(text="hello"),
    ],
)
def test_encode_refuses_anything_outside_the_schema(change: Any) -> None:
    frame = frame_of(Status("glasses:assistant", "tool"))
    change(frame)
    with pytest.raises(EncodeRefused) as caught:
        encode(frame, VALIDATOR)  # type: ignore[arg-type]
    assert caught.value.reason == "schema"


def test_a_seq_on_agent_status_is_refused_both_ways() -> None:
    frame = frame_of(Status("glasses:assistant", "thinking")) | {"seq": 5}
    with pytest.raises(EncodeRefused):
        encode(frame, VALIDATOR)  # type: ignore[arg-type]
    with pytest.raises(InvalidSeq):  # the device never sends it, with or without seq
        decode(json.dumps(frame_of(Status("glasses:assistant", "idle"))), VALIDATOR)


def test_the_module_has_no_outbox_path() -> None:
    tree = ast.parse(Path(agent_status.__file__).read_text(encoding="utf-8"))
    imported = {node.module for node in ast.walk(tree) if isinstance(node, ast.ImportFrom)}
    names = {node.id for node in ast.walk(tree) if isinstance(node, ast.Name)}
    assert not any("outbox" in (module or "") for module in imported) and "Outbox" not in names


class Clock:
    def __init__(self) -> None:
        self.now = 0.0

    def __call__(self) -> float:
        return self.now


def test_one_frame_per_350_ms_per_chat_newest_wins() -> None:
    clock, sent = Clock(), {}
    limiter = StatusLimiter(clock)
    chats = [f"glasses:lane{i}" for i in range(32)]
    for tick in range(40):  # 32 chats change state every 50 ms for 2 s
        clock.now = tick * 0.05
        for chat in chats:
            go = limiter.offer(Status(chat, STATES[tick % len(STATES)]))
            for status in ([go] if go else []) + limiter.due():
                sent.setdefault(status.chat_id, []).append((clock.now, status.state))
    clock.now = 2.5
    for status in limiter.due():
        sent[status.chat_id].append((clock.now, status.state))
    for chat in chats:
        times = [at for at, _ in sent[chat]]
        assert all(b - a >= MIN_GAP_S - 1e-9 for a, b in zip(times, times[1:], strict=False)), chat
        assert sent[chat][-1][1] == STATES[39 % len(STATES)]  # the newest state is the last one sent
        assert len(times) <= 7


def test_a_state_inside_the_gap_waits_and_a_newer_one_replaces_it() -> None:
    clock = Clock()
    limiter = StatusLimiter(clock)
    assert limiter.offer(Status("glasses:a", "thinking")) is not None
    clock.now = 0.1
    assert limiter.offer(Status("glasses:a", "tool")) is None
    assert limiter.offer(Status("glasses:a", "streaming")) is None
    assert limiter.due() == []
    clock.now = 0.35
    assert limiter.due() == [Status("glasses:a", "streaming")] and limiter.due() == []


def test_snapshot_gives_each_lane_its_latest_state_or_idle() -> None:
    limiter = StatusLimiter(Clock())
    limiter.offer(Status("glasses:work", "tool"))
    limiter.offer(Status("glasses:assistant", "thinking"))
    assert limiter.snapshot(["assistant", "home"]) == [
        Status("glasses:assistant", "thinking"),
        Status("glasses:home", "idle"),
    ]


@dataclass
class Device:
    device_id: str
    lanes: tuple[str, ...]
    revoked_at: str | None = None


def test_sender_reaches_only_live_devices_of_the_lane_and_drops_failures() -> None:
    got: list[tuple[str, str]] = []

    def send(device_id: str, text: str) -> bool:
        got.append((device_id, text))
        return device_id != "dev_down"

    sender = StatusSender(lambda frame: encode(frame, VALIDATOR), send, lambda: HEADER)
    devices = [
        Device("dev_a", ("assistant",)),
        Device("dev_down", ("assistant",)),
        Device("dev_work", ("work",)),
        Device("dev_gone", ("assistant",), revoked_at="2026-10-01T00:00:00Z"),
    ]
    assert sender.deliver(Status("glasses:assistant", "thinking"), devices) == 1
    assert [device for device, _ in got] == ["dev_a", "dev_down"]
    assert all("seq" not in json.loads(text) for _, text in got)
