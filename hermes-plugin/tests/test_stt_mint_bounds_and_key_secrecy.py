# SPDX-License-Identifier: Apache-2.0
"""Mint adapter bounds (TTL 60, stream cap 18000 = the provider maximum), limiter window edges, and the key never
leaving the Grant."""

from __future__ import annotations

import dataclasses
import logging
import pprint

import pytest
from fakes.fake_soniox_auth import SENTINEL_KEY
from stt_mint_helpers import make_rig, mint, minter_for

from glasses.stt import Grant, Refusal
from glasses.stt.mint_limiter import HOUR_S, MINUTE_S, MintLimiter
from glasses.stt.minter import Minted


@pytest.fixture(autouse=True)
def _all_levels(caplog):
    caplog.set_level(logging.DEBUG)


@pytest.mark.parametrize(("ttl", "cap"), [(60, 18000), (60, 1)])
def test_the_upper_ttl_bound_and_both_cap_bounds_are_accepted_and_reach_the_request(tmp_path, ttl, cap):
    rig = make_rig(tmp_path, "201")
    assert isinstance(mint(minter_for(rig), ttl_s=ttl, cap_s=cap), Grant)
    sent = rig.requests(0)[0]
    assert (sent["body"]["expires_in_seconds"], sent["body"]["max_session_duration_seconds"]) == (ttl, cap)


def test_the_lower_ttl_bound_is_sent_as_is(tmp_path):
    rig = make_rig(tmp_path, "201")
    mint(minter_for(rig), ttl_s=1, cap_s=1)  # the fake answers with a 60 s expiry, so the grant itself is refused
    assert rig.spawns() != []
    assert rig.requests(0)[0]["body"]["expires_in_seconds"] == 1


@pytest.mark.parametrize(("ttl", "cap"), [(61, 35), (0, 35), (-1, 35), (60, 18001), (60, 0), (3600, 45), (60, 10**9)])
def test_a_value_past_either_bound_spends_no_limiter_slot_and_starts_no_child(tmp_path, ttl, cap):
    rig = make_rig(tmp_path, "201")
    limiter = MintLimiter(per_minute=5, per_hour=30, clock=lambda: 1000.0)
    minter = minter_for(rig, limiter)
    for _ in range(12):  # more than a minute's worth of slots
        assert mint(minter, ttl_s=ttl, cap_s=cap) == Refusal("provider_error")
    assert rig.spawns() == []
    assert isinstance(mint(minter), Grant)  # every slot is still free


def test_the_minute_window_frees_a_slot_at_exactly_60_seconds():
    clock = [1000.0]
    limiter = MintLimiter(per_minute=5, per_hour=30, clock=lambda: clock[0])
    assert [limiter.try_acquire() for _ in range(5)] == [True] * 5
    clock[0] += MINUTE_S - 0.001
    assert limiter.try_acquire() is False
    clock[0] += 0.001
    assert [limiter.try_acquire() for _ in range(6)] == [True] * 5 + [False]  # all five aged out together


def test_the_hour_window_holds_30_across_many_minutes_and_frees_at_exactly_3600():
    clock = [0.0]
    limiter = MintLimiter(per_minute=5, per_hour=30, clock=lambda: clock[0])
    for _ in range(6):  # 5 per minute for 6 minutes = 30
        assert [limiter.try_acquire() for _ in range(5)] == [True] * 5
        clock[0] += MINUTE_S
    assert limiter.try_acquire() is False  # the 31st inside the hour
    clock[0] = HOUR_S - 0.001
    assert limiter.try_acquire() is False
    clock[0] = HOUR_S  # the first batch (t=0) ages out: 5 slots, but the minute window allows 5
    assert [limiter.try_acquire() for _ in range(6)] == [True] * 5 + [False]


def test_a_backwards_clock_step_does_not_free_slots_early():
    clock = [5000.0]
    limiter = MintLimiter(per_minute=5, per_hour=30, clock=lambda: clock[0])
    assert [limiter.try_acquire() for _ in range(5)] == [True] * 5
    clock[0] = 4000.0
    assert limiter.try_acquire() is False


def _grant() -> Grant:
    return Grant(SENTINEL_KEY, "2026-11-03T12:00:00Z", 60)


def test_the_key_is_in_no_text_form_of_a_grant_or_a_minted():
    grant, minted = _grant(), Minted(_grant(), 35)
    forms = [
        repr(grant),
        str(grant),
        f"{grant}",
        f"{grant!r}",
        "%s %r" % (grant, grant),  # noqa: UP031 - the %-forms are what a log call uses
        format(grant, ""),
        pprint.pformat(grant),
        repr(minted),
        str(minted),
        pprint.pformat(minted),
        repr([grant, minted]),
        repr({"g": grant}),
        repr(dataclasses.replace(grant, expires_in_s=5)),
    ]
    assert all(SENTINEL_KEY not in text for text in forms)
    assert all("expires_at" in text for text in forms[:2])  # the safe fields stay visible


def test_the_key_is_not_in_a_failure_to_unpack_or_compare_a_grant():
    grant = _grant()
    with pytest.raises(dataclasses.FrozenInstanceError) as excinfo:
        grant.api_key = "x"  # type: ignore[misc]
    assert SENTINEL_KEY not in str(excinfo.value)
    with pytest.raises(TypeError) as excinfo2:
        _ = grant < grant  # type: ignore[operator]
    assert SENTINEL_KEY not in str(excinfo2.value)


@pytest.mark.parametrize("scenario", ["201-past", "201-space", "201-big", "201-garbage", "500", "401", "neterr"])
def test_a_failed_mint_leaks_the_key_into_no_exception_log_or_refusal(tmp_path, caplog, capfd, scenario):
    rig = make_rig(tmp_path, scenario)
    try:
        result = mint(minter_for(rig))
    except Exception as exc:
        assert SENTINEL_KEY not in repr(exc) + str(exc)
        raise
    assert result == Refusal("provider_error")
    out, err = capfd.readouterr()
    assert SENTINEL_KEY not in caplog.text + out + err + repr(result)


def test_a_good_mint_logs_one_line_and_the_key_reaches_only_the_grant(tmp_path, caplog, capfd):
    rig = make_rig(tmp_path, "201")
    result = mint(minter_for(rig))
    assert isinstance(result, Grant) and result.api_key == SENTINEL_KEY
    out, err = capfd.readouterr()
    assert SENTINEL_KEY not in caplog.text + out + err
    assert [r.getMessage() for r in caplog.records if r.getMessage().startswith("minted")][0].startswith(
        "minted ok http=201 expires_in_s="
    )
