# SPDX-License-Identifier: Apache-2.0
"""The mint limiter: 5 spawns per 60 s and 30 per 3600 s, before every spawn, a 401 retry included."""

from __future__ import annotations

import logging

from fakes.fake_soniox_auth import SENTINEL_KEY
from stt_mint_helpers import make_rig, mint, mint_lines, minter_for

from glasses.stt import Grant, Refusal
from glasses.stt.mint_limiter import HOUR_S, MINUTE_S, PER_HOUR, PER_MINUTE, MintLimiter


class Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


def test_limits_are_the_agreed_constants():
    assert (PER_MINUTE, MINUTE_S, PER_HOUR, HOUR_S) == (5, 60.0, 30, 3600.0)


def test_sixth_within_a_minute_is_refused_and_the_window_slides():
    clock = Clock()
    limiter = MintLimiter(clock, 5, 30)
    assert [limiter.try_acquire() for _ in range(5)] == [True] * 5
    clock.now += 59.9
    assert limiter.try_acquire() is False
    clock.now += 0.1
    assert limiter.try_acquire() is True


def test_thirty_first_within_an_hour_is_refused():
    clock = Clock()
    limiter = MintLimiter(clock, 5, 30)
    for _ in range(PER_HOUR):
        assert limiter.try_acquire() is True
        clock.now += 13.0  # 5 per 65 s: the minute window never fills
    assert limiter.try_acquire() is False
    clock.now = 1000.0 + HOUR_S
    assert limiter.try_acquire() is True


def test_a_refusal_is_not_counted():
    clock = Clock()
    limiter = MintLimiter(clock, 5, 30)
    for _ in range(5):
        limiter.try_acquire()
    for _ in range(10):
        assert limiter.try_acquire() is False
    clock.now += MINUTE_S
    assert [limiter.try_acquire() for _ in range(5)] == [True] * 5


def test_sixth_mint_within_a_minute_is_rate_limited_without_a_spawn(tmp_path, caplog):
    caplog.set_level(logging.INFO)
    rig = make_rig(tmp_path, "201")
    minter = minter_for(rig, MintLimiter(Clock(), 5, 30))
    results = [mint(minter) for _ in range(6)]
    assert all(isinstance(r, Grant) and r.api_key == SENTINEL_KEY for r in results[:5])
    assert results[5] == Refusal("rate_limited")
    assert len(rig.spawns()) == 5
    assert mint_lines(caplog)[-1] == "minted failed http=none reason=rate_limited"


def test_thirty_first_mint_within_an_hour_is_refused_without_a_spawn(tmp_path):
    clock = Clock()
    limiter = MintLimiter(clock, 5, 30)
    for _ in range(PER_HOUR):
        limiter.try_acquire()
        clock.now += 13.0
    rig = make_rig(tmp_path, "201")
    assert mint(minter_for(rig, limiter)) == Refusal("rate_limited")
    assert rig.spawns() == []


def test_a_401_retry_counts_as_a_spawn(tmp_path, caplog):
    caplog.set_level(logging.INFO)
    limiter = MintLimiter(Clock(), 5, 30)
    for _ in range(PER_MINUTE - 1):
        limiter.try_acquire()
    rig = make_rig(tmp_path, "401,201")
    assert mint(minter_for(rig, limiter)) == Refusal("rate_limited")
    assert len(rig.spawns()) == 1 and rig.sleeps == [3.0]
    assert mint_lines(caplog) == ["minted failed http=none reason=rate_limited"]
