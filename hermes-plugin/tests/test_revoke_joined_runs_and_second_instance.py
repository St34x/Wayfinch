# SPDX-License-Identifier: Apache-2.0
"""Revocation cut (T1.63a), runs that share one id: concurrent asks while the disk fails are one cut
and one audit entry and each answers the failed write; a later ask retries once and confirms; a joiner of a run that
the shutdown cancels is not itself cancelled; ids the plugin does not hold never grow the revoked set; a second plugin
instance on the same state dir leaves the first one's admin socket alone (adapter level).
"""

from __future__ import annotations

import asyncio
import os
import socket
from pathlib import Path

import pytest
from edge_helpers import other_user, short_dir

from glasses import edge_auth
from glasses.admin_protocol import SOCKET_NAME
from glasses.admin_socket import AdminSocket, AdminSocketError
from glasses.revoke import Revoker

from test_adapter import adapter_module, new_adapter  # noqa: F401 - the fixture is used by name

DEVICE = "0123456789abcdef"


class Table:
    def __init__(self, *live: str, gate: asyncio.Event | None = None) -> None:
        self.live, self.closed, self.gate = set(live), [], gate

    def halt(self, device_id: str) -> bool:
        return device_id in self.live

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        if self.gate is not None:
            await self.gate.wait()
        return device_id in self.live


def test_three_asks_while_the_disk_fails_are_one_cut_one_audit_each_says_overlay_failed_then_one_retry_confirms():
    fails = [True]
    denied: list[str] = []
    audits: list[dict[str, int]] = []

    def deny(device_id: str) -> None:
        if fails[0]:
            raise OSError("disk full")
        denied.append(device_id)

    revoker = Revoker(deny, lambda _d: True, lambda _d, _why, counts: audits.append(dict(counts)))
    table = Table(DEVICE)
    revoker.bind(table)

    async def main() -> tuple[list[dict[str, int]], dict[str, int], dict[str, int]]:
        failed = await asyncio.gather(*(revoker.revoke_now(DEVICE, "admin") for _ in range(3)))
        fails[0] = False
        return list(failed), await revoker.revoke_now(DEVICE, "admin"), await revoker.revoke_now(DEVICE, "admin")

    failed, retried, after = asyncio.run(asyncio.wait_for(main(), 10))
    assert failed == [{"sessions_closed": 1, "overlay_failed": 1}] * 3
    assert retried == after == {"sessions_closed": 1}
    assert denied == [DEVICE] and table.closed == [(DEVICE, 4403)] and len(audits) == 1


def test_a_joiner_of_a_run_the_shutdown_cancels_is_not_cancelled_with_it():
    """The first run is cancelled (the gateway stops while the close is pending); the second ask joined it and is
    still alive: it must get an answer (the cut run again), not the first run's ``CancelledError``."""
    revoker = Revoker(lambda _d: None, lambda _d: True, lambda _d, _why, _counts: None)

    async def main() -> tuple[bool, bool, dict[str, int] | None]:
        gate = asyncio.Event()
        revoker.bind(Table(DEVICE, gate=gate))
        first = asyncio.ensure_future(revoker.revoke_now(DEVICE, "registry"))
        await asyncio.sleep(0.05)
        second = asyncio.ensure_future(revoker.revoke_now(DEVICE, "admin"))
        await asyncio.sleep(0.05)
        first.cancel()
        gate.set()
        await asyncio.wait((second,), timeout=3)
        answer = second.result() if second.done() and not second.cancelled() else None
        return first.cancelled(), second.cancelled(), answer

    first_cancelled, second_cancelled, answer = asyncio.run(asyncio.wait_for(main(), 10))
    assert first_cancelled is True
    assert second_cancelled is False and answer is not None and answer["sessions_closed"] == 1


def test_two_hundred_ids_the_plugin_does_not_hold_leave_no_revoked_id_and_one_audit_entry_each():
    audits: list[tuple[str, dict[str, int]]] = []
    denied: list[str] = []
    revoker = Revoker(denied.append, lambda _d: False, lambda d, _why, counts: audits.append((d, dict(counts))))
    revoker.bind(Table())
    ids = [f"{n:016x}" for n in range(200)]

    async def main() -> list[dict[str, int]]:
        return list(await asyncio.gather(*(revoker.revoke_now(device, "admin") for device in ids)))

    answers = asyncio.run(asyncio.wait_for(main(), 20))
    assert answers == [{"sessions_closed": 0}] * 200
    assert denied == [] and revoker.count == 0 and not any(revoker.is_revoked(device) for device in ids)
    assert sorted(device for device, _counts in audits) == ids


def _talk(path: Path, data: bytes) -> bytes:
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(5)
        client.connect(str(path))
        client.sendall(data)
        client.shutdown(socket.SHUT_WR)
        out = b""
        while chunk := client.recv(65536):
            out += chunk
        return out


def _extra(sock: Path, state: Path, tmp_path: Path) -> dict[str, object]:
    user = other_user().pw_name
    signer = {"user": user, "public_dir": str(tmp_path / "pub"), "socket": "/run/device-signer/signer.sock"}
    return {"edge": {"socket": str(sock), "user": user}, "signer": signer, "state_dir": str(state)}


def test_a_second_plugin_instance_on_the_same_state_dir_runs_without_a_socket_and_leaves_the_first_ones_alone(
    adapter_module,  # noqa: F811 - the fixture, by name
    tmp_path,
    monkeypatch,
    caplog,
):
    monkeypatch.setattr(edge_auth, "peer_uid", lambda _transport: other_user().pw_uid)
    status = b'{"op":"status","v":1}\n'
    with short_dir() as d:
        state = d / "st"
        admin_path = state / SOCKET_NAME
        first = new_adapter(adapter_module, _extra(d / "edge1.sock", state, tmp_path))
        second = new_adapter(adapter_module, _extra(d / "edge2.sock", state, tmp_path))

        async def run() -> tuple[bool, bool, bytes, bytes, bool, bool]:
            assert await first.connect() is True
            inode = os.lstat(admin_path).st_ino
            with caplog.at_level("WARNING"):
                second_up = await second.connect()
            same = os.lstat(admin_path).st_ino == inode
            before = await asyncio.to_thread(_talk, admin_path, status)
            await second.disconnect()  # must not remove the first instance's socket
            after = await asyncio.to_thread(_talk, admin_path, status)
            await first.disconnect()
            return second_up, same, before, after, admin_path.exists(), first.fatal_errors == []

        second_up, same, before, after, left, clean = asyncio.run(run())
    warnings = [r.getMessage() for r in caplog.records if "admin socket not started" in r.getMessage()]
    assert second_up is True and same is True and clean is True
    assert before == after == b'{"v":1,"ok":true,"counts":{"revoked_now":0}}\n'
    assert warnings == ["glasses adapter: admin socket not started (AdminSocketError)"]
    assert left is False  # the first instance's disconnect removed its own socket


def _fill_backlog(path: Path) -> tuple[socket.socket, list[socket.socket]]:
    """A listening socket nobody accepts from, and the clients that filled its backlog (the last connect is EAGAIN)."""
    server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    server.bind(str(path))
    server.listen(0)
    clients: list[socket.socket] = []
    for _ in range(16):
        client = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        client.setblocking(False)
        clients.append(client)
        try:
            client.connect(str(path))
        except BlockingIOError:
            break
    else:
        pytest.skip("the backlog never filled")
    return server, clients


def test_a_socket_whose_backlog_is_full_is_live_not_stale_and_is_left_in_place():
    """A non-blocking connect to a full backlog is ``EAGAIN``, not a refusal: the socket is served by a live process
    that is only busy, so a second ``start()`` refuses it and removes nothing."""
    with short_dir() as d:
        path = d / SOCKET_NAME
        server, clients = _fill_backlog(path)
        try:
            os.chmod(d, 0o700)
            second = AdminSocket(d, lambda _d: asyncio.sleep(0, {"sessions_closed": 0}), lambda: {"revoked_now": 0})
            with pytest.raises(AdminSocketError, match="another instance"):
                asyncio.run(second.start())
            kept = path.exists()
        finally:
            for client in clients:
                client.close()
            server.close()
            path.unlink(missing_ok=True)
    assert kept is True
