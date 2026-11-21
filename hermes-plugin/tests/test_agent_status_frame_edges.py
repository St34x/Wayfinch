# SPDX-License-Identifier: Apache-2.0
"""The ``agent.status`` frame at its edges: chatId bound and pattern, plan step bounds and types, no unknown state,
extra field or free string at any depth, no ``seq`` in either direction, never an outbox row, delivery by lane.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import pytest
from jsonschema import Draft202012Validator
from outbox_helpers import A, rows, store

from glasses.agent_status import STATES, Status, StatusSender, status_frame
from glasses.envelope import FrameRejected, decode
from glasses.envelope_encode import EncodeRefused, encode

PROTOCOL = Path(__file__).resolve().parents[2] / "protocol"
VALIDATOR = Draft202012Validator(json.loads((PROTOCOL / "envelope.schema.json").read_text(encoding="utf-8")))
HEADER = ("01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-10-03T18:00:00Z")
LANE_32 = "a" + "b" * 31


def frame(chat: Any = "glasses:assistant", state: Any = "thinking", step: Any = None) -> dict[str, Any]:
    body: dict[str, Any] = {"chatId": chat, "state": state}
    if step is not None:
        body["step"] = step
    return {"v": 1, "id": HEADER[0], "type": "agent.status", "ts": HEADER[1], "body": body}


def refused(value: dict[str, Any]) -> str:
    with pytest.raises(EncodeRefused) as caught:
        encode(value, VALIDATOR)  # type: ignore[arg-type]
    return caught.value.reason


@pytest.mark.parametrize("chat", ["glasses:a", f"glasses:{LANE_32}", "glasses:work-1_x", "glasses:a0"])
def test_a_chat_id_inside_the_pattern_encodes(chat: str) -> None:
    assert json.loads(encode(frame(chat), VALIDATOR))["body"]["chatId"] == chat  # type: ignore[arg-type]


@pytest.mark.parametrize(
    "chat",
    [
        f"glasses:{LANE_32}b",  # lane of 33 characters: chatId of 41
        "glasses:",
        "glasses:1abc",
        "glasses:-abc",
        "glasses:Abc",
        "glasses:a b",
        "glasses:a.b",
        "glasses:work\n",
        "glasses:work\r",
        "glasses:work\r\n",
        "glasses:wo\u0085rk",
        "glasses:wo\u2028rk",
        "glasses:wo\u2029rk",
        "glasses:w\u00f6rk",
        "glasses:work\u0000",
        "Glasses:work",
        "telegram:work",
        " glasses:work",
        "glasses:work ",
        "glasses:work:x",
        "glasses",
        "",
        None,
        5,
        ["glasses:work"],
        {"id": "glasses:work"},
    ],
)
def test_a_chat_id_outside_the_pattern_is_refused(chat: Any) -> None:
    assert refused(frame(chat)) == "schema"


@pytest.mark.parametrize("n,of", [(1, 1), (1, 99), (99, 99), (50, 99), (1, 2)])
def test_a_step_inside_its_bounds_encodes(n: int, of: int) -> None:
    body = json.loads(encode(frame(step={"n": n, "of": of}), VALIDATOR))["body"]  # type: ignore[arg-type]
    assert body["step"] == {"n": n, "of": of}


@pytest.mark.parametrize(
    "n,of",
    [(0, 1), (0, 0), (-1, 5), (1, 0), (1, 100), (100, 100), (100, 99), (10**30, 99), (1, 10**30)],
)
def test_a_step_outside_one_to_ninety_nine_is_refused(n: int, of: int) -> None:
    assert refused(frame(step={"n": n, "of": of})) == "schema"


@pytest.mark.parametrize("n,of", [(2, 1), (99, 98), (50, 49), (3, 2)])
def test_a_step_past_its_total_is_refused_by_rule(n: int, of: int) -> None:
    assert refused(frame(step={"n": n, "of": of})) == "step_order"


@pytest.mark.parametrize("n,of", [(True, True), (True, 2), (1, True), (False, 1)])
def test_booleans_are_not_step_integers(n: Any, of: Any) -> None:
    assert refused(frame(step={"n": n, "of": of})) == "schema"


@pytest.mark.parametrize("n,of", [(1.0, 2), (1, 2.0), (2.0, 2.0), (99.0, 99), (1e0, 5)])
def test_a_whole_float_is_not_a_step_integer(n: Any, of: Any) -> None:
    assert refused(frame(step={"n": n, "of": of})) == "not_integer"


@pytest.mark.parametrize("n,of", [(1.5, 2), (1, 2.5), (float("nan"), 2), (float("inf"), 2), (1, 1e999)])
def test_a_fractional_or_non_finite_float_is_refused(n: Any, of: Any) -> None:
    refused(frame(step={"n": n, "of": of}))


@pytest.mark.parametrize(
    "step",
    [
        {},
        {"n": 1},
        {"of": 2},
        {"n": "1", "of": 2},
        {"n": None, "of": 2},
        {"n": [1], "of": 2},
        {"n": 1, "of": 2, "label": "x"},
        {"n": 1, "of": 2, "path": "/etc/passwd"},
        {"n": 1, "of": 2, "N": 1},
        [1, 2],
        "1/2",
        1,
        True,
    ],
)
def test_a_malformed_step_is_refused(step: Any) -> None:
    value = frame()
    value["body"]["step"] = step
    assert refused(value) == "schema"


def test_a_step_set_to_null_is_refused() -> None:
    value = frame()
    value["body"]["step"] = None
    assert refused(value) == "schema"


@pytest.mark.parametrize(
    "state",
    [
        "",
        "sleeping",
        "THINKING",
        "Thinking",
        "thinking ",
        " thinking",
        "thinking\n",
        "think\u0456ng",
        None,
        1,
        True,
        ["tool"],
        {"tool": 1},
    ],
)
def test_an_unknown_state_is_refused_whatever_its_shape(state: Any) -> None:
    assert refused(frame(state=state)) == "schema"


def test_a_missing_required_field_is_refused() -> None:
    for field in ("chatId", "state"):
        value = frame()
        del value["body"][field]
        assert refused(value) == "schema"
    value = frame()
    value["body"] = {}
    assert refused(value) == "schema"


@pytest.mark.parametrize(
    "where,key,payload",
    [
        ("frame", "text", "hello"),
        ("frame", "label", "run tests"),
        ("frame", "corr", "run tests"),  # the envelope's own corr is a ULID, never free text
        ("frame", "corr", "/etc/passwd"),
        ("body", "label", "run tests"),
        ("body", "text", "hello"),
        ("body", "tool", "bash"),
        ("body", "path", "/etc/passwd"),
        ("body", "command", "rm -rf /"),
        ("body", "argument", "--force"),
        ("body", "message", "provider said no"),
        ("body", "detail", {"a": "b"}),
        ("body", "extra", None),
        ("step", "label", "x"),
        ("step", "text", "x"),
        ("step", "extra", 1),
    ],
)
def test_no_extra_field_or_free_string_passes_at_any_depth(where: str, key: str, payload: Any) -> None:
    value = frame(step={"n": 1, "of": 2})
    target = {"frame": value, "body": value["body"], "step": value["body"]["step"]}[where]
    target[key] = payload
    assert refused(value) == "schema"


def test_every_string_of_an_encoded_frame_comes_from_a_closed_set() -> None:
    for state in STATES:
        for step in (None, (1, 1), (99, 99)):
            decoded = json.loads(encode(status_frame(Status("glasses:work", state, step), HEADER), VALIDATOR))  # type: ignore[arg-type]
            assert set(decoded) == {"v", "id", "type", "ts", "body"}
            assert set(decoded["body"]) <= {"chatId", "state", "step"}
            assert decoded["body"]["state"] in STATES and decoded["body"]["chatId"] == "glasses:work"
            assert set(decoded["body"].get("step", {"n": 1, "of": 1})) == {"n", "of"}


@pytest.mark.parametrize("seq", [0, 1, 5, 2**53 - 1, 2**53, -1, None, "1", True, 1.0])
def test_a_seq_is_refused_at_encode_whatever_its_value(seq: Any) -> None:
    value = frame()
    value["seq"] = seq
    refused(value)


@pytest.mark.parametrize("with_seq", [False, True])
@pytest.mark.parametrize("step", [None, {"n": 1, "of": 2}])
def test_the_device_may_never_send_agent_status(with_seq: bool, step: Any) -> None:
    value = frame(step=step)
    if with_seq:
        value["seq"] = 3
    with pytest.raises(FrameRejected):
        decode(json.dumps(value), VALIDATOR)  # type: ignore[arg-type]


def test_a_status_frame_cannot_enter_the_outbox_numbering(tmp_path: Path) -> None:
    outbox_store = store(tmp_path)

    def build(seq: int) -> str:  # the way the outbox numbers a frame
        return encode(status_frame(Status("glasses:work", "thinking"), HEADER) | {"seq": seq}, VALIDATOR)  # type: ignore[arg-type,operator]

    with pytest.raises(EncodeRefused):
        outbox_store.add(A, build)
    assert rows(tmp_path) == []


@dataclass
class Device:
    device_id: str
    lanes: tuple[str, ...]
    revoked_at: str | None = None


def sender(sent: list[tuple[str, str]], down: frozenset[str] = frozenset()) -> StatusSender:
    def send(device_id: str, text: str) -> bool:
        sent.append((device_id, text))
        return device_id not in down

    return StatusSender(lambda value: encode(value, VALIDATOR), send, lambda: HEADER)  # type: ignore[arg-type]


DEVICES = [
    Device("dev_assistant", ("assistant",)),
    Device("dev_work", ("work",)),
    Device("dev_both", ("assistant", "work")),
    Device("dev_none", ()),
    Device("dev_revoked", ("work",), revoked_at="2026-10-01T00:00:00Z"),
]


@pytest.mark.parametrize(
    "lane,expected",
    [
        ("work", ["dev_work", "dev_both"]),
        ("assistant", ["dev_assistant", "dev_both"]),
        ("other", []),
    ],
)
def test_each_status_reaches_only_the_devices_holding_its_lane(lane: str, expected: list[str]) -> None:
    sent: list[tuple[str, str]] = []
    assert sender(sent).deliver(Status(f"glasses:{lane}", "tool", (1, 2)), DEVICES) == len(expected)
    assert [device for device, _ in sent] == expected
    assert all(json.loads(text)["body"]["chatId"] == f"glasses:{lane}" for _, text in sent)


def test_two_devices_on_different_lanes_never_see_each_others_status() -> None:
    sent: list[tuple[str, str]] = []
    pair = [Device("dev_a", ("assistant",)), Device("dev_w", ("work",))]
    sender(sent).deliver(Status("glasses:work", "approval"), pair)
    sender(sent).deliver(Status("glasses:assistant", "idle"), pair)
    assert [(device, json.loads(text)["body"]["chatId"]) for device, text in sent] == [
        ("dev_w", "glasses:work"),
        ("dev_a", "glasses:assistant"),
    ]


def test_every_recipient_gets_the_same_text_without_its_device_id() -> None:
    sent: list[tuple[str, str]] = []
    sender(sent).deliver(Status("glasses:work", "queued"), DEVICES)
    assert len({text for _, text in sent}) == 1
    assert all(device not in text for device, text in sent)


def test_a_failed_send_to_one_device_is_dropped_and_not_retried() -> None:
    sent: list[tuple[str, str]] = []
    assert sender(sent, down=frozenset({"dev_work"})).deliver(Status("glasses:work", "idle"), DEVICES) == 1
    assert [device for device, _ in sent] == ["dev_work", "dev_both"]


def test_a_revoked_device_gets_nothing_even_on_its_lane() -> None:
    sent: list[tuple[str, str]] = []
    sender(sent).deliver(
        Status("glasses:work", "idle"), [Device("dev_revoked", ("work",), revoked_at="2026-10-01T00:00:00Z")]
    )
    assert sent == []


@pytest.mark.parametrize("chat", ["telegram:assistant", "glasses:Assistant", "glasses:", "assistant"])
def test_a_chat_outside_the_pattern_raises_before_any_send(chat: str) -> None:
    sent: list[tuple[str, str]] = []
    devices = [Device("dev_a", ("assistant",)), Device("dev_x", (chat,))]
    with pytest.raises(EncodeRefused):
        sender(sent).deliver(Status(chat, "idle"), devices)
    assert sent == []
