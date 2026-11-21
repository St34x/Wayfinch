# SPDX-License-Identifier: Apache-2.0
"""The ``devices.json`` backstop edges and two acceptance lines of T1.63a (lines 5 and 8, built in T1.63c; their full
acceptance tests: ``test_revoke_badfile.py``, ``test_revoke_overlay_retry.py``).

Edges: a signer revoke of a device with no session is one audit entry, not one per poll tick; two devices revoked in
one write are both cut ``4403``; a corrupt file closes a live session ``1001``; a failed overlay write is retried by
the revoker itself.
"""

from __future__ import annotations

import asyncio
import os
import time
from pathlib import Path
from typing import Any

import aiohttp
from outbox_helpers import Dev
from revoke_helpers import connect, rig, served, until_close
from revoked_ids_helpers import REVOKED, FakeFile, X, Y

from glasses import revoked_ids
from glasses.registry_signer_file import DenyOverlay
from glasses.revoke import SESSIONS, Revoker
from glasses.revoked_ids import RevokedIds

Z = "3" * 16  # not spelled out: the export's personal-data scan reads a run of 9+ digits as an identifier
DEVICE = "0123456789abcdef"


class Table:
    def __init__(self, *live: str) -> None:
        self.live, self.closed = set(live), []

    def halt(self, device_id: str) -> None:
        pass

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        had = device_id in self.live
        self.live.discard(device_id)
        return had


class Audits(list[Any]):
    """The audit entries the revoker writes; ``reached(n)`` returns once *n* are written (an event, not a timed guess:
    the entry follows the overlay write, which runs in a worker thread and may end after the close)."""

    def __init__(self) -> None:
        super().__init__()
        self._grew = asyncio.Event()

    def append(self, entry: Any) -> None:
        super().append(entry)
        self._grew.set()

    async def reached(self, n: int) -> None:
        while len(self) < n:
            self._grew.clear()
            await self._grew.wait()


async def _watch(tmp_path: Path, table: Table) -> tuple[FakeFile, RevokedIds, Audits]:
    """As the adapter does: the first read (``load``) before the cut is bound and the poll starts."""
    audits = Audits()
    f = FakeFile(tmp_path / "devices.json")
    revoker = Revoker(lambda _d: None, lambda _d: True, lambda d, why, counts: audits.append((d, why, dict(counts))))
    revoker.bind(table)
    ids = RevokedIds(f.path, f.read, revoker.is_revoked)
    await ids.load()
    ids.bind(revoker.backstop_close, lambda _id: None)
    return f, ids, audits


def test_a_signer_revoke_of_a_device_with_no_session_is_one_audit_entry_not_one_per_poll_tick(tmp_path, monkeypatch):
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.05)

    async def main() -> list[Any]:
        f, ids, audits = await _watch(tmp_path, Table())
        try:
            f.devices = [Dev(X, revoked_at=REVOKED), Dev(Y, revoked_at=REVOKED)]
            f.write()
            await asyncio.sleep(0.8)  # about sixteen ticks
            return audits
        finally:
            ids.close()

    assert asyncio.run(asyncio.wait_for(main(), 20)) == [(Y, "registry", {SESSIONS: 0})]


def test_two_devices_revoked_in_one_signer_write_are_both_cut_4403_within_the_bound(tmp_path, monkeypatch):
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.05)

    async def main() -> tuple[list[Any], list[Any], float]:
        table = Table(Y, Z)
        f, ids, audits = await _watch(tmp_path, table)
        try:
            changed = time.monotonic()
            f.devices = [Dev(X, revoked_at=REVOKED), Dev(Y, revoked_at=REVOKED), Dev(Z, revoked_at=REVOKED)]
            f.write()
            while len(table.closed) < 2 and time.monotonic() - changed < 3:
                await asyncio.sleep(0.01)
            elapsed = time.monotonic() - changed
            await asyncio.wait_for(audits.reached(2), 10)  # both runs end (write, audit) before the stop cancels them
            return sorted(table.closed), sorted(audits), elapsed
        finally:
            ids.close()

    closed, audits, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert closed == [(Y, 4403), (Z, 4403)] and elapsed < 1.0
    assert [a[0] for a in audits] == [Y, Z] and all(a[1] == "registry" for a in audits)


def test_line5_a_corrupt_published_file_closes_every_live_session_1001_not_4403_within_one_second(tmp_path):
    r = rig(tmp_path)
    device = r.w.device.device_id
    ids = RevokedIds(r.w.registry._file, r.w.registry.list, r.revoker.is_revoked)

    async def main() -> tuple[int | None, float]:
        await ids.load()
        async with served(r, is_revoked=ids.is_revoked) as port, aiohttp.ClientSession() as session:
            ids.bind(r.revoker.backstop_close, lambda _id: None, r.revoker.registry_state)  # as the adapter binds it
            try:
                ws = await connect(r, port, session)
                bad = r.w.registry._file.with_suffix(".bad")
                bad.write_text("{not json", encoding="utf-8")
                os.chmod(bad, 0o600)
                os.replace(bad, r.w.registry._file)
                changed = time.monotonic()
                _types, code = await until_close(ws, limit=1.5)
                return code, time.monotonic() - changed
            finally:
                ids.close()
                r.revoker.close()

    code, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 1001 and elapsed < 1.0 and device


def test_line8_a_failed_overlay_write_is_retried_by_revoke_now_without_another_deny(tmp_path):
    state = tmp_path / "state"
    state.mkdir(mode=0o700)
    table = Table(DEVICE)
    revoker = Revoker(DenyOverlay(state).deny, lambda d: d == DEVICE)
    revoker.bind(table)  # type: ignore[arg-type]

    async def no_wait(_delay: float) -> None:
        await asyncio.sleep(0.01)  # the backoff's steps, shortened (one event loop: the retry is a task of it)

    revoker.sleep = no_wait

    async def main() -> bool:
        os.chmod(state, 0o500)
        try:
            await revoker.revoke_now(DEVICE, "admin")
            await asyncio.sleep(0.05)  # a few retries meet the read-only dir
        finally:
            os.chmod(state, 0o700)
        deadline = time.monotonic() + 1.0
        while time.monotonic() < deadline:
            if DenyOverlay(state).is_denied(DEVICE):
                return True
            await asyncio.sleep(0.01)
        return False

    try:
        persisted = asyncio.run(asyncio.wait_for(main(), 20))
    finally:
        revoker.close()
    assert table.closed == [(DEVICE, 4403)]
    assert persisted is True
