# SPDX-License-Identifier: Apache-2.0
"""T1.63a line 2, the path the Developer's tests do not walk: a connection of the device that replaces an older one
(``admit`` waits for the old connection's close, up to 0.5 s) when the revoke lands in that wait. The new connection is
closed ``4403`` (the constant), nothing reaches it, no ``101`` is served afterwards, within the 1 s bound.
"""

from __future__ import annotations

import asyncio
import time
from typing import Any

import aiohttp
from revoke_helpers import rig, served, until_close, upgrade_status

from glasses.revoke import CLOSE_REVOKED


def test_a_connection_replacing_an_older_one_when_the_revoke_lands_is_closed_4403_within_the_bound(tmp_path):
    r = rig(tmp_path)
    device = r.w.device.device_id

    async def main() -> tuple[list[str], int | None, float, int]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            url = f"http://127.0.0.1:{port}/ws"
            first = await session.ws_connect(url, headers=r.w.headers())  # admitted; never reads: its close stalls
            await asyncio.sleep(0.2)
            second: Any = await session.ws_connect(url, headers=r.w.headers())  # upgraded; admit waits on the first
            started = time.monotonic()
            closing = asyncio.ensure_future(until_close(second, limit=3.0))  # the device reads while the cut runs
            await r.revoker.revoke_now(device, "admin")
            types, code = await closing
            elapsed = time.monotonic() - started
            status, _ctype, _body = await upgrade_status(r, port)
            await first.close()
            return types, code, elapsed, status

    types, code, elapsed, status = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == CLOSE_REVOKED == 4403 and types == [] and elapsed < 1.0
    assert status == 403  # and never a 101 after step 1
