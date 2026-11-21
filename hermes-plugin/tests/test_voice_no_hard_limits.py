# SPDX-License-Identifier: Apache-2.0
"""No hard limit on voice use or answer length by default; the optional limits are settings that work when set."""

from __future__ import annotations

import asyncio

import glasses.config as gcfg
from glasses import outbound
from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt.mint_limiter import MintLimiter
from glasses.stt.minter import Minted, Minter, MintPolicy

ULID_BASE = "01J" + "0" * 19


class _Port:
    async def mint(self, request: MintRequest) -> Grant | Refusal:
        return Grant("temp-key", "2026-11-14T12:00:00Z", 60)


def _mint_many(policy: MintPolicy, count: int) -> list[object]:
    minter = Minter(_Port(), lambda _d: False, policy, lambda: 1_800_000_000.0)

    async def run() -> list[object]:
        return [await minter.mint("dev-a", f"{ULID_BASE}{n:04d}", True) for n in range(count)]

    return asyncio.run(run())


def test_defaults_have_no_daily_voice_limit_and_no_answer_limit() -> None:
    cfg = gcfg.load({})
    assert cfg.voice_stream_minutes_per_day == 0 and cfg.answer_max_bytes == 0
    assert MintPolicy().daily_seconds == 0


def test_without_a_daily_limit_a_whole_day_of_renewed_keys_is_granted() -> None:
    # 2000 grants of 35-45 s = far more than the old 60 min/day default; every one is granted
    results = _mint_many(MintPolicy(daily_seconds=0), 2000)
    assert all(isinstance(r, Minted) for r in results)


def test_a_daily_limit_set_by_the_operator_is_enforced() -> None:
    results = _mint_many(MintPolicy(daily_seconds=60), 3)  # 35 s each: the second grant would pass 60 s
    assert isinstance(results[0], Minted)
    assert results[1] == Refusal("cap_reached") and results[2] == Refusal("cap_reached")


def test_the_daily_limit_setting_accepts_0_as_off_and_a_number_of_minutes() -> None:
    assert gcfg.load({"voice": {"stream_minutes_per_day": 0}}).voice_stream_minutes_per_day == 0
    assert gcfg.load({"voice": {"stream_minutes_per_day": 90}}).voice_stream_minutes_per_day == 90
    assert gcfg.check({"voice": {"stream_minutes_per_day": -1}}).config is None


def test_a_long_answer_goes_out_whole_in_parts_of_at_most_2048_bytes() -> None:
    text = "Ж" * 30_000  # 60 000 bytes
    parts = outbound.parts(text)
    assert "".join(parts) == text
    assert all(len(p.encode()) <= outbound.TEXT_BUDGET for p in parts) and len(parts) == 30


def test_an_answer_limit_set_by_the_operator_cuts_the_answer() -> None:
    parts = outbound.parts("x" * 5000, max_bytes=3000)
    assert len("".join(parts).encode()) == 3000 and "".join(parts).endswith(outbound.ELLIPSIS)
    assert gcfg.load({"answer_max_bytes": 3000}).answer_max_bytes == 3000
    assert gcfg.check({"answer_max_bytes": -1}).config is None


def test_a_20_minute_talk_within_one_hour_is_never_rate_limited_by_default() -> None:
    clock = [1000.0]
    limiter = MintLimiter(clock=lambda: clock[0])  # the defaults: no limit
    granted = 0
    for _ in range(40):  # 20 min of talk, one renewed key every 30 s
        granted += limiter.try_acquire()
        clock[0] += 30.0
    assert granted == 40


def test_a_mint_limit_set_by_the_operator_is_enforced() -> None:
    limiter = MintLimiter(clock=lambda: 1000.0, per_minute=0, per_hour=3)
    assert [limiter.try_acquire() for _ in range(4)] == [True, True, True, False]
    assert gcfg.load({"voice": {"mint": {"per_hour": 30}}}).voice_mint.per_hour == 30
    assert gcfg.load({}).voice_mint.per_hour == 0 and gcfg.load({}).voice_mint.per_minute == 0


def test_only_the_last_part_is_final() -> None:
    head, last = (outbound.msg_out(t, "glasses:assistant", None, (1, "id", "ts")) for t in ("a", "b"))
    frames = [outbound.as_delta(head), last]
    assert [(f["body"]["kind"], f["body"]["final"]) for f in frames] == [("delta", False), ("answer", True)]
