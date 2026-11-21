# SPDX-License-Identifier: Apache-2.0
"""The ``agent.status`` per-chat limit at its edges: the 350 ms boundary, bursts over several chats, newest wins.

One frame per 350 ms per chat; a state offered inside the gap waits in one slot per chat and a newer one replaces it;
chats never delay each other; a stale pending state is never sent after a newer one went out.
"""

from __future__ import annotations

from typing import cast

import pytest

from glasses.agent_status import MIN_GAP_S, STATES, State, Status, StatusLimiter

CHAT = "glasses:assistant"


class Clock:
    def __init__(self, now: float = 0.0) -> None:
        self.now = now

    def __call__(self) -> float:
        return self.now


def test_the_gap_is_350_ms() -> None:
    assert MIN_GAP_S == 0.35


def test_a_frame_exactly_350_ms_after_the_last_one_may_go() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    assert limiter.offer(Status(CHAT, "thinking")) is not None
    clock.now = 0.35
    assert limiter.offer(Status(CHAT, "tool")) == Status(CHAT, "tool")


def test_a_frame_349_ms_after_the_last_one_waits_and_351_ms_goes() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status(CHAT, "thinking"))
    clock.now = 0.349
    assert limiter.offer(Status(CHAT, "tool")) is None
    clock.now = 0.351
    assert limiter.offer(Status(CHAT, "streaming")) == Status(CHAT, "streaming")


def test_the_pending_state_is_released_by_due_at_350_ms_not_before() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status(CHAT, "thinking"))
    clock.now = 0.1
    limiter.offer(Status(CHAT, "tool"))
    clock.now = 0.349
    assert limiter.due() == []
    clock.now = 0.35
    assert limiter.due() == [Status(CHAT, "tool")]
    assert limiter.due() == []  # released once


def test_after_a_release_the_gap_counts_from_the_release() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status(CHAT, "thinking"))
    clock.now = 0.1
    limiter.offer(Status(CHAT, "tool"))
    clock.now = 0.5
    assert limiter.due() == [Status(CHAT, "tool")]
    clock.now = 0.8  # 300 ms after the release, 700 ms after the first frame
    assert limiter.offer(Status(CHAT, "idle")) is None


def test_a_burst_of_a_thousand_states_leaves_only_the_newest_pending() -> None:
    clock = Clock(10.0)
    limiter = StatusLimiter(clock)
    sent = [limiter.offer(Status(CHAT, cast(State, STATES[i % len(STATES)]))) for i in range(1000)]
    assert sent[0] == Status(CHAT, "thinking") and all(item is None for item in sent[1:])
    clock.now = 10.4
    assert limiter.due() == [Status(CHAT, cast(State, STATES[999 % len(STATES)]))]
    assert limiter.due() == []


def test_a_burst_over_several_chats_sends_one_each_and_keeps_the_newest_of_each() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    chats = [f"glasses:lane{i}" for i in range(5)]
    first = [limiter.offer(Status(chat, "thinking")) for chat in chats]
    assert first == [Status(chat, "thinking") for chat in chats]  # one chat never waits for another
    for chat in chats:
        limiter.offer(Status(chat, "tool"))
        limiter.offer(Status(chat, "idle"))
    clock.now = 0.4
    assert sorted(limiter.due(), key=lambda s: s.chat_id) == [Status(chat, "idle") for chat in chats]


def test_a_busy_chat_does_not_hold_back_another() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status("glasses:a", "thinking"))
    clock.now = 0.1
    assert limiter.offer(Status("glasses:a", "tool")) is None
    assert limiter.offer(Status("glasses:b", "thinking")) == Status("glasses:b", "thinking")


def test_a_state_offered_after_the_gap_goes_at_once_and_drops_the_stale_pending_one() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status(CHAT, "thinking"))
    clock.now = 0.1
    limiter.offer(Status(CHAT, "tool"))
    clock.now = 0.4
    assert limiter.offer(Status(CHAT, "idle")) == Status(CHAT, "idle")
    clock.now = 1.0
    assert limiter.due() == []  # the older "tool" never follows the newer "idle"


def test_the_step_travels_with_its_status_and_the_newest_step_wins() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status(CHAT, "tool", (1, 3)))
    clock.now = 0.1
    limiter.offer(Status(CHAT, "tool", (2, 3)))
    limiter.offer(Status(CHAT, "tool", (3, 3)))
    clock.now = 0.35
    assert limiter.due() == [Status(CHAT, "tool", (3, 3))]


def test_the_snapshot_holds_the_newest_state_even_while_it_waits() -> None:
    clock = Clock(0.0)
    limiter = StatusLimiter(clock)
    limiter.offer(Status(CHAT, "thinking"))
    clock.now = 0.1
    limiter.offer(Status(CHAT, "approval"))
    assert limiter.snapshot(["assistant", "work"]) == [Status(CHAT, "approval"), Status("glasses:work", "idle")]


@pytest.mark.parametrize("lanes", [[], ["assistant", "assistant"]])
def test_the_snapshot_follows_the_lanes_it_is_given(lanes: list[str]) -> None:
    limiter = StatusLimiter(Clock())
    assert limiter.snapshot(lanes) == [Status(f"glasses:{lane}", "idle") for lane in lanes]
