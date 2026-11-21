# SPDX-License-Identifier: Apache-2.0
"""QA edges of the admin socket (T1.63a, QA round of night B1): a client that hangs up before the answer still gets
its revoke done and the server lives on; a half-open or slow client is closed and does not block the next one;
malformed requests of every kind are ``bad_request`` and revoke nothing; one answer per connection; concurrent clients;
a second instance on the same state dir must not lose its socket to the first one's ``close()``.
"""

from __future__ import annotations

import asyncio
import os
import shutil
import socket
import tempfile
import time
from collections.abc import Iterator
from pathlib import Path
from typing import Any

import pytest

from glasses import admin_protocol
from glasses.admin_protocol import SOCKET_NAME, revoke_request
from glasses.admin_socket import AdminSocket, AdminSocketError

ID = "0123456789abcdef"
BAD = b'{"v":1,"ok":false,"error":"bad_request"}\n'


@pytest.fixture
def state() -> Iterator[Path]:
    root = Path(tempfile.mkdtemp(prefix="qa-as-"))
    path = root / "s"
    path.mkdir(mode=0o700)
    os.chmod(path, 0o700)
    try:
        yield path
    finally:
        shutil.rmtree(root, ignore_errors=True)


class Calls:
    def __init__(self) -> None:
        self.revoked: list[str] = []

    async def revoke(self, device_id: str) -> dict[str, int]:
        self.revoked.append(device_id)
        await asyncio.sleep(0.05)
        return {"sessions_closed": 0}

    def status(self) -> dict[str, int]:
        return {"revoked_now": len(self.revoked)}


def _talk(path: Path, data: bytes, *, read: bool = True, shut: bool = True, wait: float = 3.0) -> bytes:
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
        sock.settimeout(wait)
        sock.connect(str(path))
        sock.sendall(data)
        if not read:
            return b""
        if shut:
            sock.shutdown(socket.SHUT_WR)
        out = b""
        try:
            while chunk := sock.recv(65536):
                out += chunk
        except (TimeoutError, ConnectionResetError):
            pass
        return out


async def _run(state: Path, calls: Calls, work: Any) -> Any:
    sock = AdminSocket(state, calls.revoke, calls.status)
    await sock.start()
    try:
        return await work(state / SOCKET_NAME)
    finally:
        await sock.close()


def test_a_client_that_hangs_up_before_the_answer_still_gets_its_revoke_done_and_the_server_lives_on(state):
    calls = Calls()

    async def work(path: Path) -> bytes:
        await asyncio.to_thread(_talk, path, revoke_request(ID), read=False)  # closed at once, no read
        await asyncio.sleep(0.4)
        return await asyncio.to_thread(_talk, path, b'{"op":"status","v":1}\n')

    answer = asyncio.run(_run(state, calls, work))
    assert calls.revoked == [ID] and answer == b'{"v":1,"ok":true,"counts":{"revoked_now":1}}\n'


def test_a_connect_and_close_without_a_byte_is_harmless_and_the_next_client_is_served(state):
    async def work(path: Path) -> bytes:
        for _ in range(5):
            await asyncio.to_thread(_talk, path, b"", shut=True)
        return await asyncio.to_thread(_talk, path, b'{"op":"status","v":1}\n')

    assert asyncio.run(_run(state, Calls(), work)).startswith(b'{"v":1,"ok":true')


def test_a_client_that_sends_half_a_line_and_stalls_is_closed_without_a_reply_and_blocks_nobody(state, monkeypatch):
    monkeypatch.setattr(admin_protocol, "CALL_TIMEOUT_S", 0.4)
    calls = Calls()

    async def work(path: Path) -> tuple[bytes, bytes, float]:
        started = time.monotonic()
        stalled = asyncio.to_thread(_talk, path, revoke_request(ID)[:-1], shut=False, wait=3.0)  # never finishes
        await asyncio.sleep(0.1)
        other = await asyncio.to_thread(_talk, path, b'{"op":"status","v":1}\n')  # served meanwhile
        return await stalled, other, time.monotonic() - started

    stalled, other, elapsed = asyncio.run(_run(state, calls, work))
    assert stalled == b"" and other.startswith(b'{"v":1,"ok":true') and calls.revoked == [] and elapsed < 2.0


@pytest.mark.parametrize(
    "request_line",
    [
        b'{"deviceId":"0123456789abcdef","op":"revoke","v":1}\r\n',  # \r
        b' {"deviceId":"0123456789abcdef","op":"revoke","v":1}\n',  # leading space
        b'{"deviceId":"0123456789abcdef","op":"revoke","v":1} \n',  # trailing space
        b'{"deviceId":"0123456789ABCDEF","op":"revoke","v":1}\n',  # upper case
        b'{"deviceId":"0123456789abcde","op":"revoke","v":1}\n',  # 15 characters
        b'{"deviceId":"0123456789abcdef0","op":"revoke","v":1}\n',  # 17 characters
        b'{"deviceId":"0123456789abcdef","op":"revoke","v":true}\n',  # a bool is not the version
        b'{"deviceId":"0123456789abcdef","op":"revoke","v":1.0}\n',
        b'{"deviceId":"0123456789abcdef","op":"revoke","v":2}\n',
        b'{"deviceId":"0123456789abcdef","op":"revoke","v":1,"force":true}\n',  # an extra key
        b'{"deviceId":"0123456789abcdef","deviceId":"fedcba9876543210","op":"revoke","v":1}\n',  # duplicate key
        b'{"deviceId":null,"op":"revoke","v":1}\n',
        b'{"deviceId":["0123456789abcdef"],"op":"revoke","v":1}\n',
        b'{"op":"revoke","v":1}\n',  # no id
        b'{"deviceId":"0123456789abcdef","op":"status","v":1}\n',  # status takes no id
        b'{"deviceId":"0123456789abcdef\\u0000","op":"revoke","v":1}\n',  # NUL in the id
        b'\xff\xfe{"op":"status","v":1}\n',  # not UTF-8
        b'["op","status"]\n',
        b"null\n",
        b"\n",
    ],
)
def test_a_malformed_request_is_bad_request_and_revokes_nothing(state, request_line):
    calls = Calls()
    answers = asyncio.run(_run(state, calls, lambda p: asyncio.to_thread(_talk, p, request_line)))
    assert answers in (BAD, b""), answers  # an answer, if any, is the fixed bad_request line
    assert calls.revoked == []


def test_one_answer_per_connection_a_second_request_on_the_same_line_stream_is_not_run(state):
    calls = Calls()
    two = revoke_request(ID) + revoke_request("fedcba9876543210")
    answers = asyncio.run(_run(state, calls, lambda p: asyncio.to_thread(_talk, p, two)))
    assert answers.count(b"\n") == 1 and calls.revoked == [ID]


def test_sixty_four_concurrent_status_clients_are_all_answered(state):
    async def work(path: Path) -> list[bytes]:
        return list(
            await asyncio.gather(*(asyncio.to_thread(_talk, path, b'{"op":"status","v":1}\n') for _ in range(64)))
        )

    answers = asyncio.run(_run(state, Calls(), work))
    assert answers == [b'{"v":1,"ok":true,"counts":{"revoked_now":0}}\n'] * 64


def test_close_twice_and_close_before_start_never_raise_and_the_path_is_gone(state):
    async def main() -> None:
        sock = AdminSocket(state, Calls().revoke, Calls().status)
        await sock.close()  # never started
        await sock.start()
        await sock.close()
        await sock.close()

    asyncio.run(main())
    assert not (state / SOCKET_NAME).exists()


def test_a_state_dir_that_is_a_symlink_or_has_group_bits_is_refused_with_nothing_bound(state, tmp_path):
    link = tmp_path / "link"
    link.symlink_to(state)
    wide = state.parent / "wide"
    wide.mkdir()
    os.chmod(wide, 0o770)  # noqa: S103 - the loose mode is the point of the test

    async def start(where: Path) -> None:
        await AdminSocket(where, Calls().revoke, Calls().status).start()

    for where in (link, wide):
        with pytest.raises(AdminSocketError):
            asyncio.run(start(where))
    assert not (state / SOCKET_NAME).exists() and not (wide / SOCKET_NAME).exists()


def test_a_second_instance_on_the_same_state_dir_refuses_the_live_socket_and_never_removes_it(state):
    """QA F2 / SEC N2: a socket that accepts is live: a second instance refuses it (the first keeps serving), and a
    close() removes only the inode its own instance bound."""

    async def main() -> tuple[bytes, bool, bool]:
        first = AdminSocket(state, Calls().revoke, Calls().status)
        second = AdminSocket(state, Calls().revoke, Calls().status)
        await first.start()
        with pytest.raises(AdminSocketError, match="another instance"):
            await second.start()
        await second.close()  # never started: removes nothing
        answer = await asyncio.to_thread(_talk, state / SOCKET_NAME, b'{"op":"status","v":1}\n')
        os.unlink(state / SOCKET_NAME)  # someone else rebinds the path while the first still runs
        other = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        other.bind(str(state / SOCKET_NAME))
        await first.close()
        kept = (state / SOCKET_NAME).exists()
        other.close()
        os.unlink(state / SOCKET_NAME)
        return answer, kept, (state / SOCKET_NAME).exists()

    answer, kept, left = asyncio.run(main())
    assert answer.startswith(b'{"v":1,"ok":true') and kept is True and left is False
