# SPDX-License-Identifier: Apache-2.0
"""The revocation cut (T1.63a) on the aiohttp test server with a fake device: ``revoke_now`` closes ``4403``
within 1 s (``time.monotonic``), no frame of any type after the close (a 100-frame burst queued at revoke time
included), frames sent after the revoke are never handled, a reconnect is ``403 device_revoked`` at the upgrade, the
flip comes before the close, the overlay write is off the loop, and a connection admitted after the close is cut."""

from __future__ import annotations

import asyncio
import json
import threading
import time
from typing import Any

import aiohttp
from revoke_helpers import connect, rig, served, until_close, upgrade_status
from server_auth_helpers import creds, upgrade_headers
from server_helpers import PING
from server_raw_ws import RawWs

from glasses.revoke import CLOSE_REVOKED
from glasses.server import CONNECTIONS

MARKER = '{"error":"device_revoked"}'


def _run(main: Any) -> Any:
    return asyncio.run(asyncio.wait_for(main, 20))


def test_revoke_now_closes_4403_within_one_second_with_one_audit_entry(tmp_path):
    r = rig(tmp_path)
    device = r.w.device.device_id

    async def main() -> tuple[dict[str, int], list[str], int | None, float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            started = time.monotonic()
            counts = await r.revoker.revoke_now(device, "admin")
            types, code = await until_close(ws)
            return counts, types, code, time.monotonic() - started

    counts, types, code, elapsed = _run(main())
    assert code == CLOSE_REVOKED == 4403 and types == [] and elapsed < 1.0
    assert counts == {"sessions_closed": 1}
    assert r.denied == [device] and r.audits == [(device, "admin", {"sessions_closed": 1})]
    assert r.revoker.is_revoked(device) is True


def test_a_100_frame_burst_queued_at_revoke_time_never_reaches_the_device(tmp_path):
    r = rig(tmp_path, deny=lambda _id: time.sleep(0.05))  # the overlay write's thread hop: the writer gets turns
    device = r.w.device.device_id

    async def main() -> tuple[list[str], int | None, bool]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            assert r.app is not None
            table = r.app[CONNECTIONS]
            closing = asyncio.ensure_future(until_close(ws))  # the device reads (first turn: after the flip)
            assert all(table.send(device, json.dumps(PING)) for _ in range(100))  # queued, the writer not yet run
            await r.revoker.revoke_now(device, "admin")  # no turn of the loop between the burst and the revoke
            types, code = await closing
            return types, code, table.send(device, json.dumps(PING))

    types, code, sent_after = _run(main())
    assert types == [] and code == 4403
    assert sent_after is False  # nothing is pushed to a revoked device


def test_frames_the_device_sends_after_the_revoke_are_never_handled(tmp_path):
    r = rig(tmp_path)
    device = r.w.device.device_id

    async def main() -> tuple[list[str], int | None, int]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            handled = len(r.w.frames)
            r.revoker.flip(device)  # step 1 only: the session is still open, its frames must not be handled
            for _ in range(5):
                await ws.send_str(json.dumps(PING))
            types, code = await until_close(ws, 1.5)
            return types, code, len(r.w.frames) - handled

    types, code, handled_after = _run(main())
    assert handled_after == 0 and "pong" not in types and code == 4403


def test_a_reconnect_after_the_revoke_is_403_with_the_marker_at_the_upgrade(tmp_path):
    r = rig(tmp_path)
    device = r.w.device.device_id

    async def main() -> list[tuple[int, str, str]]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            await r.revoker.revoke_now(device, "admin")
            await until_close(ws)
            old = await upgrade_status(r, port)
            any_token = await upgrade_status(r, port, {**upgrade_headers(), **creds("x" * 43)})
            return [old, any_token]

    old, any_token = _run(main())
    assert old == (403, "application/json", MARKER)
    assert any_token[0] in (401, 403)  # a wrong token is never a 101; the marker is for a revoked device only
    assert old[0] != 101


def test_the_flip_comes_before_the_close_a_connect_during_a_stalled_close_is_403(tmp_path):
    """Acceptance line 1: steps 1 and 2 swapped fails this."""
    r = rig(tmp_path)
    device = r.w.device.device_id
    entered, release = asyncio.Event(), asyncio.Event()

    async def main() -> tuple[int, str, str]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            assert r.app is not None
            real = r.app[CONNECTIONS].close_device

            async def stalled(device_id: str, code: int) -> bool:
                entered.set()
                await release.wait()
                return await real(device_id, code)

            r.revoker.bind(r.app[CONNECTIONS], close=stalled)
            ws = await connect(r, port, session)
            revoking = asyncio.ensure_future(r.revoker.revoke_now(device, "admin"))
            await asyncio.wait_for(entered.wait(), 5)
            answer = await upgrade_status(r, port)
            release.set()
            await revoking
            await until_close(ws)
            return answer

    assert _run(main()) == (403, "application/json", MARKER)


def test_the_overlay_write_runs_off_the_loop_and_revoke_now_returns_after_it(tmp_path):
    """Acceptance line 6: a deny that blocks 1 s does not stall the loop; a connect during it is 403 at once."""
    done: list[float] = []

    def slow_deny(_device_id: str) -> None:
        time.sleep(1.0)
        done.append(time.monotonic())

    r = rig(tmp_path, deny=slow_deny)
    device = r.w.device.device_id

    async def ticks(stop: asyncio.Event, gaps: list[float]) -> None:
        last = time.monotonic()
        while not stop.is_set():
            await asyncio.sleep(0.01)
            now = time.monotonic()
            gaps.append(now - last - 0.01)
            last = now

    async def main() -> tuple[float, int, float]:
        async with served(r) as port:
            stop, gaps = asyncio.Event(), []
            ticker = asyncio.ensure_future(ticks(stop, gaps))
            revoking = asyncio.ensure_future(r.revoker.revoke_now(device, "admin"))
            await asyncio.sleep(0.05)
            status, _type, _body = await upgrade_status(r, port)
            await revoking
            returned = time.monotonic()
            stop.set()
            await ticker
            return max(gaps), status, returned

    overshoot, status, returned = _run(main())
    assert overshoot < 0.1 and status == 403 and done and returned >= done[0]


def test_a_peer_that_never_answers_the_close_is_aborted_within_one_second(tmp_path):
    """``close_device``'s abort after 500 ms through ``revoke_now``: a peer that stopped reading is cut at the
    transport. The abort drops the bytes waiting in the server's buffer and the ``4403`` frame behind them; a graceful
    close alone (``_abort`` a no-op) keeps them until the peer reads, then delivers the close frame."""
    r = rig(tmp_path)
    device = r.w.device.device_id
    chunk = "x" * 60_000
    close_4403 = bytes((0x88, 0x02)) + CLOSE_REVOKED.to_bytes(2, "big")  # FIN + close, unmasked, 2-byte payload

    def read_to_eof(ws: RawWs) -> tuple[float, bytes]:
        started, data = time.monotonic(), b""
        try:
            while piece := ws.sock.recv(65536):
                data += piece
        except ConnectionResetError:
            pass
        except TimeoutError:
            return 99.0, data
        return time.monotonic() - started, data

    async def main() -> tuple[float, int, int, tuple[float, bytes]]:
        async with served(r) as port:
            ws = await asyncio.to_thread(RawWs, port, r.w.headers(), 3.0, 4096)
            assert b" 101 " in ws.upgrade_reply
            while not r.app or device not in r.app[CONNECTIONS]._by_device:
                await asyncio.sleep(0.01)
            transport = r.app[CONNECTIONS]._by_device[device]._transport
            assert transport is not None
            for number in range(100):
                assert r.app[CONNECTIONS].send(device, f"{number:03d}{chunk}")
            await asyncio.sleep(0.3)  # the writer is stalled on the full socket
            stalled = transport.get_write_buffer_size()
            started = time.monotonic()
            await r.revoker.revoke_now(device, "admin")
            took = time.monotonic() - started
            await asyncio.sleep(0.8)  # still not reading: the 500 ms are over
            return took, stalled, transport.get_write_buffer_size(), await asyncio.to_thread(read_to_eof, ws)

    took, stalled, left, (drained, received) = _run(main())
    assert took < 1.0 and stalled > 0 and left == 0 and drained < 3.0 and close_4403 not in received


def test_a_connection_admitted_after_the_close_ran_is_cut_4403_within_the_bound(tmp_path):
    """Acceptance line 3: an upgrade stalled between ``authenticate`` and ``admit`` is cut once admitted."""
    r = rig(tmp_path)
    device = r.w.device.device_id
    entered, release = threading.Event(), asyncio.Event()

    async def main() -> tuple[dict[str, int], int | None, float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            assert r.app is not None
            table = r.app[CONNECTIONS]
            real = table.admit

            async def stalled(conn: Any) -> bool:
                entered.set()
                await release.wait()
                return await real(conn)

            table.admit = stalled  # type: ignore[method-assign]
            connecting = asyncio.ensure_future(session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=r.w.headers()))
            while not entered.is_set():
                await asyncio.sleep(0.01)
            counts = await r.revoker.revoke_now(device, "admin")
            started = time.monotonic()
            release.set()
            ws = await connecting
            _types, code = await until_close(ws)
            return counts, code, time.monotonic() - started

    counts, code, elapsed = _run(main())
    assert counts == {"sessions_closed": 0} and code == 4403 and elapsed < 1.0
