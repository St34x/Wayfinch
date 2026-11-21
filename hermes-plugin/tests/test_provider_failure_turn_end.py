# SPDX-License-Identifier: Apache-2.0
"""A provider failure held in a glasses turn is sent once, at turn end, as a typed ``error`` (live only, no ``seq``),
cleared by a later successful call or the next turn start; no provider or turn text reaches a frame, the hub or a log.
"""

from __future__ import annotations

import json
import logging

import pytest

from glasses.provider_errors import MESSAGES

from test_status_hooks_states import TURN_ORDER, Rig, device, make_rig, run_turn


def errors_and_last_state(rig: Rig) -> tuple[list[dict[str, object]], str]:
    frames = [json.loads(text) for _d, text, _t in rig.wire.sent]
    return [f for f in frames if f["type"] == "error"], frames[-1]["body"].get("state")


@pytest.mark.parametrize("ending", ["success", "failure"])
def test_billing_is_sent_as_out_of_credits_then_idle(ending: str) -> None:
    rig = make_rig([device("d1", "assistant")])
    rig.turn("turn_start")
    rig.fire("api_request_error", reason="billing", status_code=402, error={"message": "x"})
    rig.loop.advance(0.4)
    rig.turn("turn_end")
    rig.loop.advance(1.0)
    errors, last = errors_and_last_state(rig)
    assert [e["body"] for e in errors] == [{"code": "out_of_credits", "message": MESSAGES["out_of_credits"]}]
    assert "seq" not in errors[0] and "corr" not in errors[0] and last == "idle"


def test_a_recovered_retry_sends_no_error() -> None:
    rig = make_rig([device("d1", "assistant")])
    rig.turn("turn_start")
    rig.fire("api_request_error", reason="rate_limit")
    rig.fire("api_request_error", reason="rate_limit")
    rig.fire("post_api_request")
    rig.turn("turn_end")
    assert errors_and_last_state(rig)[0] == []


@pytest.mark.parametrize(
    ("kwargs", "code"),
    [
        ({"reason": "rate_limit"}, "rate_limited"),
        ({"reason": "billing"}, "out_of_credits"),
        ({"reason": "overloaded"}, "provider_down"),
        ({"reason": "made_up", "status_code": 503}, "provider_down"),
        ({}, "provider_error"),
    ],
)
def test_reasons_map_to_typed_codes(kwargs: dict[str, object], code: str) -> None:
    rig = make_rig([device("d1", "assistant")])
    rig.turn("turn_start")
    rig.fire("api_request_error", **kwargs)
    rig.turn("turn_end")
    errors = errors_and_last_state(rig)[0]
    assert [e["body"]["code"] for e in errors] == [code] and all("seq" not in e for e in errors)


def test_no_failure_no_error_and_a_stale_failure_is_cleared_at_turn_start() -> None:
    rig = make_rig([device("d1", "assistant")])
    run_turn(rig, 0.4)
    rig.fire("api_request_error", reason="billing")  # its turn never reaches its end
    rig.turn("turn_start")
    rig.turn("turn_end")
    assert errors_and_last_state(rig)[0] == []


def test_no_marker_reaches_a_frame_the_hub_or_a_log(caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.DEBUG, logger="glasses")
    marks = {k: f"mk-{k}-{id(caplog):x}" for k in ("args", "result", "user", "hist", "cmd", "desc", "err")}
    key = "sk-" + "Q" * 8 + f"{id(marks):x}"
    rig = make_rig([device("d1", "assistant")])
    rig.turn("turn_start")
    turn_kwargs = {
        "args": {"a": marks["args"]}, "result": marks["result"], "user_message": marks["user"],
        "conversation_history": [{"content": marks["hist"]}], "command": marks["cmd"], "description": marks["desc"],
    }  # fmt: skip
    for name in TURN_ORDER:
        rig.loop.advance(0.4)
        rig.fire(name, **turn_kwargs)
    rig.fire("api_request_error", reason="billing", error={"message": marks["err"]}, request={"api_key": key})
    rig.turn("turn_end")
    rig.loop.advance(2.0)
    seen = " ".join([t for _d, t, _s in rig.wire.sent] + [repr(rig.hub.__dict__)] + caplog.messages)
    assert not [m for m in [*marks.values(), key] if m in seen]
    assert [e["body"]["code"] for e in errors_and_last_state(rig)[0]] == ["out_of_credits"]
