# SPDX-License-Identifier: Apache-2.0
"""The paths of the revocation cut the fix round of T1.63a closed (QA, Reviewer and Security findings), on the aiohttp
test server with a fake device: ``4403`` in every path between the flip and the close (a malformed frame from the
device, a connection that replaces the live one), the close never waits for the disk, a hook that suppresses its
cancellation cannot hold the cut, and a failed overlay write is never answered as done by the admin socket.
"""

from __future__ import annotations

import asyncio
import json
import os
import socket
import tempfile
import time
from collections.abc import Awaitable
from pathlib import Path
from typing import Any, TypeVar

import aiohttp
import pytest
from revoke_helpers import connect, rig, served, until_close

from glasses import admin_protocol as proto
from glasses import revoke
from glasses.admin_socket import AdminSocket, AdminSocketError
from glasses.revoke import CLOSE_REVOKED, Revoker
from glasses.server import CONNECTIONS

T = TypeVar("T")
DEVICE = "0123456789abcdef"


def _run(work: Awaitable[T]) -> T:
    return asyncio.run(asyncio.wait_for(work, 20))  # type: ignore[arg-type]


def _stall_close(r: Any, entered: asyncio.Event, release: asyncio.Event) -> None:
    """The cut's ``close_device`` waits for *release*: the window between the flip and the close stays open."""
    real = r.app[CONNECTIONS].close_device

    async def stalled(device_id: str, code: int) -> bool:
        entered.set()
        await release.wait()
        return bool(await real(device_id, code))

    r.revoker.bind(r.app[CONNECTIONS], close=stalled)


def test_sec_b1_a_malformed_frame_between_the_flip_and_the_close_is_answered_4403_not_1008(tmp_path):
    """SEC B1(a): the error frame for a rejected frame is refused by the halted queue; the close is still 4403, and
    the session the flip found is counted."""
    r = rig(tmp_path)
    device = r.w.device.device_id
    entered, release = asyncio.Event(), asyncio.Event()

    async def main() -> tuple[int | None, dict[str, int]]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            _stall_close(r, entered, release)
            ws = await connect(r, port, session)
            revoking = asyncio.ensure_future(r.revoker.revoke_now(device, "admin"))
            await asyncio.wait_for(entered.wait(), 5)  # flipped; the close has not run
            await ws.send_str("not json")
            _types, code = await until_close(ws, limit=3.0)
            release.set()
            return code, await revoking

    code, counts = _run(main())
    assert code == CLOSE_REVOKED == 4403 and counts["sessions_closed"] == 1


def test_sec_b1_a_connection_replacing_the_live_one_between_the_flip_and_the_close_closes_both_4403(tmp_path):
    """SEC B1(b): a connection that passed ``authenticate`` before the flip reaches ``admit`` after it: the replaced
    one closes 4403 (never 4409), and so does the new one."""
    r = rig(tmp_path)
    device = r.w.device.device_id
    entered, release = asyncio.Event(), asyncio.Event()
    checking = [True]  # False: the upgrade's check ran before the flip (the race the finding names)

    async def main() -> tuple[int | None, int | None, bool, dict[str, int]]:
        async with (
            served(r, is_revoked=lambda d: checking[0] and r.revoker.is_revoked(d)) as port,
            aiohttp.ClientSession() as session,
        ):
            _stall_close(r, entered, release)
            first = await connect(r, port, session)
            revoking = asyncio.ensure_future(r.revoker.revoke_now(device, "admin"))
            await asyncio.wait_for(entered.wait(), 5)
            checking[0] = False
            second = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=r.w.headers())
            closing = [asyncio.ensure_future(until_close(ws, limit=3.0)) for ws in (first, second)]
            await asyncio.sleep(0.05)  # the server reaches admit (and its re-check, held open here)
            assert r.app is not None
            pushed = r.app[CONNECTIONS].send(device, "{}")  # the replacing connection is halted at admit
            checking[0] = True
            release.set()  # the cut's close now reaches the replacing connection
            (_t1, code1), (_t2, code2) = [await c for c in closing]
            return code1, code2, pushed, await revoking

    code1, code2, pushed, counts = _run(main())
    assert code1 == code2 == CLOSE_REVOKED and pushed is False and counts["sessions_closed"] == 1


def test_rev_s1_the_close_does_not_wait_for_a_slow_overlay_write(tmp_path):
    """REV S1: a 1.5 s overlay write; the device gets 4403 within 1 s, ``revoke_now`` returns after the write."""
    written: list[float] = []

    def slow_deny(_device_id: str) -> None:
        time.sleep(1.5)
        written.append(time.monotonic())

    r = rig(tmp_path, deny=slow_deny)
    device = r.w.device.device_id

    async def main() -> tuple[int | None, float, float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            started = time.monotonic()
            revoking = asyncio.ensure_future(r.revoker.revoke_now(device, "admin"))
            _types, code = await until_close(ws, limit=3.0)
            closed = time.monotonic() - started
            await revoking
            return code, closed, time.monotonic()

    code, closed, returned = _run(main())
    assert code == CLOSE_REVOKED and closed < 1.0 and written and returned >= written[0]


class _Table:
    def __init__(self) -> None:
        self.closed: list[tuple[str, int]] = []

    def halt(self, device_id: str) -> None:
        del device_id

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        return True


def test_sec_s2_a_hook_that_suppresses_its_cancellation_cannot_hold_the_cut(monkeypatch):
    """SEC S2: the timeout bounds a hook even when it swallows ``CancelledError``; its late count is not merged."""
    monkeypatch.setattr(revoke, "HOOK_TIMEOUT_S", 0.05)
    audits: list[Any] = []
    revoker = Revoker(lambda _d: None, lambda _d: True, lambda d, why, counts: audits.append(dict(counts)))
    revoker.bind(_Table())

    async def stubborn(_device_id: str) -> dict[str, int]:
        for _ in range(40):
            try:
                await asyncio.sleep(0.05)
            except asyncio.CancelledError:
                continue
        return {"stubborn": 1}

    async def main() -> tuple[dict[str, int], float]:
        revoker.on_revoke("stubborn", stubborn)
        started = time.monotonic()
        counts = await revoker.revoke_now(DEVICE, "admin")
        return counts, time.monotonic() - started

    counts, elapsed = _run(main())
    assert elapsed < 0.5 and counts == {"sessions_closed": 1} and audits == [counts]


def test_the_hook_registry_is_capped_so_the_answer_stays_in_the_wire_format():
    """REV S3: at most ``MAX_HOOKS`` hooks; with the cut's own two counts the answer never exceeds ``MAX_COUNTS``."""
    revoker = Revoker(lambda _d: None, lambda _d: True)

    async def hook(_device_id: str) -> dict[str, int]:
        return {}

    for index in range(revoke.MAX_HOOKS):
        revoker.on_revoke(f"h{index}", hook)
    with pytest.raises(ValueError, match="too many hooks"):
        revoker.on_revoke("one_more", hook)
    with pytest.raises(ValueError, match="count name"):
        Revoker(lambda _d: None, lambda _d: True).on_revoke(proto.OVERLAY_FAILED, hook)
    assert revoke.MAX_HOOKS + 2 == proto.MAX_COUNTS


async def _ask(path: Path) -> dict[str, Any]:
    reader, writer = await asyncio.open_unix_connection(str(path))
    writer.write(
        json.dumps({"deviceId": DEVICE, "op": "revoke", "v": 1}, separators=(",", ":"), sort_keys=True).encode()
    )
    writer.write(b"\n")
    await writer.drain()
    line = await reader.readline()
    writer.close()
    return dict(json.loads(line))


def test_a_failed_overlay_write_is_answered_not_persisted_and_a_second_ask_retries_it():
    """SEC (line 8 note) / QA F4: the session is cut, but the admin socket never answers ``ok`` while the deny record
    is not written; asking again retries the write and then answers ``ok`` with the first run's counts."""
    state = Path(tempfile.mkdtemp(prefix="rc-"))  # short: an AF_UNIX path has at most 107 bytes
    os.chmod(state, 0o700)
    fails = [True]
    denied: list[str] = []

    def deny(device_id: str) -> None:
        if fails[0]:
            raise OSError("disk full")
        denied.append(device_id)

    audits: list[Any] = []
    revoker = Revoker(deny, lambda _d: True, lambda d, why, counts: audits.append(dict(counts)))
    table = _Table()
    revoker.bind(table)

    async def main() -> tuple[dict[str, Any], dict[str, Any]]:
        sock = AdminSocket(state, lambda d: revoker.revoke_now(d, "admin"), lambda: {"revoked_now": revoker.count})
        await sock.start()
        try:
            first = await _ask(state / proto.SOCKET_NAME)
            fails[0] = False
            second = await _ask(state / proto.SOCKET_NAME)
        finally:
            await sock.close()
        return first, second

    first, second = _run(main())
    os.rmdir(state)  # the socket file is gone with close()
    assert first == {"v": 1, "ok": False, "error": "not_persisted"} and table.closed == [(DEVICE, 4403)]
    assert second == {"v": 1, "ok": True, "deviceId": DEVICE, "counts": {"sessions_closed": 1}}
    assert denied == [DEVICE] and audits == [{"sessions_closed": 1, "overlay_failed": 1}]


def test_a_request_of_cap_plus_one_bytes_is_closed_without_a_reply():
    """SEC N3 / REV N1: one byte over ``REQUEST_CAP`` (newline included) is closed without a reply, not answered."""
    state = Path(tempfile.mkdtemp(prefix="rc-"))
    os.chmod(state, 0o700)
    calls: list[str] = []

    async def revoke_spy(device_id: str) -> dict[str, int]:
        calls.append(device_id)
        return {"sessions_closed": 0}

    async def main() -> bytes:
        sock = AdminSocket(state, revoke_spy, lambda: {"revoked_now": 0})
        await sock.start()
        try:
            reader, writer = await asyncio.open_unix_connection(str(state / proto.SOCKET_NAME))
            writer.write(b"{" + b" " * (proto.REQUEST_CAP - 2) + b"}\n")  # REQUEST_CAP + 1 bytes
            await writer.drain()
            answer = await reader.read()
            writer.close()
            return answer
        finally:
            await sock.close()

    answer = _run(main())
    os.rmdir(state)
    assert answer == b"" and calls == []


def test_a_stale_socket_of_another_owner_is_refused_and_left_in_place(monkeypatch):
    """QA M13: the stale-socket check needs the socket to be ours. No second uid without root: the owner of the
    socket file (only) is reported as another uid through ``os.lstat``."""
    state = Path(tempfile.mkdtemp(prefix="rc-"))
    os.chmod(state, 0o700)
    path = state / proto.SOCKET_NAME
    stale = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    stale.bind(str(path))
    stale.close()  # a connect is refused: stale, were it ours
    real = os.lstat

    def foreign_socket(target: Any, *args: Any, **kwargs: Any) -> os.stat_result:
        st = real(target, *args, **kwargs)
        if str(target) != str(path):
            return st
        values = list(st[:10])
        values[4] = os.geteuid() + 1  # st_uid
        return os.stat_result(values)

    monkeypatch.setattr(os, "lstat", foreign_socket)
    sock = AdminSocket(state, lambda _d: asyncio.sleep(0, {"sessions_closed": 0}), lambda: {"revoked_now": 0})
    with pytest.raises(AdminSocketError, match="something other"):
        _run(sock.start())
    monkeypatch.undo()
    left = path.exists()
    os.unlink(path)
    os.rmdir(state)
    assert left is True
