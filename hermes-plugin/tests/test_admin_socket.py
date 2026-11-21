# SPDX-License-Identifier: Apache-2.0
"""The admin socket ``$state_dir/admin.sock`` (T1.63a): 0600 bound under umask 077 in the 0700 state dir, the wire
format of ``admin_protocol`` (one contract test with the real ``admin_devices.call_admin_socket``), a revoke from a
subprocess closing the device's session ``4403`` within 1 s, SAT-CA-56 and SAT-CA-57.

Security acceptance (numbered for the Security gate): T1.63a-SEC-01 a wrong peer uid gets no reply and revokes
nothing; T1.63a-SEC-02 a symlink (or any non-socket) at the socket path is refused and left untouched; T1.63a-SEC-03
an unknown id through the socket: ``ok`` with zero counts, no overlay write. SEC-04 (revoke during connect) and SEC-05
(double revoke) are in ``test_revoke.py`` / ``test_revoke_hooks.py``."""

from __future__ import annotations

import asyncio
import json
import os
import shutil
import socket
import stat
import sys
import tempfile
import time
from collections.abc import Iterator
from pathlib import Path
from typing import Any

import aiohttp
import pytest
from revoke_helpers import connect, rig, served, until_close

from glasses import admin_socket
from glasses.admin_devices import call_admin_socket
from glasses.admin_protocol import REQUEST_CAP, SOCKET_NAME, revoke_request
from glasses.admin_socket import AdminSocket, AdminSocketError

OTHER = "fedcba9876543210"


@pytest.fixture
def short(tmp_path: Path) -> Iterator[Path]:
    """A short 0700 directory (an AF_UNIX path has at most 107 bytes; ``tmp_path`` is longer), removed afterwards."""
    state = Path(tempfile.mkdtemp(prefix="as-"))
    try:
        yield state
    finally:
        shutil.rmtree(state, ignore_errors=True)


def _state(short: Path) -> Path:
    state = short / "s"
    state.mkdir(mode=0o700)
    os.chmod(state, 0o700)
    return state


def _exchange(path: Path, data: bytes, shut: bool = True) -> bytes:
    """Send *data* and read to EOF. A server that closes before reading (a refused peer) can break the send; what it
    wrote before its close is still read (the race is the client's, not a failure of the server)."""
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(3)
        sock.connect(str(path))
        try:
            sock.sendall(data)
            if shut:
                sock.shutdown(socket.SHUT_WR)
        except (BrokenPipeError, ConnectionResetError):
            pass  # the server closed first: read what it sent, if anything
        chunks = []
        try:
            while chunk := sock.recv(65536):
                chunks.append(chunk)
        except (TimeoutError, ConnectionResetError):
            pass
        return b"".join(chunks)


class Calls:
    def __init__(self) -> None:
        self.revoked: list[str] = []

    async def revoke(self, device_id: str) -> dict[str, int]:
        self.revoked.append(device_id)
        return {"sessions_closed": 0}

    def status(self) -> dict[str, int]:
        return {"revoked_now": len(self.revoked)}


async def _with_socket(state: Path, calls: Calls, *exchanges: bytes) -> list[bytes]:
    sock = AdminSocket(state, calls.revoke, calls.status)
    await sock.start()
    try:
        return [await asyncio.to_thread(_exchange, state / SOCKET_NAME, data) for data in exchanges]
    finally:
        await sock.close()


def test_the_socket_is_0600_bound_under_umask_077_and_removed_at_close(short, tmp_path, monkeypatch):
    """SAT-CA-56 first half: no window of a wider mode."""
    state, seen = _state(short), []
    real = asyncio.start_unix_server

    async def spy(*args: Any, **kwargs: Any) -> Any:
        mask = os.umask(0o022)
        os.umask(mask)
        seen.append(mask)
        return await real(*args, **kwargs)

    monkeypatch.setattr(admin_socket.asyncio, "start_unix_server", spy)

    async def main() -> int:
        sock = AdminSocket(state, Calls().revoke, Calls().status)
        await sock.start()
        mode = os.lstat(state / SOCKET_NAME).st_mode
        await sock.close()
        return mode

    mode = asyncio.run(main())
    assert stat.S_ISSOCK(mode) and stat.S_IMODE(mode) == 0o600 and seen == [0o077]
    assert not (state / SOCKET_NAME).exists()


def test_sat_ca_57_ops_other_than_revoke_and_status_are_an_error_and_status_answers(short, tmp_path):
    state, calls = _state(short), Calls()
    bad_op = b'{"deviceId":"0123456789abcdef","op":"drop","v":1}\n'
    status = b'{"op":"status","v":1}\n'
    answers = asyncio.run(_with_socket(state, calls, bad_op, b'{"op":\n', status))
    assert answers[0] == b'{"v":1,"ok":false,"error":"unknown_op"}\n'
    assert answers[1] == b'{"v":1,"ok":false,"error":"bad_request"}\n'
    assert answers[2] == b'{"v":1,"ok":true,"counts":{"revoked_now":0}}\n' and calls.revoked == []


def test_sat_ca_57_a_request_over_the_cap_or_not_one_line_is_closed_without_a_reply(short, tmp_path):
    state, calls = _state(short), Calls()
    over = b'{"deviceId":"0123456789abcdef","op":"revoke","v":1,"x":"' + b"a" * REQUEST_CAP + b'"}\n'
    unterminated = revoke_request("0123456789abcdef")[:-1]
    answers = asyncio.run(_with_socket(state, calls, over, unterminated))
    assert answers == [b"", b""] and calls.revoked == []


def test_sec01_a_peer_with_another_uid_is_closed_without_a_reply_and_nothing_is_revoked(short, tmp_path, monkeypatch):
    """T1.63a-SEC-01 / SAT-CA-56 second half: ``SO_PEERCRED`` uid != euid (patched)."""
    monkeypatch.setattr(admin_socket, "_peer_uid", lambda _sock: os.geteuid() + 1)
    state, calls = _state(short), Calls()
    answers = asyncio.run(_with_socket(state, calls, revoke_request("0123456789abcdef")))
    assert answers == [b""] and calls.revoked == []


@pytest.mark.parametrize("kind", ["symlink", "regular", "directory"])
def test_sec02_a_non_socket_at_the_socket_path_is_refused_and_left_untouched(short, tmp_path, kind):
    """T1.63a-SEC-02: never unlinked, never followed, never bound through."""
    state = _state(short)
    target, path = tmp_path / "elsewhere", state / SOCKET_NAME
    target.write_text("keep", encoding="utf-8")
    {"symlink": lambda: path.symlink_to(target), "regular": lambda: path.write_text("x"), "directory": path.mkdir}[
        kind
    ]()

    async def main() -> None:
        await AdminSocket(state, Calls().revoke, Calls().status).start()

    with pytest.raises(AdminSocketError):
        asyncio.run(main())
    assert target.read_text(encoding="utf-8") == "keep" and os.path.lexists(path)
    assert kind != "symlink" or path.is_symlink()


def test_a_stale_socket_of_our_own_is_replaced_and_a_loose_state_dir_is_refused(short, tmp_path):
    state = _state(short)
    stale = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    stale.bind(str(state / SOCKET_NAME))
    stale.close()
    assert asyncio.run(_with_socket(state, Calls(), b'{"op":"status","v":1}\n'))[0].startswith(b'{"v":1,"ok":true')
    os.chmod(state, 0o750)  # noqa: S103 - the loose state dir under test
    with pytest.raises(AdminSocketError):
        asyncio.run(AdminSocket(state, Calls().revoke, Calls().status).start())


def test_contract_call_admin_socket_against_the_real_server_cuts_the_session_within_one_second(short, tmp_path):
    """The real T1.15e client against the real server and a real cut on the aiohttp test server."""
    r, state = rig(tmp_path), _state(short)
    device = r.w.device.device_id

    async def main() -> tuple[dict[str, int], dict[str, int], int | None, float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            sock = AdminSocket(state, lambda d: r.revoker.revoke_now(d, "admin"), lambda: {"revoked_now": 0})
            await sock.start()
            try:
                ws = await connect(r, port, session)
                started = time.monotonic()
                closing = asyncio.ensure_future(until_close(ws))  # the device reads (and answers the close) meanwhile
                counts = await asyncio.to_thread(call_admin_socket, state, device)
                _types, code = await closing
                elapsed = time.monotonic() - started
                unknown = await asyncio.to_thread(call_admin_socket, state, OTHER)
            finally:
                await sock.close()
            return counts, unknown, code, elapsed

    counts, unknown, code, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert counts == {"sessions_closed": 1} and code == 4403 and elapsed < 1.0
    assert unknown == {"sessions_closed": 0}  # T1.63a-SEC-03 through the socket
    assert r.denied == [device]  # the unknown id got no overlay record


_CLIENT = """
import socket, sys
s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
s.connect(sys.argv[1])
s.sendall(('{"deviceId":"%s","op":"revoke","v":1}\\n' % sys.argv[2]).encode())
sys.stdout.write(s.makefile("rb").readline().decode())
"""


def test_a_revoke_through_the_admin_socket_from_a_subprocess_closes_4403_within_one_second(short, tmp_path):
    r, state = rig(tmp_path), _state(short)
    device = r.w.device.device_id

    async def main() -> tuple[bytes, int | None, float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            sock = AdminSocket(state, lambda d: r.revoker.revoke_now(d, "admin"), lambda: {"revoked_now": 0})
            await sock.start()
            try:
                ws = await connect(r, port, session)
                started = time.monotonic()
                proc = await asyncio.create_subprocess_exec(
                    sys.executable,
                    "-I",
                    "-S",
                    "-c",
                    _CLIENT,
                    str(state / SOCKET_NAME),
                    device,
                    stdout=asyncio.subprocess.PIPE,
                )
                _types, code = await until_close(ws)
                elapsed = time.monotonic() - started
                out, _err = await proc.communicate()
            finally:
                await sock.close()
            return out, code, elapsed

    out, code, elapsed = asyncio.run(asyncio.wait_for(main(), 20))
    assert code == 4403 and elapsed < 1.0
    assert json.loads(out) == {"v": 1, "ok": True, "deviceId": device, "counts": {"sessions_closed": 1}}
