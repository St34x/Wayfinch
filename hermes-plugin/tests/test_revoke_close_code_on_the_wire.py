# SPDX-License-Identifier: Apache-2.0
"""The close code a real aiohttp client reads when a revoke lands inside ``Connection.close`` (T1.63b).

The client reads in its own task (``until_close``), as the dev-team pitfall says: a client that only answers when its
test calls ``receive`` never completes the close handshake of a server close. The flip lands from the loop's task
factory, right after the closer task is created and before its first step, for each close a production path starts:
the ``1008`` of a refused frame, the plain ``close(1008)``, the ``1001`` of the shutdown. A flip after the frame was
written leaves the written code, with one close frame. A replaced connection keeps ``4409`` on the wire.
"""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable, Coroutine
from typing import Any

import aiohttp
import pytest
from revoke_helpers import Rig, connect, rig, served, until_close, upgrade_status

from glasses.connections import (
    CLOSE_GOING_AWAY,
    CLOSE_POLICY,
    CLOSE_REPLACED,
    CLOSE_REVOKED,
    Connection,
    ConnectionTable,
)
from glasses.server import CONNECTIONS

CLOSER = "glasses-ws-closer"
Start = Callable[[Connection, ConnectionTable], Awaitable[None]]


async def _close_1008(conn: Connection, _table: ConnectionTable) -> None:
    await conn.close(CLOSE_POLICY)


async def _refused(conn: Connection, _table: ConnectionTable) -> None:
    conn.refused()  # the production start of a 1008
    assert conn._ender is not None
    await conn._ender


async def _shutdown(_conn: Connection, table: ConnectionTable) -> None:
    await table.close_all(CLOSE_GOING_AWAY)


STARTS = [(_close_1008, CLOSE_POLICY), (_refused, CLOSE_POLICY), (_shutdown, CLOSE_GOING_AWAY)]
START_IDS = ["close-1008", "refused-1008", "shutdown-1001"]


def _live(r: Rig) -> tuple[Connection, ConnectionTable]:
    assert r.app is not None
    table: ConnectionTable = r.app[CONNECTIONS]
    return table._by_device[r.w.device.device_id], table


def _flip_when(loop: asyncio.AbstractEventLoop, conn: Connection, flips: list[str]) -> None:
    """From now on the first closer task created gets the flip right after its creation, before its first step."""

    def factory(
        task_loop: asyncio.AbstractEventLoop, coro: Coroutine[Any, Any, Any], **kwargs: Any
    ) -> asyncio.Task[Any]:
        task = asyncio.Task(coro, loop=task_loop, **kwargs)
        if kwargs.get("name") == CLOSER and not flips:
            flips.append(CLOSER)
            conn.revoke()
        return task

    loop.set_task_factory(factory)  # type: ignore[arg-type]


@pytest.mark.parametrize(("start", "_code"), STARTS, ids=START_IDS)
def test_the_client_reads_4403_when_the_revoke_lands_between_the_closer_task_and_its_write(tmp_path, start, _code):
    r = rig(tmp_path)

    async def main() -> tuple[list[str], int | None, list[str]]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            reading = asyncio.ensure_future(until_close(ws, limit=5.0))  # a separate task answers the close
            conn, table = _live(r)
            flips: list[str] = []
            loop = asyncio.get_running_loop()
            _flip_when(loop, conn, flips)
            try:
                await start(conn, table)
            finally:
                loop.set_task_factory(None)
            types, code = await reading
            return types, code, flips

    types, code, flips = asyncio.run(asyncio.wait_for(main(), 30))
    assert flips == [CLOSER]  # the flip landed in the window
    assert (types, code) == ([], CLOSE_REVOKED)


@pytest.mark.parametrize(("start", "code"), STARTS, ids=START_IDS)
def test_the_client_reads_the_own_code_when_the_revoke_lands_after_the_frame_was_written(tmp_path, start, code):
    r = rig(tmp_path)

    async def main() -> tuple[list[str], int | None, int | None]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            reading = asyncio.ensure_future(until_close(ws, limit=5.0))
            conn, table = _live(r)
            await start(conn, table)  # returns when the frame is written (and the peer answered)
            conn.revoke()
            await conn.close(CLOSE_REVOKED)  # the cut's own close: writes nothing
            types, seen = await reading
            return types, seen, ws.close_code

    types, seen, close_code = asyncio.run(asyncio.wait_for(main(), 30))
    assert (types, seen, close_code) == ([], code, code)


def test_the_client_gets_exactly_one_close_frame_when_the_revoke_lands_in_the_window_and_the_cut_closes_too(tmp_path):
    r = rig(tmp_path)

    async def main() -> tuple[list[aiohttp.WSMsgType], int | None]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            conn, table = _live(r)
            conn.refused()  # a refused frame starts the 1008 ...
            await r.revoker.revoke_now(r.w.device.device_id, "admin")  # ... and the cut closes the same connection
            kinds: list[aiohttp.WSMsgType] = []
            for _ in range(4):
                message = await ws.receive(timeout=3.0)
                kinds.append(message.type)
                if message.type is aiohttp.WSMsgType.CLOSED:
                    break
            return kinds, ws.close_code

    kinds, code = asyncio.run(asyncio.wait_for(main(), 30))
    assert kinds[-1] is aiohttp.WSMsgType.CLOSED and kinds.count(aiohttp.WSMsgType.CLOSE) <= 1
    assert code == CLOSE_REVOKED  # one close frame, 4403, whichever of the two closes started first


def test_a_replaced_device_reads_4409_and_its_replacement_reads_4403_after_the_revoke(tmp_path):
    r = rig(tmp_path)

    async def main() -> tuple[tuple[list[str], int | None], tuple[list[str], int | None], int]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            first = await connect(r, port, session)
            first_reads = asyncio.ensure_future(until_close(first, limit=5.0))
            second = await connect(r, port, session)  # admit closes the first with 4409
            second_reads = asyncio.ensure_future(until_close(second, limit=5.0))
            await r.revoker.revoke_now(r.w.device.device_id, "admin")
            status, _ctype, _body = await upgrade_status(r, port)
            return await first_reads, await second_reads, status

    first, second, status = asyncio.run(asyncio.wait_for(main(), 30))
    assert first == ([], CLOSE_REPLACED)  # the revoke acts on the table entry, never on the connection already ended
    assert second == ([], CLOSE_REVOKED) and status == 403


def test_the_closer_writes_the_frame_in_its_first_step_so_no_flip_can_land_between_choice_and_wire(tmp_path):
    """Steps ``Connection._close_frame`` by hand on a real server connection: after ONE step of the coroutine the
    close frame (1008) is on the wire, so a ``revoke`` right after that step cannot change it."""
    r = rig(tmp_path)

    async def main() -> tuple[int | None, bool]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            reading = asyncio.ensure_future(until_close(ws, limit=5.0))
            conn, _table = _live(r)
            await conn.stop()
            coro = conn._close_frame(CLOSE_POLICY)
            finished = False
            try:
                coro.send(None)  # exactly one step
            except StopIteration:
                finished = True  # the whole close fitted in one step
            except BaseException:
                coro.close()
                raise
            conn.revoke()
            if not finished:  # it suspended after the write (the drain): let it end
                coro.close()
            _types, code = await reading
            return code, finished

    code, _finished = asyncio.run(asyncio.wait_for(main(), 30))
    assert code == CLOSE_POLICY  # the frame of the first step carried 1008; the flip after it changed nothing
