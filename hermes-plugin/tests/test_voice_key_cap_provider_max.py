# SPDX-License-Identifier: Apache-2.0
"""The stream cap of a minted key is the provider's own maximum, not a cap of ours (T1.452, operator decision D5).

A turn of 20 minutes gets its keys back to back with no refusal and no gap; a daily limit the operator sets still
works (metered keys, then ``cap_reached``); the worker and the adapter accept the provider's maximum and nothing above.
"""

from __future__ import annotations

import asyncio

from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt import soniox_mint_worker as worker
from glasses.stt.minter import METERED_KEY_S, SESSION_CAP_S, Minted, Minter, MintPolicy

ULID_BASE = "01J" + "0" * 19
SONIOX_MAX_SESSION_S = 18_000  # Soniox API reference: max_session_duration_seconds 1-18000 (read 2026-11-02)
TWENTY_MIN_S = 20 * 60


class _Port:
    def __init__(self) -> None:
        self.requests: list[MintRequest] = []

    async def mint(self, request: MintRequest) -> Grant | Refusal:
        self.requests.append(request)
        return Grant("temp-key", "2026-11-14T12:00:00Z", 60)


class _Turn:
    """One device that keeps asking for the next key the moment the running one would end (the phone's renewal)."""

    def __init__(self, policy: MintPolicy) -> None:
        self.now = 1_800_000_000.0
        self.port = _Port()
        self.minter = Minter(self.port, lambda _d: False, policy, lambda: self.now)
        self.n = 0

    def key(self, follow_up: bool) -> Minted | object:
        self.n += 1
        return asyncio.run(self.minter.mint("dev-a", f"{ULID_BASE}{self.n:04d}", follow_up))

    def talk(self, seconds: int) -> tuple[int, list[object]]:
        """Covered seconds and every answer, renewing at each key's end until *seconds* are covered or refused."""
        covered, answers = 0, []
        while covered < seconds:
            got = self.key(follow_up=self.n > 0)
            answers.append(got)
            if not isinstance(got, Minted):
                break
            covered += got.session_cap_s
            self.now += got.session_cap_s
        return covered, answers


def test_the_key_cap_is_the_providers_maximum_whatever_follow_up_says() -> None:
    assert SESSION_CAP_S == SONIOX_MAX_SESSION_S == worker.MAX_SESSION_S
    turn = _Turn(MintPolicy())
    first, follow = turn.key(follow_up=False), turn.key(follow_up=True)
    assert isinstance(first, Minted) and isinstance(follow, Minted)
    assert first.session_cap_s == follow.session_cap_s == SONIOX_MAX_SESSION_S
    assert [r.session_cap_s for r in turn.port.requests] == [SONIOX_MAX_SESSION_S] * 2


def test_a_twenty_minute_turn_gets_its_keys_back_to_back_with_no_refusal_and_no_gap() -> None:
    turn = _Turn(MintPolicy())
    covered, answers = turn.talk(TWENTY_MIN_S)
    assert covered >= TWENTY_MIN_S and all(isinstance(a, Minted) for a in answers)


def test_with_an_operator_daily_limit_a_twenty_minute_turn_runs_on_metered_keys_with_no_gap() -> None:
    turn = _Turn(MintPolicy(daily_seconds=30 * 60))
    covered, answers = turn.talk(TWENTY_MIN_S)
    assert covered >= TWENTY_MIN_S and all(isinstance(a, Minted) for a in answers)
    assert {a.session_cap_s for a in answers if isinstance(a, Minted)} == {METERED_KEY_S}


def test_a_daily_limit_set_by_the_operator_still_ends_the_talk_at_the_limit_exactly() -> None:
    turn = _Turn(MintPolicy(daily_seconds=150))
    covered, answers = turn.talk(TWENTY_MIN_S)
    assert covered == 150  # 60 + 60 + 30: the last key is the rest of the day, never past it
    assert answers[-1] == Refusal("cap_reached") and turn.minter.used_seconds("dev-a") == 150


def test_the_worker_takes_the_providers_maximum_and_refuses_one_second_more() -> None:
    fields = {
        "expires_in_seconds": 60,
        "max_session_duration_seconds": SONIOX_MAX_SESSION_S,
        "client_reference_id": f"{ULID_BASE}0001",
        "key_env": "K",
        "region": "us",
    }
    assert worker.build_body(fields) is not None
    assert worker.build_body({**fields, "max_session_duration_seconds": SONIOX_MAX_SESSION_S + 1}) is None
