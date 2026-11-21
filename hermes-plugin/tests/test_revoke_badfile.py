# SPDX-License-Identifier: Apache-2.0
"""A bad published ``devices.json`` cuts every live session (T1.63a acceptance line 5, built in T1.63c), on the aiohttp
test server with fake devices and a scratch signer dir read by the real read-only reader behind the deny overlay:
for each of the five bad states every live session is closed ``1001`` (never ``4403``: the phone wipes on it) within
the 1 s bound and the alert is raised once; an upgrade meanwhile is never served ``101`` but answered ``503`` with
``Retry-After`` (the phone backs off and reconnects; a ``401`` would send it to re-enrol); a session that reaches
``admit`` while the cut holds is closed at once; five bad watch ticks are still one alert; a valid file restores
authentication with the overlay applied.
"""

from __future__ import annotations

import asyncio
import os
import time
from collections.abc import Callable
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import aiohttp
import pytest
from revoke_helpers import (
    connect,
    make_bad,
    make_good,
    rig,
    served,
    signer_answer,
    signer_connect,
    signer_rig,
    signer_served,
    signer_status,
    until_close,
)
from revoked_ids_helpers import FakeFile

from glasses import revoked_ids
from glasses.revoke import REGISTRY_BAD, REGISTRY_RESTORED
from glasses.revoked_ids import RevokedIds

BAD_STATES = ["missing", "unreadable", "malformed", "wrong_owner", "loose_mode"]
N = 3


async def until(done: Callable[[], bool], limit: float = 1.0) -> bool:
    deadline = time.monotonic() + limit
    while not done() and time.monotonic() < deadline:
        await asyncio.sleep(0.005)
    return done()


@pytest.mark.parametrize("state", BAD_STATES)
def test_a_bad_published_file_closes_every_live_session_1001_within_one_second_with_one_alert(tmp_path, state):
    s = signer_rig(tmp_path, N)

    async def main() -> tuple[list[int | None], float, tuple[int, str | None], list[str]]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            sockets = [await signer_connect(s, port, session, i) for i in range(N)]
            make_bad(s, state)
            changed = time.monotonic()
            closes = await asyncio.gather(*(until_close(ws, limit=1.5) for ws in sockets))
            elapsed = time.monotonic() - changed
            status = await signer_answer(s, port, session, 0)  # a reconnect while the file stays bad
            return [code for _types, code in closes], elapsed, status, list(s.alerts)

    codes, elapsed, status, alerts = asyncio.run(asyncio.wait_for(main(), 20))
    assert codes == [1001] * N and elapsed < 1.0  # every session, the going-away code, never 4403
    assert status == (503, "5") and alerts == [REGISTRY_BAD]  # 503 + Retry-After: the phone backs off (401: re-enrol)


def test_five_bad_ticks_are_one_alert_and_a_valid_file_restores_with_the_deny_overlay_applied(tmp_path, monkeypatch):
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.05)  # a watch tick every 50 ms
    monkeypatch.setattr(revoked_ids, "RETRY_S", 0.05)  # and a re-read of the bad file at every tick
    s = signer_rig(tmp_path, 2)
    s.overlay.deny(s.devices[1][0])  # revoked-local.json holds device 1

    async def main() -> tuple[int | None, list[tuple[int, str | None]], list[str], list[str], int, int]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            ws = await signer_connect(s, port, session, 0)
            make_bad(s, "malformed")
            _types, code = await until_close(ws, limit=1.5)
            first = s.reads[0]
            for state in ("loose_mode", "missing", "malformed"):  # other bad versions inside the same episode
                await asyncio.sleep(0.1)
                make_bad(s, state)
            assert await until(lambda: s.reads[0] >= first + 5)
            statuses = [await signer_answer(s, port, session, 0) for _ in range(2)]
            bad_alerts = list(s.alerts)
            make_good(s)
            assert await until(lambda: len(s.alerts) == 2)
            back = await signer_connect(s, port, session, 0)  # authenticates again
            denied = await signer_status(s, port, session, 1)
            await asyncio.sleep(0.2)  # four more ticks with the good file
            alive = not back.closed
            await back.close()
            return code, statuses, bad_alerts, list(s.alerts), denied, int(alive)

    code, statuses, bad_alerts, alerts, denied, alive = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 1001 and statuses == [(503, "5")] * 2
    assert bad_alerts == [REGISTRY_BAD] and alerts == [REGISTRY_BAD, REGISTRY_RESTORED]
    assert denied == 403 and alive == 1  # the overlay applies; the restored session is not cut again


def test_a_session_admitted_while_the_cut_holds_is_closed_1001_and_the_lifted_table_admits_again(tmp_path):
    """The window between ``authenticate`` and ``admit``: this upgrade's check passed (the plain rig's check never
    reads a file), the episode starts, the WebSocket is admitted: closed at once, no frame served."""
    alerts: list[str] = []
    r = rig(tmp_path, alert=alerts.append)

    async def main() -> tuple[int | None, list[str], bool]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            r.revoker.registry_state(True)
            held = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=r.w.headers())
            types, code = await until_close(held, limit=1.0)
            r.revoker.registry_state(False)
            ws = await connect(r, port, session)  # welcomed: the table admits again
            served_again = not ws.closed
            await ws.close()
            return code, types, served_again

    code, types, served_again = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 1001 and types == [] and served_again
    assert alerts == [REGISTRY_BAD, REGISTRY_RESTORED]


def test_cut_all_answers_the_count_it_closed_and_refuses_4403(tmp_path):
    r = rig(tmp_path)

    async def main() -> tuple[int, int | None]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            ws = await connect(r, port, session)
            with pytest.raises(ValueError, match="4403"):
                r.revoker.cut_all(4403)
            closing = asyncio.ensure_future(until_close(ws, limit=1.0))  # the client answers the close handshake
            count = await r.revoker.cut_all()
            _types, code = await closing
            return count, code

    assert asyncio.run(asyncio.wait_for(main(), 20)) == (1, 1001)


def test_an_episode_of_a_failing_stat_ends_only_on_a_read_once_the_stat_is_back(tmp_path, monkeypatch):
    """A directory that cannot be searched for a while: the stat fails (an episode, the cut), then returns to the
    same file version; the episode ends (the hold is lifted) only after that version was read again."""
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.02)
    f = FakeFile(tmp_path / "devices.json")
    ids = RevokedIds(f.path, f.read)
    stat = {"fails": False}
    real_key = revoked_ids._key
    monkeypatch.setattr(revoked_ids, "_key", lambda path: None if stat["fails"] else real_key(path))
    told: list[bool] = []

    async def no_cut(_device_id: str, _code: int) -> bool:
        return False

    async def main() -> tuple[list[bool], list[bool], int]:
        await ids.load()
        ids.bind(no_cut, lambda _id: None, told.append)
        stat["fails"] = True
        assert await until(lambda: told == [True])
        during = list(told)
        stat["fails"] = False
        assert await until(lambda: told == [True, False])
        await asyncio.sleep(0.1)  # five more ticks: no further call
        ids.close()
        return during, list(told), f.reads

    during, told_after, reads = asyncio.run(asyncio.wait_for(main(), 20))
    assert during == [True] and told_after == [True, False] and reads == 3  # load, stat-less read, the ending read


@pytest.mark.parametrize("bit", [0o020, 0o002], ids=["g+w", "o+w"])
def test_a_signer_dir_turned_group_or_other_writable_with_the_file_untouched_cuts_every_session_1001_with_one_alert(
    tmp_path, bit
):
    """SEC F5 of T1.63c: the directory's mode, owner and ctime are in the version key, so a ``chmod g+w`` or
    ``o+w`` of the signer dir alone (``devices.json`` not touched) is a new version: the re-read is refused and the
    episode starts."""
    s = signer_rig(tmp_path, N)
    public = s.target.parent
    mode = os.stat(public).st_mode & 0o777
    before = os.stat(s.target)

    async def main() -> tuple[list[int | None], float, list[str]]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            sockets = [await signer_connect(s, port, session, i) for i in range(N)]
            os.chmod(public, mode | bit)  # group- or other-writable: the reader refuses the directory
            try:
                changed = time.monotonic()
                closes = await asyncio.gather(*(until_close(ws, limit=1.5) for ws in sockets))
                elapsed = time.monotonic() - changed
                await asyncio.sleep(0.2)  # more poll ticks: still the one alert
            finally:
                os.chmod(public, mode)
            return [code for _types, code in closes], elapsed, list(s.alerts)

    codes, elapsed, alerts = asyncio.run(asyncio.wait_for(main(), 20))
    after = os.stat(s.target)
    assert (after.st_ino, after.st_ctime_ns) == (before.st_ino, before.st_ctime_ns)  # devices.json never touched
    assert codes == [1001] * N and elapsed < 1.0  # the T1.63c bound; the going-away code, never 4403
    assert alerts == [REGISTRY_BAD]


@pytest.mark.parametrize("flip", [0o020, 0o002, 0o040, 0o001], ids=["g+w", "o+w", "g+r", "o+x"])
def test_a_signer_dir_mode_change_alone_is_a_new_version_even_with_the_dir_ctime_held(tmp_path, monkeypatch, flip):
    """The mode part of the key on its own: the dir's ``lstat`` reports a held ctime, so only ``st_mode`` can tell the
    two versions apart. Every mode change is a new version (read again), whether the reader then refuses it or not."""
    public = tmp_path / "public"
    public.mkdir()
    os.chmod(public, 0o700)
    target = public / "devices.json"
    target.write_bytes(b"{}")
    real_lstat = os.lstat
    held = real_lstat(public).st_ctime_ns

    def lstat(path: Any) -> Any:
        st = real_lstat(path)
        return SimpleNamespace(st_mode=st.st_mode, st_uid=st.st_uid, st_ctime_ns=held) if Path(path) == public else st

    monkeypatch.setattr(revoked_ids.os, "lstat", lstat)
    before = revoked_ids._key(target)
    assert before is not None and revoked_ids._key(target) == before  # unchanged: the same version
    os.chmod(public, 0o700 ^ flip)
    assert revoked_ids._key(target) != before
