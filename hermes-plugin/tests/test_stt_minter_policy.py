# SPDX-License-Identifier: Apache-2.0
"""Server-side mint policy: revocation before every mint, one key per sessionId, server-chosen cap, minted-time cap."""

from __future__ import annotations

import asyncio
import logging

from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt import minter as minter_module
from glasses.stt.minter import METERED_KEY_S, SESSION_CAP_S, Minted, Minter, MintPolicy, Revoked

DEV, OTHER = "dev-a", "dev-b"
CANARY = "canary-temp-key-0123456789"


class FakePort:
    def __init__(self) -> None:
        self.requests: list[MintRequest] = []
        self.answer: Grant | Refusal = Grant("canary-temp-key-0123456789", "2026-11-02T12:00:00Z", 60)

    async def mint(self, request: MintRequest) -> Grant | Refusal:
        self.requests.append(request)
        return self.answer


class Rig:
    def __init__(self, daily_seconds: int = 0) -> None:
        self.now = 1_800_000_000.0
        self.revoked: set[str] = set()
        self.port = FakePort()
        self.minter = Minter(self.port, self.revoked.__contains__, MintPolicy(daily_seconds=daily_seconds), self.clock)
        self.n = 0

    def clock(self) -> float:
        return self.now

    def mint(
        self, device: str = DEV, follow_up: bool = False, session: str | None = None
    ) -> Minted | Refusal | Revoked:
        self.n += 1
        sid = session or f"01HZY3K8M9N0P1Q2R3S4T5V{self.n:03d}"
        return asyncio.run(self.minter.mint(device, sid, follow_up))


def test_every_key_gets_the_providers_maximum_and_the_ttl():
    rig = Rig()
    result = rig.mint()
    assert isinstance(result, Minted) and result.session_cap_s == SESSION_CAP_S == 18_000
    assert [(r.ttl_s, r.session_cap_s) for r in rig.port.requests] == [(60, 18_000)]
    assert "canary" not in repr(result)


def test_the_phones_follow_up_flag_does_not_change_the_cap():
    rig = Rig()
    first, follow = rig.mint(), rig.mint(follow_up=True)
    assert isinstance(first, Minted) and isinstance(follow, Minted)
    assert first.session_cap_s == follow.session_cap_s == SESSION_CAP_S


def test_with_a_daily_limit_each_key_is_a_metered_slice_of_what_is_left():
    rig = Rig(daily_seconds=150)
    caps = [rig.mint(follow_up=n > 0) for n in range(4)]
    assert [c.session_cap_s for c in caps[:3]] == [METERED_KEY_S, METERED_KEY_S, 30]  # type: ignore[union-attr]
    assert caps[3] == Refusal("cap_reached")
    assert isinstance(rig.mint(OTHER), Minted)  # per device


def test_one_session_id_gets_at_most_one_key():
    rig = Rig()
    sid = "01HZY3K8M9N0P1Q2R3S4T5V6W7"
    assert isinstance(rig.mint(session=sid), Minted)
    # a second voice.session with the same sessionId (the phone sent it under a new frame id) and another device's
    assert rig.mint(session=sid) == Refusal("session_used")
    assert rig.mint(OTHER, session=sid) == Refusal("session_used")
    assert len(rig.port.requests) == 1
    assert rig.minter.used_seconds(DEV) == SESSION_CAP_S  # the repeat is not charged


def test_a_refused_session_id_cannot_be_retried():
    rig = Rig()
    sid = "01HZY3K8M9N0P1Q2R3S4T5V6W8"
    rig.port.answer = Refusal("rate_limited")
    assert rig.mint(session=sid) == Refusal("rate_limited")
    rig.port.answer = Grant("canary-temp-key-0123456789", "2026-11-02T12:00:00Z", 60)
    assert rig.mint(session=sid) == Refusal("session_used")
    assert len(rig.port.requests) == 1


def test_seen_session_ids_stay_bounded(monkeypatch):
    monkeypatch.setattr(minter_module, "SEEN_SESSIONS_MAX", 3)
    rig = Rig()
    for _ in range(10):
        rig.mint()
    assert len(rig.minter._seen) == 3  # bounded memory: the oldest ids drop out first


def test_daily_cap_counts_minted_seconds_not_the_phones_audio_ms():
    rig = Rig(daily_seconds=100)
    assert isinstance(rig.mint(), Minted) and isinstance(rig.mint(), Minted)  # 60 + 40 s of minted cap
    assert rig.minter.used_seconds(DEV) == 100
    assert rig.mint() == Refusal("cap_reached")  # nothing left, whatever audio the phone reports
    assert len(rig.port.requests) == 2
    assert isinstance(rig.mint(OTHER), Minted)  # per device
    rig.now += 86_400
    assert isinstance(rig.mint(), Minted)  # a new UTC day


def test_a_refused_mint_is_not_charged():
    rig = Rig()
    rig.port.answer = Refusal("provider_error")
    rig.mint()
    assert rig.minter.used_seconds(DEV) == 0


def test_revoked_device_gets_no_spawn_and_a_revoke_between_sessions_refuses_the_second():
    rig = Rig()
    assert isinstance(rig.mint(), Minted)
    rig.revoked.add(DEV)
    assert rig.mint() == Revoked()
    assert len(rig.port.requests) == 1


def test_revoked_while_minting_drops_the_key():
    rig = Rig()

    async def revoke_during(request: MintRequest) -> Grant | Refusal:
        rig.revoked.add(DEV)
        return Grant("canary-temp-key-0123456789", "2026-11-02T12:00:00Z", 60)

    rig.port.mint = revoke_during  # type: ignore[method-assign]
    assert rig.mint() == Revoked()
    assert rig.minter.used_seconds(DEV) == 0


def test_the_token_never_reaches_a_log_line_or_a_repr_on_any_minter_path(caplog):
    caplog.set_level(logging.DEBUG)
    rig = Rig(daily_seconds=70)
    sid = "01HZY3K8M9N0P1Q2R3S4T5V6W9"
    results: list[object] = [rig.mint(session=sid), rig.mint(session=sid), rig.mint(), rig.mint()]  # ok, used, ok, cap
    rig.revoked.add(DEV)
    results.append(rig.mint())
    rig.revoked.discard(DEV)
    rig.n += 100

    async def revoke_during(request: MintRequest) -> Grant | Refusal:
        rig.revoked.add(OTHER)
        return Grant(CANARY, "2026-11-02T12:00:00Z", 60)

    rig.port.mint = revoke_during  # type: ignore[method-assign]
    results.append(rig.mint(OTHER))
    assert [type(r).__name__ for r in results] == ["Minted", "Refusal", "Minted", "Refusal", "Revoked", "Revoked"]
    assert isinstance(results[0], Minted) and results[0].grant.api_key == CANARY
    seen = caplog.text + "".join(repr(r) + str(r) for r in results)
    seen += "".join(str(rec.args) + str(rec.exc_text) for rec in caplog.records)
    assert CANARY not in seen and "canary" not in seen
    assert "mint refused reason=session_used" in caplog.text
