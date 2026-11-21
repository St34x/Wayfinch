# SPDX-License-Identifier: Apache-2.0
"""Minter edges: concurrent mints, session id replay across devices, revoked-device ordering, odd session ids."""

from __future__ import annotations

import asyncio
import logging

import pytest

from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt.minter import Minted, Minter, MintPolicy, Revoked

DEV, OTHER = "dev-a", "dev-b"
KEY = "canary" + "-temp-key-" + "0123456789abcdef"
ULID = "01HZY3K8M9N0P1Q2R3S4T5V6W7"


def ulid(n: int) -> str:
    return f"01HZY3K8M9N0P1Q2R3S4T5V{n:03d}"[:26]


class SlowPort:
    """A port that yields to the loop before answering, like the real child does."""

    def __init__(self, answer: Grant | Refusal | None = None) -> None:
        self.requests: list[MintRequest] = []
        self.answer = answer or Grant(KEY, "2026-11-03T12:00:00Z", 60)

    async def mint(self, request: MintRequest) -> Grant | Refusal:
        self.requests.append(request)
        await asyncio.sleep(0.01)
        return self.answer


class Rig:
    def __init__(self, daily_seconds: int = 3600) -> None:
        self.now = 1_800_000_000.0
        self.revoked: set[str] = set()
        self.port = SlowPort()
        policy = MintPolicy(daily_seconds=daily_seconds)
        self.minter = Minter(self.port, self.revoked.__contains__, policy, lambda: self.now)

    def run(self, *calls: tuple[str, str]) -> list[Minted | Refusal | Revoked]:
        async def go() -> list[Minted | Refusal | Revoked]:
            return list(await asyncio.gather(*(self.minter.mint(d, s, False) for d, s in calls)))

        return asyncio.run(go())


def test_concurrent_repeats_of_one_session_id_mint_exactly_once():
    rig = Rig()
    results = rig.run(*[(DEV, ULID)] * 4)
    assert sum(isinstance(r, Minted) for r in results) == 1
    assert [r for r in results if isinstance(r, Refusal)] == [Refusal("session_used")] * 3
    assert len(rig.port.requests) == 1


def test_concurrent_mints_of_different_devices_do_not_share_a_daily_ledger():
    rig = Rig(daily_seconds=35)
    results = rig.run((DEV, ulid(1)), (OTHER, ulid(2)))
    assert all(isinstance(r, Minted) for r in results)
    assert (rig.minter.used_seconds(DEV), rig.minter.used_seconds(OTHER)) == (35, 35)


def test_concurrent_mints_of_one_device_stay_under_the_daily_cap():
    rig = Rig(daily_seconds=70)  # room for two 35 s sessions
    results = rig.run(*[(DEV, ulid(n)) for n in range(1, 5)])
    assert sum(isinstance(r, Minted) for r in results) <= 2
    assert rig.minter.used_seconds(DEV) <= 70


def test_sequential_mints_stop_exactly_at_the_daily_cap():
    rig = Rig(daily_seconds=70)
    results = [rig.run((DEV, ulid(n)))[0] for n in range(1, 5)]
    assert [type(r) for r in results] == [Minted, Minted, Refusal, Refusal]
    assert results[2] == Refusal("cap_reached")
    assert rig.minter.used_seconds(DEV) == 70
    assert len(rig.port.requests) == 2


def test_a_session_id_used_by_one_device_is_used_for_every_device():
    rig = Rig()
    first, second = rig.run((DEV, ULID))[0], rig.run((OTHER, ULID))[0]
    assert isinstance(first, Minted)
    assert second == Refusal("session_used")
    assert len(rig.port.requests) == 1


def test_a_replay_after_a_provider_failure_is_session_used_not_a_second_try():
    rig = Rig()
    rig.port.answer = Refusal("provider_error")
    assert rig.run((DEV, ULID))[0] == Refusal("provider_error")
    rig.port.answer = Grant(KEY, "2026-11-03T12:00:00Z", 60)
    assert rig.run((DEV, ULID))[0] == Refusal("session_used")
    assert len(rig.port.requests) == 1


def test_a_replay_after_the_daily_cap_refusal_is_session_used():
    rig = Rig(daily_seconds=60)  # an operator limit of one metered key (0 = no limit)
    assert isinstance(rig.run((DEV, ulid(7)))[0], Minted)  # spends the whole day
    assert rig.run((DEV, ULID))[0] == Refusal("cap_reached")
    rig.minter._policy = MintPolicy(daily_seconds=3600)  # the operator raises the cap
    assert rig.run((DEV, ULID))[0] == Refusal("session_used")
    assert len(rig.port.requests) == 1


def test_a_replay_on_the_next_utc_day_is_still_session_used():
    rig = Rig()
    assert isinstance(rig.run((DEV, ULID))[0], Minted)
    rig.now += 86_400
    assert rig.run((DEV, ULID))[0] == Refusal("session_used")


def test_a_revoked_device_gets_revoked_whatever_the_session_id_state():
    rig = Rig()
    assert isinstance(rig.run((OTHER, ULID))[0], Minted)  # the id is burned by another device
    rig.revoked.add(DEV)
    # a revoked device learns nothing about which ids exist: same answer for a burned and a fresh id
    assert rig.run((DEV, ULID))[0] == Revoked()
    assert rig.run((DEV, ulid(9)))[0] == Revoked()
    assert len(rig.port.requests) == 1


def test_a_revoked_device_spends_nothing_and_does_not_burn_the_session_id():
    rig = Rig()
    rig.revoked.add(DEV)
    assert rig.run((DEV, ULID))[0] == Revoked()
    assert rig.port.requests == [] and rig.minter.used_seconds(DEV) == 0
    rig.revoked.clear()
    assert isinstance(rig.run((DEV, ULID))[0], Minted)


def test_revocation_while_the_child_runs_drops_the_key_and_charges_nothing(caplog):
    caplog.set_level(logging.DEBUG)
    rig = Rig()
    port = rig.port

    async def revoke_midway(request: MintRequest) -> Grant | Refusal:
        rig.revoked.add(DEV)
        return await SlowPort.mint(port, request)

    rig.port.mint = revoke_midway  # type: ignore[method-assign]
    result = rig.run((DEV, ULID))[0]
    assert result == Revoked()
    assert rig.minter.used_seconds(DEV) == 0
    assert KEY not in caplog.text and KEY not in repr(result)
    rig.revoked.clear()
    assert rig.run((DEV, ULID))[0] == Refusal("session_used")  # the id stays spent: no second key for it


@pytest.mark.parametrize(
    "session_id", ["", "not-a-ulid", ULID.lower(), "81HZY3K8M9N0P1Q2R3S4T5V6W7", ULID + "X", "é" * 26]
)
def test_an_odd_session_id_never_yields_a_grant_through_the_real_adapter(session_id, tmp_path):
    from stt_mint_helpers import make_rig, minter_for

    rig = make_rig(tmp_path, "201")
    minter = Minter(minter_for(rig), lambda _d: False, MintPolicy(), lambda: 1_800_000_000.0)
    result = asyncio.run(minter.mint(DEV, session_id, False))
    assert result == Refusal("provider_error")
    assert minter.used_seconds(DEV) == 0


def test_a_malformed_session_id_starts_no_child(tmp_path):
    from stt_mint_helpers import make_rig, minter_for

    rig = make_rig(tmp_path, "201")
    minter = Minter(minter_for(rig), lambda _d: False, MintPolicy(), lambda: 1_800_000_000.0)
    asyncio.run(minter.mint(DEV, "not-a-ulid", False))
    assert rig.spawns() == []
