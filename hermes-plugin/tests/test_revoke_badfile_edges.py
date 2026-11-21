# SPDX-License-Identifier: Apache-2.0
"""The edges of the bad-file cut and the overlay retry (T1.63c). A flapping file is two episodes; twelve sessions
closed ``1001`` inside the bound; a bad file during a ``revoke_now``; the alert callable raising; the refused
``4403``; ``close()`` while a retry write is in flight; the episode's end on a stat that is back at the version read
last while the reader still refuses (no end without a successful read); a device revoked during an episode (gets
``1001``, then the marked ``403``: a known residual, pinned).
"""

from __future__ import annotations

import asyncio
import os
import threading
import time
from collections.abc import Callable

import aiohttp
import pytest
from revoke_helpers import (
    connect,
    make_bad,
    make_good,
    rig,
    served,
    signer_connect,
    signer_rig,
    signer_served,
    until_close,
)

from glasses import revoked_ids
from glasses.registry_parse import RegistryError
from glasses.registry_signer_file import DenyOverlay
from glasses.revoke import OVERLAY_WRITE_FAILED, REGISTRY_BAD, REGISTRY_RESTORED, Revoker
from glasses.server import CONNECTIONS

A = "a" * 16


async def until(done: Callable[[], bool], limit: float = 2.0) -> bool:
    deadline = time.monotonic() + limit
    while not done() and time.monotonic() < deadline:
        await asyncio.sleep(0.005)
    return done()


class Steps:
    """The retry's sleep: records each wait and returns only when released."""

    def __init__(self) -> None:
        self.waits: list[float] = []
        self._go: asyncio.Queue[None] = asyncio.Queue()

    async def sleep(self, delay: float) -> None:
        self.waits.append(delay)
        await self._go.get()

    def release(self) -> None:
        self._go.put_nowait(None)


class NoTable:
    def halt(self, device_id: str) -> None:
        del device_id

    async def close_device(self, device_id: str, code: int) -> bool:
        del device_id, code
        return False


# --- the cut ---------------------------------------------------------------------------------------------------


@pytest.mark.parametrize("state", ["missing", "wrong_owner"])
def test_twelve_live_sessions_are_all_closed_1001_inside_one_second(tmp_path, state):
    n = 12
    s = signer_rig(tmp_path, n)

    async def main() -> tuple[list[int | None], float]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            sockets = [await signer_connect(s, port, session, i) for i in range(n)]  # twelve devices, one session each
            make_bad(s, state)
            changed = time.monotonic()
            closes = await asyncio.gather(*(until_close(ws, limit=1.5) for ws in sockets))
            return [code for _t, code in closes], time.monotonic() - changed

    codes, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert codes == [1001] * n and elapsed < 1.0


def test_cut_all_counts_every_session_it_closed_across_devices(tmp_path):
    s = signer_rig(tmp_path, 3)

    async def main() -> tuple[int, list[int | None]]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            sockets = [await signer_connect(s, port, session, i) for i in range(3)]
            closing = [asyncio.ensure_future(until_close(ws, limit=1.0)) for ws in sockets]
            count = await s.revoker.cut_all()
            return count, [code for _t, code in await asyncio.gather(*closing)]

    assert asyncio.run(asyncio.wait_for(main(), 20)) == (3, [1001] * 3)


def test_a_flapping_file_is_two_episodes_each_cut_1001_with_its_own_alerts(tmp_path, monkeypatch):
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.05)
    s = signer_rig(tmp_path, 1)

    async def main() -> tuple[int | None, int | None, list[str], float]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            first = await signer_connect(s, port, session, 0)
            started = time.monotonic()
            make_bad(s, "malformed")
            _t, one = await until_close(first, limit=1.0)
            make_good(s)
            assert await until(lambda: s.alerts == [REGISTRY_BAD, REGISTRY_RESTORED])
            second = await signer_connect(s, port, session, 0)  # the lifted table admits again
            make_bad(s, "malformed")
            _t, two = await until_close(second, limit=1.0)
            return one, two, list(s.alerts), time.monotonic() - started

    one, two, alerts, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert (one, two) == (1001, 1001) and elapsed < 3.0
    assert alerts == [REGISTRY_BAD, REGISTRY_RESTORED, REGISTRY_BAD]  # one per episode, not one per tick


def test_cut_all_4403_is_refused_before_anything_is_held_and_the_session_stays(tmp_path):
    r = rig(tmp_path)

    async def main() -> tuple[object, bool]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            with pytest.raises(ValueError):
                r.revoker.cut_all(code=4403)
            await asyncio.sleep(0.05)
            assert r.app is not None
            return r.app[CONNECTIONS].held, ws.closed

    held, closed = asyncio.run(asyncio.wait_for(main(), 20))
    assert held is None and closed is False


def test_an_alert_callable_that_raises_does_not_stop_the_cut_or_the_lift(tmp_path):
    def boom(_kind: str) -> None:
        raise RuntimeError("alert path down")

    r = rig(tmp_path, alert=boom)

    async def main() -> tuple[int | None, bool]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            closing = asyncio.ensure_future(until_close(ws, limit=1.0))
            r.revoker.registry_state(True)
            _t, code = await closing
            r.revoker.registry_state(False)
            again = await connect(r, port, session)
            return code, not again.closed

    assert asyncio.run(asyncio.wait_for(main(), 20)) == (1001, True)


# --- a bad file during a revoke_now ----------------------------------------------------------------------------


def test_a_bad_file_between_the_revoke_flip_and_its_close_leaves_the_session_closed_4403(tmp_path):
    r = rig(tmp_path)

    async def main() -> int | None:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            closing = asyncio.ensure_future(until_close(ws, limit=1.0))
            r.revoker.flip(r.w.device.device_id)  # revoke_now's step 1
            r.revoker.registry_state(True)  # the file turns bad before step 2
            _t, code = await closing
            return code

    assert asyncio.run(asyncio.wait_for(main(), 20)) == 4403  # the connection was marked revoked first


def test_a_device_revoked_during_the_episode_gets_1001_then_the_marked_403_after_the_file_is_valid(tmp_path):
    """A known residual, pinned: the cut already took the session out of the table, so
    ``revoke_now`` finds nothing to close (``sessions_closed`` 0) and the phone saw ``1001``, not ``4403``; the
    revocation is kept, and the phone's next upgrade after the file is valid again gets the marked ``403``."""
    s = signer_rig(tmp_path, 1)
    device = s.devices[0][0]

    async def main() -> tuple[int | None, dict[str, int], int, str, bool]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            ws = await signer_connect(s, port, session, 0)
            make_bad(s, "malformed")
            _t, code = await until_close(ws, limit=1.5)  # the episode's cut
            counts = await s.revoker.revoke_now(device, "admin")  # during the episode
            make_good(s)
            assert await until(lambda: REGISTRY_RESTORED in s.alerts)
            async with session.get(f"http://127.0.0.1:{port}/ws", headers=s.headers(0)) as resp:
                answer = resp.status, await resp.text()
            kept = await until(lambda: DenyOverlay(tmp_path / "state").is_denied(device), limit=3.0)  # the 1 s retry
            return code, counts, *answer, kept

    code, counts, status, body, kept = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 1001 and counts["sessions_closed"] == 0  # pinned: no 4403 to a session the cut closed
    assert status == 403 and body == '{"error":"device_revoked"}'  # the revocation is kept: the phone wipes now
    assert kept and counts.get("overlay_failed") == 1  # the bad file failed the write; the retry persisted it


# --- the retry --------------------------------------------------------------------------------------------------


def test_close_while_a_retry_write_is_in_flight_ends_the_task_and_no_later_step_runs():
    gate, started = threading.Event(), threading.Event()
    calls: list[str] = []

    def deny(device_id: str) -> None:
        calls.append(device_id)
        if len(calls) == 1:
            raise RegistryError("revoked-local.json: cannot write it (OSError)")
        started.set()
        gate.wait(5)
        raise RegistryError("revoked-local.json: cannot write it (OSError)")

    alerts: list[str] = []
    revoker = Revoker(deny, lambda _d: True, lambda *_e: None, alert=alerts.append)
    revoker.bind(NoTable())  # type: ignore[arg-type]

    async def main() -> tuple[bool, list[float], int]:
        steps = Steps()
        revoker.sleep = steps.sleep
        await revoker.revoke_now(A, "admin")
        assert await until(lambda: steps.waits == [1.0])
        steps.release()
        assert await until(started.is_set)  # the retry's deny runs in the worker thread
        task = revoker._retries[A]
        revoker.close()
        gate.set()
        await asyncio.sleep(0.1)
        return task.done(), list(steps.waits), len(calls)

    done, waits, tried = asyncio.run(asyncio.wait_for(main(), 20))
    assert done and waits == [1.0] and tried == 2 and alerts == [OVERLAY_WRITE_FAILED]
    assert not revoker._retries


def test_a_revoke_in_flight_at_close_leaves_no_retry_task_behind(caplog):
    """``close()`` sets a closed flag, so the retry a run still in flight would
    start afterwards is not started; its id is named in the shutdown WARNING instead."""
    gate, started = threading.Event(), threading.Event()

    def deny(_device_id: str) -> None:
        started.set()
        gate.wait(5)
        raise RegistryError("revoked-local.json: cannot write it (OSError)")

    revoker = Revoker(deny, lambda _d: True, lambda *_e: None, alert=lambda _k: None)
    revoker.bind(NoTable())  # type: ignore[arg-type]

    async def main() -> int:
        revoker.sleep = Steps().sleep
        run = asyncio.ensure_future(revoker.revoke_now(A, "admin"))
        assert await until(started.is_set)
        revoker.close()
        gate.set()
        await run
        left = len(revoker._retries)
        for task in revoker._retries.values():  # the test's own cleanup
            task.cancel()
        await asyncio.sleep(0)
        return left

    assert asyncio.run(asyncio.wait_for(main(), 20)) == 0
    assert f"shutdown drops the overlay retry (deviceIds={A})" in caplog.text


# --- the episode's end: only a read that succeeds ends it -------------------------------------------------------


def test_the_episode_does_not_end_while_the_reader_still_refuses_after_the_stat_returns(tmp_path, monkeypatch):
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.05)
    s = signer_rig(tmp_path, 1)
    public = s.target.parent
    mode = os.stat(public).st_mode & 0o777

    async def main() -> tuple[list[str], bool, int | None]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            ws = await signer_connect(s, port, session, 0)
            os.chmod(public, 0o000)  # the file cannot be stat'ed: an episode, the cut
            try:
                _t, code = await until_close(ws, limit=1.5)
                assert await until(lambda: s.alerts == [REGISTRY_BAD])
            finally:
                os.chmod(public, 0o777)  # noqa: S103 - loose: the reader refuses the directory; the file stat is the old one
            await asyncio.sleep(0.4)
            try:
                s.registry.list()
                refuses = False
            except RegistryError:
                refuses = True
            finally:
                os.chmod(public, mode)
            return list(s.alerts), refuses, code

    alerts, refuses, code = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 1001 and refuses  # holds today: the cut, and the reader's refusal
    assert alerts == [REGISTRY_BAD]  # no false registry_restored while the reader refuses
