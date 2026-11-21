# SPDX-License-Identifier: Apache-2.0
"""The 1 s ``devices.json`` backstop (T1.63a; ``revoked_ids.RevokedIds`` is its stat cache and poll, T1.248): a
tombstone the signer writes by atomic replace, with the admin socket down, cuts an idle open session ``4403`` within
1 s through ``revoke_now`` (one audit entry, reason ``registry``). SAT-SC-07 "≤1 s through the backstop"."""

from __future__ import annotations

import asyncio
import time

import aiohttp
from revoke_helpers import connect, rig, served, until_close

from glasses import revoked_ids
from glasses.revoked_ids import RevokedIds


def test_a_signer_tombstone_cuts_an_idle_session_4403_within_one_second_through_revoke_now(tmp_path):
    r = rig(tmp_path)
    device = r.w.device.device_id
    ids = RevokedIds(r.w.registry._file, r.w.registry.list, r.revoker.is_revoked)

    async def main() -> tuple[int | None, float]:
        await ids.load()
        async with served(r, is_revoked=ids.is_revoked) as port, aiohttp.ClientSession() as session:
            ids.bind(r.revoker.backstop_close, lambda _id: None)
            try:
                ws = await connect(r, port, session)
                await asyncio.sleep(0.6)  # the poll is mid-interval; the session is idle from here on
                r.w.registry.revoke(device)  # the signer's revoke: devices.json replaced by an atomic rename
                changed = time.monotonic()
                _types, code = await until_close(ws)
                elapsed = time.monotonic() - changed
                while ids._cuts:  # revoke_now's hooks and audit run after the close
                    await asyncio.sleep(0.01)
                return code, elapsed
            finally:
                ids.close()

    code, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 4403 and elapsed < 1.0
    assert r.audits == [(device, "registry", {"sessions_closed": 1})]
    assert revoked_ids.POLL_S <= 1.0  # the backstop's interval is the 1 s bound or tighter
