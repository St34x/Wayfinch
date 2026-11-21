# SPDX-License-Identifier: Apache-2.0
"""A revoke that lands while another close of the same connection is already running (T1.63a, T1.63b).

``Connection.close`` first waits for ``stop`` (the writer task ends), then starts the closer task, which chooses the
close code in the same step that writes the frame. So a ``revoke`` that lands at any point before the frame is
written (while the close waits in ``stop``, or after the closer task exists but before its first step) makes the one
close frame ``4403``, the code the phone wipes on, whatever code the close started with. In production the close
already running is a refused frame's ``1008``. The ``4409`` rows are a unit check of ``Connection`` only: no
production path revokes a connection during its ``4409`` close (``ConnectionTable.admit`` puts the new connection in
the table first and the cut acts on the table entry; a revoked replacement is ``admit``'s ``old.revoked`` check). A
close that is not revoked keeps its own code.
"""

from __future__ import annotations

import asyncio
from collections.abc import Coroutine
from typing import Any

import pytest

from glasses.connections import CLOSE_POLICY, CLOSE_REPLACED, CLOSE_REVOKED, Connection

DEVICE = "0123456789abcdef"


class RecordingWs:
    """A WebSocket stand-in that records every close code written."""

    def __init__(self) -> None:
        self.codes: list[int] = []

    async def send_str(self, text: str) -> None:
        return None

    async def close(self, *, code: int) -> bool:
        self.codes.append(code)
        return True


async def _close_then(code: int, *, revoke: bool) -> list[int]:
    ws = RecordingWs()
    conn = Connection(DEVICE, ws, None)  # type: ignore[arg-type]
    closing = asyncio.get_running_loop().create_task(conn.close(code))
    await asyncio.sleep(0)  # the close has started and waits in stop()
    if revoke:
        conn.revoke()  # the flip lands now
    await closing
    await conn.close(CLOSE_REVOKED)  # the cut's own close_device: waits for the first close, writes nothing
    return ws.codes


async def _revoke_once_the_closer_exists(code: int) -> tuple[list[int], list[object]]:
    """The flip lands from the task factory: the closer task has just been created and has not run a step yet."""
    ws = RecordingWs()
    conn = Connection(DEVICE, ws, None)  # type: ignore[arg-type]
    loop = asyncio.get_running_loop()
    closing = loop.create_task(conn.close(code))
    seen: list[object] = []  # the first task created after the close began, and the codes written before the flip

    def revoke_on_first_task(
        task_loop: asyncio.AbstractEventLoop, coro: Coroutine[Any, Any, Any], **kwargs: Any
    ) -> asyncio.Task[Any]:
        task = asyncio.Task(coro, loop=task_loop, **kwargs)
        if not seen:
            seen.extend((task, list(ws.codes)))
            conn.revoke()
        return task

    loop.set_task_factory(revoke_on_first_task)  # type: ignore[arg-type]
    try:
        await closing
    finally:
        loop.set_task_factory(None)
    await conn.close(CLOSE_REVOKED)
    return ws.codes, [seen[0] is conn._closer, seen[1]]


@pytest.mark.parametrize("code", [CLOSE_POLICY, CLOSE_REPLACED])
def test_a_revoke_during_another_close_makes_its_one_close_frame_4403(code):
    assert asyncio.run(asyncio.wait_for(_close_then(code, revoke=True), 10)) == [CLOSE_REVOKED]


def test_a_revoke_after_the_closer_task_exists_but_before_it_writes_still_makes_the_frame_4403():
    codes, (flip_hit_the_closer, written_before_flip) = asyncio.run(
        asyncio.wait_for(_revoke_once_the_closer_exists(CLOSE_POLICY), 10)
    )
    assert (flip_hit_the_closer, written_before_flip) == (True, [])  # the flip landed in the window
    assert codes == [CLOSE_REVOKED]


@pytest.mark.parametrize("code", [CLOSE_POLICY, CLOSE_REPLACED])
def test_a_close_with_no_revoke_keeps_its_own_code(code):
    assert asyncio.run(asyncio.wait_for(_close_then(code, revoke=False), 10)) == [code]
