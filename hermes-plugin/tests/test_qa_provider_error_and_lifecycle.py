# SPDX-License-Identifier: Apache-2.0
"""QA: the typed provider error at turn end, never a provider text kept or logged, and the hub lifecycle."""

from __future__ import annotations

import asyncio
import logging
from collections import deque
from types import ModuleType, SimpleNamespace
from typing import Any

import pytest
from edge_helpers import other_user, short_dir
from qa_status_rig import CHAT, build_rig, device, standin  # noqa: F401 - the fixture is used by name

from glasses import edge_auth, status_wiring
from glasses.provider_errors import MESSAGES

from test_adapter import adapter_module, new_adapter  # noqa: F401 - the fixture is used by name

TURN = (
    "pre_llm_call",
    "pre_tool_call",
    "pre_approval_request",
    "post_approval_response",
    "post_tool_call",
    "on_stream_start",
)


def errors_then_state(rig: Any, device_id: str = "d1") -> tuple[list[dict[str, Any]], list[str]]:
    frames = [f for f, _ in rig.wire.frames(device_id)]
    return [f for f in frames if f["type"] == "error"], [f["type"] for f in frames]


@pytest.mark.parametrize("outcome", ["SUCCESS", "FAILURE"])
def test_a_billing_failure_gives_one_out_of_credits_error_then_idle(standin: ModuleType, outcome: str) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    rig.loop.advance(0.4)
    rig.fire("api_request_error", reason="billing")
    assert errors_then_state(rig)[0] == []  # nothing before the turn ends
    rig.loop.advance(0.4)
    rig.end(outcome)
    rig.loop.advance(1.0)
    frames = [f for f, _ in rig.wire.frames("d1")]
    errors = [f for f in frames if f["type"] == "error"]
    assert len(errors) == 1 and errors[0]["body"] == {"code": "out_of_credits", "message": MESSAGES["out_of_credits"]}
    assert "seq" not in errors[0] and "corr" not in errors[0]
    tail = frames[frames.index(errors[0]) + 1 :]
    assert [f["body"]["state"] for f in tail] == ["idle"] and tail[0]["type"] == "agent.status"


def test_two_rate_limit_failures_then_a_good_call_send_no_error(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    rig.fire("api_request_error", reason="rate_limit")
    rig.fire("api_request_error", reason="rate_limit")
    rig.fire("post_api_request")
    rig.end("SUCCESS")
    assert errors_then_state(rig)[0] == []


@pytest.mark.parametrize(
    ("kwargs", "code"),
    [
        ({"reason": "rate_limit"}, "rate_limited"),
        ({"reason": "billing"}, "out_of_credits"),
        ({"reason": "overloaded"}, "provider_down"),
        ({"reason": "no_such_reason", "status_code": 503}, "provider_down"),
        ({"reason": "no_such_reason"}, "provider_error"),
        ({}, "provider_error"),
    ],
)
def test_a_held_failure_maps_to_its_typed_code_without_seq(
    standin: ModuleType,  # noqa: F811 - fixture by name
    kwargs: dict[str, Any],
    code: str,
) -> None:
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    rig.fire("api_request_error", **kwargs)
    rig.end("FAILURE")
    errors, _ = errors_then_state(rig)
    assert [e["body"]["code"] for e in errors] == [code] and "seq" not in errors[0]


def test_a_turn_without_a_provider_failure_sends_no_error(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    rig.end("SUCCESS")
    rig.start()
    rig.end("FAILURE")  # a failure of another kind: no api_request_error was seen
    assert errors_then_state(rig)[0] == []


def test_a_failure_from_a_turn_that_never_ended_is_cleared_when_the_next_turn_starts(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    rig.fire("api_request_error", reason="billing")  # that turn never reaches its end
    rig.start()
    rig.end("SUCCESS")
    assert errors_then_state(rig)[0] == []


def test_the_error_goes_only_to_devices_holding_the_lane_and_a_failure_of_one_chat_not_to_another(
    standin: ModuleType,  # noqa: F811 - fixture by name
) -> None:
    rig = build_rig(standin, [device("d1", "assistant"), device("d2", "work")])
    rig.start()
    rig.fire("api_request_error", reason="billing")
    rig.end("FAILURE", "glasses:work")  # another chat ends: no error for it
    assert errors_then_state(rig, "d2")[0] == [] and errors_then_state(rig)[0] == []
    rig.end("FAILURE")
    assert len(errors_then_state(rig)[0]) == 1 and errors_then_state(rig, "d2")[0] == []


def test_a_failure_whose_text_cannot_even_be_printed_never_breaks_the_hook(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    class Hostile:
        def __str__(self) -> str:
            raise RuntimeError("no str")

        __repr__ = __str__

    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    assert (
        status_wiring.CALLBACKS["api_request_error"](reason=Hostile(), status_code=Hostile(), error=Hostile()) is None
    )
    rig.end("FAILURE")
    assert [e["body"]["code"] for e in errors_then_state(rig)[0]] == ["provider_error"]


def holds(obj: object, marker: str, seen: set[int] | None = None, depth: int = 0) -> bool:
    """Whether *marker* is in any string reachable from *obj* through containers and instance attributes."""
    seen = set() if seen is None else seen
    if id(obj) in seen or depth > 12:
        return False
    seen.add(id(obj))
    if isinstance(obj, (str, bytes)):
        return marker in (obj if isinstance(obj, str) else obj.decode("utf-8", "replace"))
    if isinstance(obj, dict):
        return any(holds(x, marker, seen, depth + 1) for kv in obj.items() for x in kv)
    if isinstance(obj, (list, tuple, set, frozenset, deque)):
        return any(holds(x, marker, seen, depth + 1) for x in obj)
    if callable(obj) and not hasattr(obj, "__dict__"):
        return False
    return holds(getattr(obj, "__dict__", {}), marker, seen, depth + 1) if hasattr(obj, "__dict__") else False


def test_no_marker_of_the_hook_payloads_is_in_a_frame_the_hub_or_a_log_record(
    standin: ModuleType,  # noqa: F811 - fixture by name
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(1)
    logging.getLogger().setLevel(1)
    tag = f"{id(caplog):x}"
    names = ("args", "result", "user", "history", "command", "description", "error", "request")
    marks = {n: f"qa-mark-{n}-{tag}" for n in names}
    key = "sk-" + "A1b2C3d4" * 5 + tag
    rig = build_rig(standin, [device("d1", "assistant")])
    payload = {
        "args": {"x": marks["args"]}, "result": marks["result"], "user_message": marks["user"],
        "conversation_history": [{"role": "user", "content": marks["history"]}], "command": marks["command"],
        "description": marks["description"],
    }  # fmt: skip
    rig.start()
    for name in TURN:
        rig.loop.advance(0.4)
        rig.fire(name, **payload)
    error = SimpleNamespace(message=marks["error"])
    rig.fire(
        "api_request_error",
        reason="billing",
        status_code=402,
        error=error,
        request={"api_key": key, "m": marks["request"]},
    )
    mid_flight = [*marks.values(), key]
    assert not [m for m in mid_flight if holds(rig.hub, m)]  # the held failure keeps no text
    rig.end("FAILURE")
    rig.loop.advance(2.0)
    sent = " ".join(t for _d, t, _s in rig.wire.sent)
    logged = " ".join(r.getMessage() + repr(r.args) + str(r.exc_info) for r in caplog.records)
    for m in [*marks.values(), key]:
        assert m not in sent and m not in logged and not holds(rig.hub, m)
    assert any('"out_of_credits"' in t for _d, t, _s in rig.wire.sent)


def test_disconnect_unbinds_so_every_hook_is_a_no_op_afterwards(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    assert status_wiring.snapshot(device("d1", "assistant"))  # bound: a snapshot exists
    asyncio.run(rig.adapter.disconnect())
    rig.fire("pre_tool_call")
    assert status_wiring.snapshot(device("d1", "assistant")) == [] and rig.wire.sent == []


def edge_extra(sock: Any, tmp_path: Any) -> dict[str, object]:
    user = other_user().pw_name
    signer = {"user": user, "public_dir": str(tmp_path / "pub"), "socket": "/run/device-signer/signer.sock"}
    return {"edge": {"socket": str(sock), "user": user}, "signer": signer, "state_dir": str(tmp_path / "state")}


def test_a_connected_edge_binds_the_hub_and_disconnect_unbinds_it(
    standin: ModuleType,  # noqa: F811 - fixture by name
    tmp_path: Any,
    monkeypatch: Any,
) -> None:
    monkeypatch.setattr(edge_auth, "peer_uid", lambda _t: other_user().pw_uid)
    probe = device("d1", "assistant")
    with short_dir() as d:
        adapter = new_adapter(standin, edge_extra(d / "edge.sock", tmp_path))

        async def run() -> tuple[int, int]:
            assert await adapter.connect() is True
            bound = len(status_wiring.snapshot(probe))
            await adapter.disconnect()
            return bound, len(status_wiring.snapshot(probe))

        assert asyncio.run(run()) == (1, 0)


def test_an_edge_start_that_fails_after_the_bind_leaves_no_hub_bound(
    standin: ModuleType,  # noqa: F811 - fixture by name
    tmp_path: Any,
    monkeypatch: Any,
) -> None:
    monkeypatch.setattr(edge_auth, "peer_uid", lambda _t: other_user().pw_uid)

    async def broken(*_a: object, **_k: object) -> None:
        raise RuntimeError("serve failed")

    monkeypatch.setattr(standin, "serve", broken)
    with short_dir() as d:
        adapter = new_adapter(standin, edge_extra(d / "edge.sock", tmp_path))
        assert asyncio.run(adapter.connect()) is False
    assert status_wiring.snapshot(device("d1", "assistant")) == [] and CHAT
