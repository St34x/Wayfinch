# SPDX-License-Identifier: Apache-2.0
"""``revoke_now`` retries a failed overlay write itself (T1.63a acceptance line 8, built in T1.63c): the session is
closed ``4403`` at once, one alert ``overlay_write_failed`` per episode (the kind only), and the ``Revoker`` runs
``deny`` again for the same id after 1 s, 5 s, 30 s, then every 60 s until it persists; nobody calls ``deny`` again.
The backoff runs on an injected sleep the test releases step by step (no real wait).
"""

from __future__ import annotations

import asyncio
import logging
import os
import time
from collections.abc import Callable

import aiohttp
from revoke_helpers import connect, rig, served, until_close

from glasses.registry_parse import RegistryError
from glasses.registry_signer_file import DenyOverlay
from glasses.revoke import OVERLAY_WRITE_FAILED, Revoker

A, B, C = "a" * 16, "b" * 16, "c" * 16


class Steps:
    """The retry's sleep: records each wait and returns only when the test releases one."""

    def __init__(self) -> None:
        self.waits: list[float] = []
        self._go: asyncio.Queue[None] = asyncio.Queue()

    async def sleep(self, delay: float) -> None:
        self.waits.append(delay)
        await self._go.get()

    def release(self, n: int = 1) -> None:
        for _ in range(n):
            self._go.put_nowait(None)


class Table:
    def halt(self, device_id: str) -> None:
        del device_id

    async def close_device(self, device_id: str, code: int) -> bool:
        del device_id, code
        return False


async def until(done: Callable[[], bool], limit: float = 1.0) -> bool:
    deadline = time.monotonic() + limit
    while not done() and time.monotonic() < deadline:
        await asyncio.sleep(0.005)
    return done()


def test_a_read_only_state_dir_is_4403_one_alert_no_entry_then_the_retry_writes_it_without_another_deny(tmp_path):
    state = tmp_path / "overlay"
    state.mkdir(mode=0o700)
    overlay = DenyOverlay(state)
    calls: list[str] = []

    def deny(device_id: str) -> None:
        calls.append(device_id)
        overlay.deny(device_id)

    alerts: list[str] = []
    r = rig(tmp_path, deny=deny, alert=alerts.append)
    device = r.w.device.device_id

    async def main() -> tuple[dict[str, int], int | None, bool, list[float], dict[str, int]]:
        steps = Steps()
        r.revoker.sleep = steps.sleep
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            os.chmod(state, 0o500)  # read-only: the overlay write fails
            try:
                closing = asyncio.ensure_future(until_close(ws, limit=1.0))  # the client answers the close handshake
                counts = await r.revoker.revoke_now(device, "admin")
                _types, code = await closing
                absent = not DenyOverlay(state).is_denied(device)
                assert await until(lambda: steps.waits == [1.0])
                steps.release()  # the 1 s step: still read-only, the retry fails
                assert await until(lambda: steps.waits == [1.0, 5.0])
            finally:
                os.chmod(state, 0o700)
            steps.release()  # the 5 s step: writable now
            assert await until(lambda: not r.revoker._retries)
            again = await r.revoker.revoke_now(device, "admin")  # the admin socket's answer to a second ask
            return counts, code, absent, list(steps.waits), again

    counts, code, absent, waits, again = asyncio.run(asyncio.wait_for(main(), 20))
    assert counts == {"sessions_closed": 1, "overlay_failed": 1} and code == 4403 and absent
    assert alerts == [OVERLAY_WRITE_FAILED] and waits == [1.0, 5.0]
    assert calls == [device] * 3  # revoke_now's write, then the retry's two: no deny from outside
    assert DenyOverlay(state).is_denied(device)  # a new instance over the dir denies the id
    assert again == {"sessions_closed": 1}  # persisted: no overlay_failed in later answers


def test_the_retry_backs_off_1_5_30_then_every_60_s_and_close_stops_it():
    calls: list[str] = []

    def deny(device_id: str) -> None:
        calls.append(device_id)
        raise RegistryError("revoked-local.json: cannot write it (OSError)")

    alerts: list[str] = []
    revoker = Revoker(deny, lambda _d: True, lambda *_entry: None, alert=alerts.append)
    revoker.bind(Table())  # type: ignore[arg-type]

    async def main() -> tuple[list[float], int, int]:
        steps = Steps()
        revoker.sleep = steps.sleep
        await revoker.revoke_now(A, "admin")
        for n in range(1, 6):
            assert await until(lambda n=n: len(steps.waits) == n)
            steps.release()
        assert await until(lambda: len(steps.waits) == 6)
        tried = len(calls)
        revoker.close()
        steps.release()
        await asyncio.sleep(0.05)
        return list(steps.waits), tried, len(calls)

    waits, tried, after_close = asyncio.run(asyncio.wait_for(main(), 20))
    assert waits == [1.0, 5.0, 30.0, 60.0, 60.0, 60.0] and tried == after_close == 6
    assert alerts == [OVERLAY_WRITE_FAILED]  # five failed retries are still one episode


def test_one_alert_per_failed_write_episode_across_ids():
    fails = [True]

    def deny(_device_id: str) -> None:
        if fails[0]:
            raise RegistryError("revoked-local.json: cannot write it (OSError)")

    alerts: list[str] = []
    revoker = Revoker(deny, lambda _d: True, lambda *_entry: None, alert=alerts.append)
    revoker.bind(Table())  # type: ignore[arg-type]

    async def main() -> tuple[list[str], list[str]]:
        steps = Steps()
        revoker.sleep = steps.sleep
        await revoker.revoke_now(A, "admin")
        await revoker.revoke_now(B, "admin")  # a second failure while A's retry runs: the same episode
        during = list(alerts)
        fails[0] = False
        steps.release(2)
        assert await until(lambda: not revoker._retries)
        fails[0] = True
        await revoker.revoke_now(C, "admin")  # after both persisted: a new episode
        revoker.close()
        return during, list(alerts)

    during, alerts_after = asyncio.run(asyncio.wait_for(main(), 20))
    assert during == [OVERLAY_WRITE_FAILED] and alerts_after == [OVERLAY_WRITE_FAILED, OVERLAY_WRITE_FAILED]


def test_close_names_the_dropped_retries_in_one_warning_line(caplog):
    def deny(_device_id: str) -> None:
        raise RegistryError("revoked-local.json: cannot write it (OSError)")

    revoker = Revoker(deny, lambda _d: True, lambda *_entry: None, alert=lambda _k: None)
    revoker.bind(Table())  # type: ignore[arg-type]

    async def main() -> None:
        revoker.sleep = Steps().sleep
        await revoker.revoke_now(B, "admin")
        await revoker.revoke_now(A, "admin")
        with caplog.at_level(logging.WARNING, logger="glasses.revoke"):
            revoker.close()
            revoker.close()  # nothing left: no second line

    asyncio.run(asyncio.wait_for(main(), 20))
    dropped = [r.getMessage() for r in caplog.records if "shutdown" in r.getMessage()]
    assert dropped == [f"glasses revoke: shutdown drops the overlay retry (deviceIds={A},{B}); run revoke again"]
    assert [r.levelno for r in caplog.records if "shutdown" in r.getMessage()] == [logging.WARNING]
