# SPDX-License-Identifier: Apache-2.0
"""Server-side mint policy in front of a ``MintPort`` (T1.165, review findings on T1.164): what the phone cannot set.

Checks, in this order, before any spawn: the device is not revoked (asked on EVERY mint, and again after the port
answered: a device revoked meanwhile gets ``Revoked`` and its key is dropped; revocation is never a ``refused`` reason,
the caller closes the device ``4403``); the ``sessionId`` is a ULID (else ``provider_error``, nothing spent or burnt);
the ``sessionId`` was never seen before (one ``voice.session`` and at most one key per ``sessionId``, refused or not;
a repeat, a new frame ``id`` included, is ``refused{session_used}``); streaming is configured (``voice.stream_stt``,
else ``not_configured``); the optional daily limit. The session cap of a key (Soniox ``max_session_duration_seconds``)
is the provider's own maximum, ``SESSION_CAP_S`` (T1.452, operator decision D5: no turn limit he did not ask for; the
former 35 s / 45 s caps were our choice), whatever the phone's ``followUp`` says; the phone renews keys inside one turn
anyway. Only when the operator sets a daily limit is a key's cap lowered to the seconds left of it. The daily limit
counts what the server MINTED (each grant charges its session cap in seconds, per device and UTC day), never the
phone's ``stt.audioMs``; the cap is reserved before the port call, so concurrent mints of one device cannot overshoot
it, and given back when the port refuses or the device was revoked meanwhile: only a grant is charged.

Pure: the clock is injected. The ``voice.session`` frame handling is ``glasses.voice_session``.
"""

from __future__ import annotations

import logging
import re
from collections import OrderedDict
from collections.abc import Callable
from dataclasses import dataclass, field

from . import Grant, MintPort, MintRequest, Refusal

logger = logging.getLogger(__name__)

# Soniox's maximum ``max_session_duration_seconds`` of a temporary key (its docs: 1-18000, i.e. 300 min, also its limit
# per stream); a provider limit, not ours. = ``soniox_mint_worker.MAX_SESSION_S``.
SESSION_CAP_S = 18_000
# Only while the operator has set a daily limit (``voice.stream_minutes_per_day`` > 0): each key is a slice of at most
# this many seconds, so a short turn is not charged the whole day; the phone renews keys, so a turn is not cut by it.
METERED_KEY_S = 60
SEEN_SESSIONS_MAX = 4096
DAY_S = 86_400
ULID_RE = re.compile(r"[0-7][0-9A-HJKMNP-TV-Z]{25}")  # = the protocol's $defs/ulid


@dataclass(frozen=True)
class MintPolicy:
    ttl_s: int = 60
    daily_seconds: int = 0  # voice.stream_minutes_per_day x 60; 0 = no daily limit (the default)
    configured: bool = True  # voice.stream_stt names a provider; False: every mint is ``not_configured``
    session_cap_s: int = SESSION_CAP_S  # the provider's maximum; never a setting of ours (D5)


@dataclass(frozen=True)
class Minted:
    grant: Grant = field(repr=False)
    session_cap_s: int


@dataclass(frozen=True)
class Revoked:
    """The device is revoked: no ``voice.token`` is sent; the caller closes the device ``4403``."""


@dataclass
class _Ledger:
    day: int = -1
    used_s: int = 0


class Minter:
    def __init__(
        self, port: MintPort, is_revoked: Callable[[str], bool], policy: MintPolicy, clock: Callable[[], float]
    ):
        self._port, self._is_revoked, self._policy, self._clock = port, is_revoked, policy, clock
        self._seen: OrderedDict[str, None] = OrderedDict()
        self._ledgers: dict[str, _Ledger] = {}

    def session_cap(self, device_id: str) -> int:
        """The provider's maximum; with an operator daily limit, a metered slice of at most what is left of it."""
        daily = self._policy.daily_seconds
        if daily <= 0:
            return self._policy.session_cap_s
        left = daily - self._ledger(device_id).used_s
        return max(0, min(self._policy.session_cap_s, METERED_KEY_S, left))

    async def mint(self, device_id: str, session_id: str, follow_up: bool) -> Minted | Refusal | Revoked:
        """One key; *follow_up* (the phone's claim) no longer changes the cap (D5), kept for the frame's shape."""
        refused = self._precheck(device_id, session_id)
        if refused is not None:
            return refused
        cap = self.session_cap(device_id)
        ledger = self._ledger(device_id)
        if self._policy.daily_seconds > 0 and (cap < 1 or ledger.used_s + cap > self._policy.daily_seconds):
            return _refuse("cap_reached", Refusal("cap_reached"))
        day, ledger.used_s = ledger.day, ledger.used_s + cap  # reserved before the await: no concurrent overshoot
        result = await self._port.mint(MintRequest(session_id, self._policy.ttl_s, cap))
        if isinstance(result, Grant) and not self._is_revoked(device_id):
            return Minted(result, cap)
        if self._ledger(device_id).day == day:  # given back on the day it was reserved only
            ledger.used_s -= cap
        if isinstance(result, Refusal):
            return result
        return _revoked()  # revoked while the child ran: the key is dropped, never sent

    def used_seconds(self, device_id: str) -> int:
        return self._ledger(device_id).used_s

    def _precheck(self, device_id: str, session_id: str) -> Refusal | Revoked | None:
        if self._is_revoked(device_id):
            return _revoked()
        if ULID_RE.fullmatch(session_id) is None:  # the schema pins it for a frame; a bad one spends nothing
            return _refuse("bad_session_id", Refusal("provider_error"))
        if not self._first_use(session_id):
            return _refuse("session_used", Refusal("session_used"))
        if not self._policy.configured:
            return _refuse("not_configured", Refusal("not_configured"))
        return None

    def _first_use(self, session_id: str) -> bool:
        if session_id in self._seen:
            return False
        self._seen[session_id] = None
        while len(self._seen) > SEEN_SESSIONS_MAX:
            self._seen.popitem(last=False)
        return True

    def _ledger(self, device_id: str) -> _Ledger:
        ledger = self._ledgers.setdefault(device_id, _Ledger())
        day = int(self._clock() // DAY_S)
        if ledger.day != day:
            ledger.day, ledger.used_s = day, 0
        return ledger


def _refuse(reason: str, refusal: Refusal) -> Refusal:
    logger.info("mint refused reason=%s", reason)
    return refusal


def _revoked() -> Revoked:
    logger.info("mint refused reason=revoked")
    return Revoked()
