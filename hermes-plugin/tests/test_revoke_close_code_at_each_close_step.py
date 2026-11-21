# SPDX-License-Identifier: Apache-2.0
"""Where a ``revoke`` lands in ``Connection.close`` decides the one close frame (T1.63a, T1.63b).

The close frame is ``4403`` when the flip came before the closer task wrote it, the close's own code when the flip
came after, and there is never a second frame. These tests walk every loop turn of the close path with a recording
WebSocket (before the close, in ``stop``, after the closer task exists, after the write) for the production starters:
``close`` with the ``1008`` of a refused frame (``refused``), the ``4409`` of a replacement, the ``1001`` of the
shutdown (``close_all``). The table rows show that production leaves a replaced connection its ``4409``.
"""

from __future__ import annotations

import asyncio
import gc
from collections.abc import Callable
from typing import Any

import pytest

from glasses import connections
from glasses.connections import (
    CLOSE_GOING_AWAY,
    CLOSE_POLICY,
    CLOSE_REPLACED,
    CLOSE_REVOKED,
    Connection,
    ConnectionTable,
)

DEVICE = "0123456789abcdef"
Started = Callable[[Connection], "asyncio.Task[Any]"]


class LoggedWs:
    """Records every write in order. ``slow_cancel``: turns the writer needs to end when cancelled while it sends;
    ``close_gate``: the peer's close handshake (the close returns when it is set)."""

    def __init__(self, *, slow_cancel: int = 0, close_gate: asyncio.Event | None = None, close_error: bool = False):
        self.events: list[tuple[str, object]] = []
        self.slow_cancel, self.close_gate, self.close_error = slow_cancel, close_gate, close_error
        self.send_gate = asyncio.Event()  # never set: a send in flight stays in flight until cancelled
        self.wrote = asyncio.Event()

    async def send_str(self, text: str) -> None:
        try:
            await self.send_gate.wait()
        except asyncio.CancelledError:
            for _ in range(self.slow_cancel):
                await asyncio.sleep(0)
            raise
        self.events.append(("text", text))

    async def close(self, *, code: int) -> bool:
        if self.close_error:
            raise ConnectionResetError("peer gone")
        self.events.append(("close", code))
        self.wrote.set()
        if self.close_gate is not None:
            await self.close_gate.wait()
        return True


class FakeTransport:
    def __init__(self) -> None:
        self.aborts = 0

    def abort(self) -> None:
        self.aborts += 1


def _conn(ws: LoggedWs, transport: FakeTransport | None = None) -> Connection:
    return Connection(DEVICE, ws, transport)  # type: ignore[arg-type]


def _close_with(code: int) -> Started:
    return lambda conn: asyncio.get_running_loop().create_task(conn.close(code))


def _refused(conn: Connection) -> asyncio.Task[Any]:
    conn.refused()  # the production start of a 1008
    assert conn._ender is not None
    return conn._ender


def _close_all(conn: Connection) -> asyncio.Task[Any]:
    table = ConnectionTable()
    table._by_device[conn.device_id] = conn
    return asyncio.get_running_loop().create_task(table.close_all())


STARTS: list[tuple[Started, int]] = [
    (_close_with(CLOSE_POLICY), CLOSE_POLICY),
    (_refused, CLOSE_POLICY),
    (_close_with(CLOSE_REPLACED), CLOSE_REPLACED),
    (_close_all, CLOSE_GOING_AWAY),
]
START_IDS = ["close-1008", "refused-1008", "close-4409", "close_all-1001"]


async def _flip_after(turns: int, start: Started) -> tuple[list[tuple[str, object]], bool]:
    """A close in flight with a send blocked in the writer; the flip lands after *turns* loop turns."""
    ws = LoggedWs(slow_cancel=3)
    conn = _conn(ws)
    assert conn.send("a") and conn.send("b")
    await asyncio.sleep(0)  # the writer holds "a" in a blocked send, "b" is queued
    closing = start(conn)
    for _ in range(turns):
        await asyncio.sleep(0)
    before_write = not ws.events
    conn.revoke()
    await closing
    await conn.close(CLOSE_REVOKED)  # the cut's own close: waits for the first, writes nothing
    return ws.events, before_write


@pytest.mark.parametrize(("start", "code"), STARTS, ids=START_IDS)
def test_a_revoke_at_any_loop_turn_gives_one_frame_4403_before_the_write_and_the_own_code_after(start, code):
    async def sweep() -> list[tuple[list[tuple[str, object]], bool]]:
        return [await _flip_after(turns, start) for turns in range(10)]

    seen = asyncio.run(asyncio.wait_for(sweep(), 20))
    for events, before_write in seen:
        assert events == [("close", CLOSE_REVOKED if before_write else code)]  # one frame, no text after the revoke
    flags = [before for _events, before in seen]
    assert flags[0] is True and flags[-1] is False  # the sweep crossed the write
    assert flags == sorted(flags, reverse=True)  # and crossed it once: before, before, ..., after, after


def test_a_revoke_before_the_close_starts_gives_4403_and_the_queue_is_never_written():
    async def main() -> LoggedWs:
        ws = LoggedWs()
        conn = _conn(ws)
        assert conn.send("queued")
        conn.revoke()
        assert conn.pending == 0 and conn.send("later") is False
        await conn.close(CLOSE_POLICY)
        return ws

    assert asyncio.run(asyncio.wait_for(main(), 10)).events == [("close", CLOSE_REVOKED)]


def test_a_revoke_after_the_write_leaves_the_written_code_and_writes_no_second_frame():
    async def main() -> list[tuple[str, object]]:
        gate = asyncio.Event()
        ws = LoggedWs(close_gate=gate)
        conn = _conn(ws)
        first = asyncio.get_running_loop().create_task(conn.close(CLOSE_POLICY))
        await ws.wrote.wait()  # the frame is on the wire; the peer has not answered
        conn.revoke()
        conn.revoke()
        second = asyncio.get_running_loop().create_task(conn.close(CLOSE_REVOKED))  # the cut
        await asyncio.sleep(0.05)
        assert not second.done()  # it waits for the first close to end
        gate.set()
        await asyncio.gather(first, second)
        assert conn.send("late") is False
        return ws.events

    assert asyncio.run(asyncio.wait_for(main(), 10)) == [("close", CLOSE_POLICY)]


def test_a_repeated_revoke_at_every_point_of_the_close_is_one_4403_frame():
    async def main() -> LoggedWs:
        ws = LoggedWs(slow_cancel=2)
        conn = _conn(ws)
        conn.send("a")
        await asyncio.sleep(0)
        conn.revoke()  # before the close
        closing = asyncio.get_running_loop().create_task(conn.close(CLOSE_POLICY))
        for _ in range(4):
            conn.revoke()  # while stop waits, then with the closer task alive
            await asyncio.sleep(0)
        conn.revoke()
        await closing
        conn.revoke()  # after the close ended
        await conn.close(CLOSE_REVOKED)
        assert conn.pending == 0
        return ws

    assert asyncio.run(asyncio.wait_for(main(), 10)).events == [("close", CLOSE_REVOKED)]


def test_a_refused_frame_on_an_already_revoked_connection_closes_4403_once():
    async def main() -> LoggedWs:
        ws = LoggedWs()
        conn = _conn(ws)
        conn.revoke()
        conn.refused()
        conn.refused()  # a second refused frame while ending: a DEBUG line, no second close
        assert conn._ender is not None
        await conn._ender
        return ws

    assert asyncio.run(asyncio.wait_for(main(), 10)).events == [("close", CLOSE_REVOKED)]


def test_a_replaced_connection_keeps_4409_when_the_revoke_lands_on_the_new_one_and_the_new_one_closes_4403():
    async def main() -> tuple[LoggedWs, LoggedWs, Connection]:
        old_ws, new_ws = LoggedWs(), LoggedWs()
        old, new = _conn(old_ws), _conn(new_ws)
        table = ConnectionTable()
        await table.admit(old)
        admitting = asyncio.get_running_loop().create_task(table.admit(new))
        await asyncio.sleep(0)  # new is registered, old's 4409 close is running
        assert table.halt(DEVICE)  # the cut acts on the table entry: the new connection
        await admitting
        assert await table.close_device(DEVICE, CLOSE_REVOKED)
        return old_ws, new_ws, old

    old_ws, new_ws, old = asyncio.run(asyncio.wait_for(main(), 10))
    assert not old.revoked and old_ws.events == [("close", CLOSE_REPLACED)]
    assert new_ws.events == [("close", CLOSE_REVOKED)]


def test_a_revoked_connection_that_is_replaced_closes_both_4403():
    async def main() -> tuple[LoggedWs, LoggedWs, Connection]:
        old_ws, new_ws = LoggedWs(), LoggedWs()
        old, new = _conn(old_ws), _conn(new_ws)
        table = ConnectionTable()
        await table.admit(old)
        old.revoke()  # the flip came after old's authenticate
        await table.admit(new)
        assert new.send("x") is False  # the replacement is revoked at once: nothing queued
        await table.close_device(DEVICE, CLOSE_REVOKED)
        return old_ws, new_ws, new

    old_ws, new_ws, new = asyncio.run(asyncio.wait_for(main(), 10))
    assert new.revoked and old_ws.events == [("close", CLOSE_REVOKED)] and new_ws.events == [("close", CLOSE_REVOKED)]


def test_a_shutdown_close_of_a_revoked_connection_is_4403_not_1001():
    async def main() -> LoggedWs:
        ws = LoggedWs()
        conn = _conn(ws)
        table = ConnectionTable()
        await table.admit(conn)
        conn.revoke()
        await table.close_all()
        return ws

    assert asyncio.run(asyncio.wait_for(main(), 10)).events == [("close", CLOSE_REVOKED)]


def test_a_close_frame_that_cannot_be_written_ends_the_close_and_leaves_no_unread_error():
    async def main() -> list[dict[str, Any]]:
        loop = asyncio.get_running_loop()
        unread: list[dict[str, Any]] = []
        loop.set_exception_handler(lambda _loop, context: unread.append(context))
        ws = LoggedWs(close_error=True)
        conn = _conn(ws)
        closing = loop.create_task(conn.close(CLOSE_POLICY))
        await asyncio.sleep(0)
        conn.revoke()
        await closing  # the peer is gone: close() returns, it does not raise
        del closing, conn
        gc.collect()
        await asyncio.sleep(0)
        return unread

    assert asyncio.run(asyncio.wait_for(main(), 10)) == []


def test_a_peer_that_never_answers_a_4403_close_is_aborted_once_and_the_frame_is_not_repeated(monkeypatch):
    monkeypatch.setattr(connections, "ABORT_AFTER_S", 0.05)

    async def main() -> tuple[LoggedWs, FakeTransport]:
        ws, transport = LoggedWs(close_gate=asyncio.Event()), FakeTransport()  # the gate is never set
        conn = _conn(ws, transport)
        closing = asyncio.get_running_loop().create_task(conn.close(CLOSE_POLICY))
        await asyncio.sleep(0)
        conn.revoke()
        await closing
        await conn.close(CLOSE_REVOKED)
        await asyncio.sleep(0.1)
        return ws, transport

    ws, transport = asyncio.run(asyncio.wait_for(main(), 10))
    assert ws.events == [("close", CLOSE_REVOKED)] and transport.aborts == 1


def test_nothing_is_written_after_the_close_frame_even_when_frames_are_sent_after_the_revoke():
    async def main() -> tuple[LoggedWs, list[bool]]:
        ws = LoggedWs()
        ws.send_gate.set()  # a normal writer: every queued frame is written at once
        conn = _conn(ws)
        sent = [conn.send("1"), conn.send("2")]
        closing = asyncio.get_running_loop().create_task(conn.close(CLOSE_POLICY))
        await asyncio.sleep(0)
        conn.revoke()
        sent += [conn.send("after revoke")]
        await closing
        sent += [conn.send("after close")]
        await asyncio.sleep(0.05)
        return ws, sent

    ws, sent = asyncio.run(asyncio.wait_for(main(), 10))
    assert sent == [True, True, False, False]
    assert [kind for kind, _ in ws.events].count("close") == 1 and ws.events[-1] == ("close", CLOSE_REVOKED)
