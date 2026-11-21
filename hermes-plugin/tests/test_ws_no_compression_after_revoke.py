# SPDX-License-Identifier: Apache-2.0
"""The glasses WebSocket negotiates no ``permessage-deflate``: no frame reaches the wire after a revoke flip (T1.334).

With compression on, aiohttp compresses a text frame over 16 KiB in an executor inside a shielded task: the frame the
writer took off the queue just before a revoke is written after the flip, and ``Connection.stop`` does not cancel that
task (security probe P4 of T1.63b: 1 of 20 runs). With ``compress=False`` no extension is negotiated and ``send_str``
writes synchronously, so the frame is on the wire before it returns.

The rig is a real aiohttp server from ``build_app`` on 127.0.0.1 and a real aiohttp client that offers
``permessage-deflate`` (``compress=15``). The second test runs the hand-over 20 times, a fixed seed per run: it queues
a 44 KB frame, yields once (the writer takes it off the queue and calls ``send_str``), then flips the revoke. The order
comes from a spy on the server's transport (the size and first byte of every write, in order, with the flip between
them): the flip and the client share one loop and the client's read callback always runs after the flip, so a
client-side stamp cannot tell a write before the flip from one after it. The only write allowed after the flip is the
close frame (first byte 0x88). The client side records the frames before the close and the code.
"""

from __future__ import annotations

import asyncio
import hashlib
import json

import aiohttp
import pytest
from revoke_helpers import Rig, rig, served, until_close
from server_helpers import HELLO

from glasses.connections import CLOSE_REVOKED, Connection, ConnectionTable
from glasses.server import CONNECTIONS

RUNS = 20
BIG = 44_000  # characters of one msg.out body: over aiohttp's 16 KiB limit for compressing in the event loop
CLOSE_FRAME_MAX = 127  # a close frame: 2 header bytes + 2 code bytes + a reason of at most 123 bytes
CLOSE_FIRST_BYTE = 0x88  # FIN + the close opcode: the first byte of the close frame
FLIP = ("flip", 0, -1)
# ("wire", bytes written to the transport, first byte of the write) and the one FLIP, in order
Wire = list[tuple[str, int, int]]


def _live(r: Rig) -> Connection:
    assert r.app is not None
    table: ConnectionTable = r.app[CONNECTIONS]
    return table._by_device[r.w.device.device_id]


def _spy_wire(conn: Connection, wire: Wire) -> None:
    """Record the size and first byte of every write the server makes to its transport (what it writes is unchanged)."""
    transport = conn._transport
    assert transport is not None
    real_write = transport.write

    def write(data: bytes | bytearray | memoryview) -> None:
        wire.append(("wire", len(data), bytes(data[:1])[0] if len(data) else -1))
        real_write(data)

    transport.write = write  # type: ignore[method-assign]


def _big_frame(seed: int) -> str:
    body = hashlib.shake_256(str(seed).encode()).hexdigest(BIG // 2)  # seeded, hard to deflate: real work
    return json.dumps({"type": "msg.out", "pad": body})


async def _connect(r: Rig, port: int, session: aiohttp.ClientSession) -> aiohttp.ClientWebSocketResponse:
    """The client of ``revoke_helpers.connect`` with the offer of ``permessage-deflate`` explicit."""
    url = f"http://127.0.0.1:{port}/ws"
    ws = await session.ws_connect(url, headers=r.w.headers(), compress=15)
    await ws.send_str(json.dumps(HELLO))
    assert (await ws.receive_json(timeout=5))["type"] == "welcome"
    return ws


def test_the_upgrade_answer_carries_no_websocket_extension_although_the_client_offers_deflate(tmp_path):
    r = rig(tmp_path)

    async def main() -> tuple[str | None, str | None, int]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await _connect(r, port, session)
            offered = ws._response.request_info.headers.get("Sec-WebSocket-Extensions")
            answered = ws._response.headers.get("Sec-WebSocket-Extensions")
            compress = ws.compress
            await ws.close()
            return offered, answered, compress

    offered, answered, compress = asyncio.run(asyncio.wait_for(main(), 30))
    assert offered is not None and "permessage-deflate" in offered  # the client did offer it
    assert answered is None  # the server answered with no extension ...
    assert compress == 0  # ... and the client sees none


@pytest.mark.parametrize("run", range(RUNS))
def test_no_data_frame_reaches_the_wire_after_the_revoke_flip_while_the_writer_holds_a_large_frame(tmp_path, run):
    r = rig(tmp_path)
    wire: Wire = []

    async def main() -> tuple[list[str], int | None]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await _connect(r, port, session)
            reading = asyncio.ensure_future(until_close(ws, limit=5.0))  # frame types up to the close, and its code
            conn = _live(r)
            _spy_wire(conn, wire)
            assert conn.send(_big_frame(run))
            await asyncio.sleep(0)  # the writer takes the frame off the queue and calls send_str
            assert conn.pending == 0  # the writer holds it now
            conn.revoke()  # the flip
            wire.append(FLIP)
            for _ in range(50):  # with compression on, the shielded task writes the frame a moment later
                if any(n > CLOSE_FRAME_MAX for _kind, n, _first in wire):
                    break
                await asyncio.sleep(0.01)
            await conn.close(CLOSE_REVOKED)
            return await reading

    types, code = asyncio.run(asyncio.wait_for(main(), 30))
    flip = wire.index(FLIP)
    before = sum(n for _kind, n, _first in wire[:flip])
    after = wire[flip + 1 :]
    firsts = [first for _kind, _n, first in after]
    assert firsts == [CLOSE_FIRST_BYTE], f"writes after the flip: {after}"  # the close frame alone
    assert sum(n for _kind, n, _first in after) <= CLOSE_FRAME_MAX
    assert before > BIG  # the frame was written (uncompressed, header and body) before the flip
    assert types == ["msg.out"]  # the client read the frame once, before the close
    assert code == CLOSE_REVOKED  # and the 4403 still arrives
