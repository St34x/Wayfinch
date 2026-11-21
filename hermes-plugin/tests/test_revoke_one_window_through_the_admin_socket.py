# SPDX-License-Identifier: Apache-2.0
"""Revocation cut (T1.63a), end to end: the hooks share ONE timeout window (all started before any
finishes; fourteen hanging hooks cost one window; the session is cut before the window ends; a second ask during the
window joins the first run), and a failed overlay write is answered ``not_persisted`` through the documented CLI, a
real subprocess against the real admin socket, then confirmed by a second run of the same command.
"""

from __future__ import annotations

import asyncio
import os
import shutil
import sys
import tempfile
import time
from collections.abc import Iterator
from pathlib import Path

import aiohttp
import pytest
from revoke_helpers import connect, rig, served, until_close

from glasses import revoke
from glasses.admin_protocol import SOCKET_NAME, revoke_request
from glasses.admin_socket import AdminSocket
from glasses.revoke import MAX_HOOKS, Revoker

PLUGIN_DIR = Path(__file__).resolve().parents[1]
DEVICE = "0123456789abcdef"


class Table:
    def __init__(self, *live: str) -> None:
        self.live, self.closed = set(live), []

    def halt(self, device_id: str) -> bool:
        return device_id in self.live

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        return device_id in self.live


@pytest.fixture
def short() -> Iterator[Path]:
    root = Path(tempfile.mkdtemp(prefix="qa-w-"))  # short: an AF_UNIX path has at most 107 bytes
    try:
        yield root
    finally:
        shutil.rmtree(root, ignore_errors=True)


def _state(short: Path) -> Path:
    state = short / "state"
    state.mkdir(mode=0o700)
    os.chmod(state, 0o700)
    return state


async def _ask(path: Path, line: bytes) -> bytes:
    reader, writer = await asyncio.open_unix_connection(str(path))
    writer.write(line)
    await writer.drain()
    answer = await reader.read()
    writer.close()
    return answer


def test_every_hook_is_started_before_any_hook_finishes_so_one_window_covers_them_all(monkeypatch):
    """A barrier: each hook returns only when all hooks have started. Run one after another, the first would wait
    for the others until the window ends and lose its count; started together, every count arrives at once."""
    monkeypatch.setattr(revoke, "HOOK_TIMEOUT_S", 0.3)
    started: list[str] = []
    audits: list[dict[str, int]] = []
    revoker = Revoker(lambda _d: None, lambda _d: True, lambda _d, _why, counts: audits.append(dict(counts)))
    revoker.bind(Table(DEVICE))
    names = [f"hook_{n}" for n in range(MAX_HOOKS)]
    gate: list[asyncio.Event] = []

    def make(name: str):
        async def hook(_device_id: str) -> dict[str, int]:
            started.append(name)
            if len(started) == len(names):
                gate[0].set()
            await gate[0].wait()
            return {name: 1}

        return hook

    for name in names:
        revoker.on_revoke(name, make(name))

    async def main() -> tuple[dict[str, int], float]:
        gate.append(asyncio.Event())
        t0 = time.monotonic()
        counts = await revoker.revoke_now(DEVICE, "admin")
        return counts, time.monotonic() - t0

    counts, took = asyncio.run(asyncio.wait_for(main(), 5))
    assert started == names  # started in registration order
    assert counts == {**{name: 1 for name in names}, "sessions_closed": 1}
    assert took < 0.3 and audits == [counts]


def test_fourteen_hanging_hooks_cost_one_window_the_session_is_cut_before_it_and_a_second_ask_joins(
    short, tmp_path, monkeypatch
):
    monkeypatch.setattr(revoke, "HOOK_TIMEOUT_S", 0.4)
    r = rig(tmp_path)
    device = r.w.device.device_id
    state = _state(short)
    calls: list[str] = []

    def make(name: str):
        async def hook(_device_id: str) -> dict[str, int]:
            calls.append(name)
            await asyncio.sleep(30)
            return {name: 1}

        return hook

    for n in range(MAX_HOOKS):
        r.revoker.on_revoke(f"hang_{n}", make(f"hang_{n}"))

    async def main() -> tuple[int | None, float, list[bytes], float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            sock = AdminSocket(state, lambda d: r.revoker.revoke_now(d, "admin"), lambda: {"revoked_now": 0})
            await sock.start()
            try:
                ws = await connect(r, port, session)
                started = time.monotonic()
                line = revoke_request(device)
                asks = [asyncio.ensure_future(_ask(state / SOCKET_NAME, line)) for _ in range(2)]
                _types, code = await until_close(ws, limit=3.0)
                closed_at = time.monotonic() - started
                answers = list(await asyncio.gather(*asks))
                return code, closed_at, answers, time.monotonic() - started
            finally:
                await sock.close()

    code, closed_at, answers, took = asyncio.run(asyncio.wait_for(main(), 30))
    ok = f'{{"v":1,"ok":true,"deviceId":"{device}","counts":{{"sessions_closed":1}}}}\n'.encode()
    assert code == 4403 and closed_at < 0.4, (code, closed_at)  # the cut does not wait for the hooks
    assert answers == [ok, ok]
    assert 0.4 <= took < 1.5, took  # one window, not fourteen
    assert sorted(calls) == sorted(f"hang_{n}" for n in range(MAX_HOOKS))  # each hook ran once for two asks
    assert len(r.audits) == 1 and r.audits[0][1] == "admin"


async def _cli(short: Path, state: Path, device: str) -> tuple[int, str]:
    """``python -m glasses.admin revoke DEVICE`` as docs/admin-cli.md documents it: exit status and output."""
    config = short / "config.yaml"
    config.write_text(
        "gateway:\n  platforms:\n    glasses:\n      extra:\n"
        f"        state_dir: {state}\n"
        f"        signer:\n          socket: {short}/no-signer.sock\n          user: nobody\n",
        encoding="utf-8",
    )
    env = {"PYTHONPATH": str(PLUGIN_DIR), "PATH": os.environ.get("PATH", ""), "HOME": str(short)}
    proc = await asyncio.create_subprocess_exec(
        sys.executable,
        "-m",
        "glasses.admin",
        "revoke",
        device,
        "--config",
        str(config),
        "--hermes-home",
        str(short),
        env=env,
        cwd=str(short),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.STDOUT,
    )
    out, _ = await proc.communicate()
    return proc.returncode or 0, out.decode()


def test_the_cli_reports_not_persisted_with_exit_1_and_a_second_run_confirms_with_one_audit_entry(short, tmp_path):
    fails = [True]
    denied: list[str] = []

    def deny(device_id: str) -> None:
        if fails[0]:
            raise OSError("disk full")
        denied.append(device_id)

    r = rig(tmp_path, deny=deny)
    device = r.w.device.device_id
    state = _state(short)

    async def run_cli() -> tuple[int, str]:
        return await _cli(short, state, device)

    async def main() -> tuple[tuple[int, str], int | None, tuple[int, str]]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            sock = AdminSocket(state, lambda d: r.revoker.revoke_now(d, "admin"), lambda: {"revoked_now": 0})
            await sock.start()
            try:
                ws = await connect(r, port, session)
                reading = asyncio.ensure_future(until_close(ws, limit=8.0))  # the device keeps reading its socket
                first = await run_cli()
                _types, code = await reading
                fails[0] = False
                return first, code, await run_cli()
            finally:
                await sock.close()

    (status1, out1), code, (status2, out2) = asyncio.run(asyncio.wait_for(main(), 60))
    assert code == 4403  # the session was cut by the first run although the record was not written
    assert status1 == 1 and "could not write its deny record; run revoke again" in out1, out1
    assert "live cut confirmed" not in out1
    assert f"plugin: live cut confirmed for {device} (sessions_closed=1)" in out2, out2
    assert status2 == 1  # no signer in this rig: its leg is not confirmed, the plugin leg is
    assert denied == [device] and len(r.audits) == 1
