# SPDX-License-Identifier: Apache-2.0
"""The mint policy's T1.165b checks over a fake port: the check order, not_configured, the reserved daily cap (given
back on a refusal), a distinct ``Revoked`` outcome and the session ids it refuses before any spend."""

from __future__ import annotations

import asyncio

import pytest

from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt.minter import METERED_KEY_S, Minted, Minter, MintPolicy, Revoked

DEV = "dev-a"
KEY = "canary" + "-temp-key-" + "5e1d0c2b3a49f876"


def ulid(n: int) -> str:
    return f"01HZY3K8M9N0P1Q2R3S4T5V{n:03d}"


class Port:
    def __init__(self, *answers: Grant | Refusal) -> None:
        self.answers: list[Grant | Refusal] = list(answers) or [Grant(KEY, "2026-11-04T12:00:57Z", 57)]
        self.requests: list[MintRequest] = []

    async def mint(self, request: MintRequest) -> Grant | Refusal:
        self.requests.append(request)
        await asyncio.sleep(0)
        return self.answers.pop(0) if len(self.answers) > 1 else self.answers[0]


def make(port: Port, revoked: set[str] | None = None, **policy: object) -> Minter:
    gone = revoked if revoked is not None else set()
    return Minter(port, gone.__contains__, MintPolicy(**policy), lambda: 1_800_000_000.0)  # type: ignore[arg-type]


def mint(minter: Minter, n: int = 1, follow_up: bool = False) -> Minted | Refusal | Revoked:
    return asyncio.run(minter.mint(DEV, ulid(n), follow_up))


def test_not_configured_refuses_without_a_port_call():
    port = Port()
    minter = make(port, configured=False)
    assert mint(minter) == Refusal("not_configured")
    assert port.requests == [] and minter.used_seconds(DEV) == 0


def test_a_repeated_session_id_is_session_used_before_not_configured():
    port = Port(Refusal("provider_error"))
    minter = make(port)
    assert mint(minter) == Refusal("provider_error")
    minter._policy = MintPolicy(configured=False)
    assert mint(minter) == Refusal("session_used")  # not not_configured: the repeat check comes first
    assert mint(minter, 2) == Refusal("not_configured")
    assert len(port.requests) == 1


@pytest.mark.parametrize("reason", ["provider_error", "rate_limited"])
def test_an_adapter_refusal_is_passed_on_and_the_daily_cap_is_not_charged(reason):
    port = Port(Refusal(reason))  # type: ignore[arg-type]
    minter = make(port, daily_seconds=METERED_KEY_S)
    assert mint(minter) == Refusal(reason)  # type: ignore[arg-type]
    assert minter.used_seconds(DEV) == 0
    port.answers = [Grant(KEY, "2026-11-04T12:00:57Z", 57)]
    assert isinstance(mint(minter, 2), Minted)  # the whole cap is still there


def test_a_revoked_device_is_a_distinct_outcome_never_a_refusal_reason():
    revoked = {DEV}
    port = Port()
    assert isinstance(mint(make(port, revoked)), Revoked)
    assert port.requests == []


def test_a_revoke_between_two_sessions_refuses_the_second():
    revoked: set[str] = set()
    port = Port()
    minter = make(port, revoked)
    assert isinstance(mint(minter, 1), Minted)
    revoked.add(DEV)
    assert isinstance(mint(minter, 2), Revoked)
    assert len(port.requests) == 1


def test_revoked_while_the_port_ran_drops_the_grant_and_gives_the_cap_back():
    revoked: set[str] = set()
    port = Port()
    minter = make(port, revoked)

    async def revoke_midway(request: MintRequest) -> Grant | Refusal:
        revoked.add(DEV)
        return Grant(KEY, "2026-11-04T12:00:57Z", 57)

    port.mint = revoke_midway  # type: ignore[method-assign]
    result = mint(minter)
    assert isinstance(result, Revoked) and KEY not in repr(result)
    assert minter.used_seconds(DEV) == 0


def test_the_cap_is_reserved_while_the_port_runs():
    port = Port()
    minter = make(port, daily_seconds=METERED_KEY_S)
    seen: list[int] = []

    async def look(request: MintRequest) -> Grant | Refusal:
        seen.append(minter.used_seconds(DEV))
        return Grant(KEY, "2026-11-04T12:00:57Z", 57)

    port.mint = look  # type: ignore[method-assign]
    assert isinstance(mint(minter), Minted)
    assert seen == [METERED_KEY_S] and minter.used_seconds(DEV) == METERED_KEY_S


def test_concurrent_mints_of_one_device_never_pass_the_daily_cap():
    port = Port()
    minter = make(port, daily_seconds=2 * METERED_KEY_S)

    async def go() -> list[Minted | Refusal | Revoked]:
        return list(await asyncio.gather(*(minter.mint(DEV, ulid(n), False) for n in range(1, 6))))

    results = asyncio.run(go())
    assert sum(isinstance(r, Minted) for r in results) == 2
    assert results.count(Refusal("cap_reached")) == 3
    assert minter.used_seconds(DEV) == 2 * METERED_KEY_S and len(port.requests) == 2


def test_a_refund_after_midnight_does_not_touch_the_new_day():
    now = [86_400.0 * 20_000 - 1]
    port = Port(Refusal("provider_error"))
    minter = Minter(port, lambda _d: False, MintPolicy(), lambda: now[0])

    async def tick(request: MintRequest) -> Grant | Refusal:
        now[0] += 2  # the port answered after midnight UTC
        return Refusal("provider_error")

    port.mint = tick  # type: ignore[method-assign]
    assert mint(minter) == Refusal("provider_error")
    assert minter.used_seconds(DEV) == 0  # never negative


@pytest.mark.parametrize("session_id", ["", "not-a-ulid", ulid(1).lower(), "8" + ulid(1)[1:], ulid(1) + "0"])
def test_a_malformed_session_id_spends_nothing_and_burns_nothing(session_id):
    port = Port()
    minter = make(port)
    assert asyncio.run(minter.mint(DEV, session_id, False)) == Refusal("provider_error")
    assert port.requests == [] and minter.used_seconds(DEV) == 0
