# SPDX-License-Identifier: Apache-2.0
"""QA: the Hermes hooks drive ``agent.status`` for a glasses session only; they return nothing and never raise."""

from __future__ import annotations

import logging
import time
from types import ModuleType
from typing import Any, cast

import pytest
from qa_status_rig import CHAT, build_rig, device, standin  # noqa: F401 - the fixture is used by name

from glasses import status_wiring
from glasses.status_wiring import CALLBACKS

from test_adapter import adapter_module  # noqa: F401 - the fixture is used by name

HOOKS = (
    "pre_llm_call",
    "pre_tool_call",
    "pre_approval_request",
    "post_approval_response",
    "post_tool_call",
    "on_stream_start",
)


def run_flow(rig: Any, gap: float) -> None:
    rig.start()
    for name in HOOKS:
        rig.loop.advance(gap)
        rig.fire(name, args={"a": 1})
    rig.loop.advance(gap)
    rig.end("SUCCESS")


def test_a_turn_shows_each_state_in_order_without_step_or_seq(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    run_flow(rig, 0.4)
    frames = [f for f, _ in rig.wire.frames(kind="agent.status")]
    assert [f["body"]["state"] for f in frames] == [
        "thinking",
        "tool",
        "approval",
        "tool",
        "thinking",
        "streaming",
        "idle",
    ]
    assert all(f["body"]["chatId"] == CHAT and "step" not in f["body"] and "seq" not in f for f in frames)


def test_fast_events_give_one_frame_per_350_ms_and_the_flush_timer_sends_the_last_idle(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    run_flow(rig, 0.05)
    rig.loop.advance(1.0)  # no further event: only the timer can send what waits
    frames = rig.wire.frames(kind="agent.status")
    times = [at for _, at in frames]
    assert all(b - a >= 0.35 - 1e-9 for a, b in zip(times, times[1:], strict=False))
    assert frames[-1][0]["body"]["state"] == "idle" and len(frames) >= 2


@pytest.mark.parametrize(
    ("platform", "chat"),
    [
        ("telegram", CHAT),
        ("", ""),
        ("glasses", "glasses:nolane"),
        ("glasses", "glasses:Bad"),
        ("glasses", "telegram:assistant"),
    ],
)
def test_other_sessions_send_nothing_and_change_no_state(standin: ModuleType, platform: str, chat: str) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.env["HERMES_SESSION_PLATFORM"], rig.env["HERMES_SESSION_CHAT_ID"] = platform, chat
    for name in (*HOOKS, "api_request_error", "post_api_request"):
        rig.fire(name, reason="billing", args={})
    rig.loop.advance(2.0)
    assert rig.wire.sent == [] and rig.hub._limiter.current(chat) is None and rig.hub._held == {}


def test_a_session_without_variables_sends_nothing(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.env.clear()
    for name in HOOKS:
        rig.fire(name)
    assert rig.wire.sent == []


def test_the_adapter_turn_hooks_ignore_a_chat_of_another_platform_or_lane(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    for chat in ("telegram:1", "glasses:nolane", "glasses:Bad", "glasses:"):
        rig.start(chat)
        rig.end("FAILURE", chat)
    assert rig.wire.sent == []


@pytest.mark.parametrize("name", sorted(CALLBACKS))
@pytest.mark.parametrize(
    "kwargs",
    [
        {},
        {"args": 5, "result": object(), "reason": 7, "status_code": "x"},
        {"reason": "x" * 10**6, "args": {"k": "v" * 10**6}},
        {"error": None},
    ],
)
def test_every_callback_returns_none_for_any_kwargs(standin: ModuleType, name: str, kwargs: dict[str, Any]) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])
    assert CALLBACKS[name](**kwargs) is None
    rig.env.clear()
    assert CALLBACKS[name](**kwargs) is None


def test_the_hooks_are_the_eight_named_ones(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    assert set(CALLBACKS) == {*HOOKS[:1], *HOOKS[1:], "api_request_error", "post_api_request"}


def test_with_no_bound_hub_every_callback_is_a_no_op(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")], bind=False)
    assert all(CALLBACKS[n](args={}) is None for n in CALLBACKS) and rig.wire.sent == []


def test_a_raising_hub_a_closed_loop_and_no_hub_return_none_fast_and_log_only_the_class(
    standin: ModuleType,  # noqa: F811 - fixture by name
    caplog: pytest.LogCaptureFixture,
) -> None:
    caplog.set_level(logging.DEBUG)
    rig = build_rig(standin, [device("d1", "assistant")])
    secret = "boom-secret-text"

    def raising(*_a: object) -> None:
        raise ValueError(secret)

    cast(Any, rig.hub).offer = raising
    for case in ("raising", "closed", "none"):
        if case == "closed":
            rig.loop.closed = True
        if case == "none":
            status_wiring.unbind()
        caplog.clear()
        began = time.monotonic()
        results = [CALLBACKS[name](args={"x": secret}) for name in CALLBACKS]
        assert results == [None] * len(CALLBACKS) and time.monotonic() - began < 0.05 * len(CALLBACKS)
        assert len(caplog.records) <= len(CALLBACKS) and secret not in caplog.text


def test_a_loop_that_raises_on_hop_never_reaches_the_hook_caller(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])

    def boom(*_a: object) -> None:
        raise OSError("x")

    cast(Any, rig.loop).call_soon_threadsafe = boom
    assert [CALLBACKS[n]() for n in CALLBACKS] == [None] * len(CALLBACKS)


def test_a_hub_that_raises_inside_the_adapter_turn_hooks_does_not_break_the_adapter(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant")])

    def boom(*_a: object) -> None:
        raise RuntimeError("x")

    cast(Any, rig.hub).turn_start = cast(Any, rig.hub).turn_end = boom
    rig.start()
    rig.end("FAILURE")
