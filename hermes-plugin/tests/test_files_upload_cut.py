# SPDX-License-Identifier: Apache-2.0
"""``POST /files/`` whose body ends early: a ``Content-Length`` body the client stops short, a chunked body with no
last chunk, a connection reset mid-body. The edge cuts a chunked upload that grows past its ``client_max_body_size``
this way (``proxy_request_buffering off``): the plugin must count it as a failed upload, keep no part file and no
record, and log the reason code only. Raw HTTP over a socket, so the body can really stop, against the production
runner (``serving``: a hang-up does not cancel the handler, unlike ``TestServer``)."""

from __future__ import annotations

import asyncio
import logging
import os
import socket
import struct
from collections.abc import Callable
from pathlib import Path

import pytest
from aiohttp import streams, web
from files_helpers import _store_files, make_app, make_store, upload_headers
from server_helpers import serving, wiring

from glasses.file_store import FileStore

_MIB = 1 << 20
_WAIT_S = 10.0


def _head(headers: dict[str, str], framing: str) -> bytes:
    lines = ["POST /files/ HTTP/1.1", "Host: localhost", framing, *(f"{k}: {v}" for k, v in headers.items())]
    return ("\r\n".join(lines) + "\r\n\r\n").encode()


def _chunked(data: bytes, size: int = 65_536) -> bytes:
    pieces = (data[i : i + size] for i in range(0, len(data), size))
    return b"".join(b"%x\r\n%s\r\n" % (len(p), p) for p in pieces)  # no last 0-chunk: the stream is cut


async def _until(check: Callable[[], bool], what: str) -> None:
    loop = asyncio.get_running_loop()
    deadline = loop.time() + _WAIT_S
    while not check():
        if loop.time() > deadline:
            raise AssertionError(f"timed out waiting for {what}")
        await asyncio.sleep(0.01)


def _parts(store: FileStore) -> list[Path]:
    return list(store.part_path("X").parent.glob("*.part"))


async def _cut_upload(store: FileStore, app: web.Application, data: bytes, reset: bool) -> None:
    """Send *data*, wait until the plugin streams into a part file, then end the connection (FIN, or RST when
    *reset*) and wait until the handler let go of the part file."""
    async with serving(app) as port:
        _reader, writer = await asyncio.open_connection("127.0.0.1", port)
        writer.write(data)
        await writer.drain()
        await _until(lambda: bool(_parts(store)), "the part file")
        if reset:
            sock = writer.get_extra_info("socket")
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
        writer.close()
        await _until(lambda: not _parts(store), "the handler to drop the part file")
        await asyncio.sleep(0.05)  # the handler's refusal and the access line


@pytest.mark.parametrize(
    ("framing", "reset"),
    [("content-length", False), ("content-length", True), ("chunked", False), ("chunked", True)],
)
def test_a_body_that_ends_early_is_a_failed_upload_and_nothing_is_kept(tmp_path, caplog, framing, reset):
    w, store = wiring(tmp_path), make_store(tmp_path)
    caplog.set_level(logging.DEBUG)
    data = os.urandom(_MIB)
    if framing == "chunked":
        sent = _head(upload_headers(w.token), "Transfer-Encoding: chunked") + _chunked(data)
    else:
        sent = _head(upload_headers(w.token), f"Content-Length: {2 * _MIB}") + data
    asyncio.run(_cut_upload(store, make_app(w, store), sent, reset))
    assert _store_files(store) == []  # no part file, no fileId, no record
    assert "attachment stored" not in caplog.text
    assert "attachment refused reason=cut_short" in caplog.text
    assert not [r for r in caplog.records if r.levelno >= logging.ERROR]  # an expected end, not a server error


# Ported from task/ATT-4b-files-edge (S1 b): the declared length is checked after the stream ends, and a complete
# chunked body behind the edge (``Host`` is the edge's, not ours) is stored.
_KIB = 1024
_REASON = "attachment refused reason=cut_short"


def _edge_request(token: str, framing: str) -> bytes:
    """The head of an upload request as the edge forwards it; *framing* is the whole body-length header line."""
    lines = [f"{key}: {value}" for key, value in {**upload_headers(token), "Host": "edge.invalid"}.items()]
    return ("POST /files/ HTTP/1.1\r\n" + "\r\n".join([*lines, framing]) + "\r\n\r\n").encode("ascii")


def _send_and_wait(port: int, data: bytes) -> bytes:
    """Send *data*, keep the connection open and return the first bytes of the answer (b"" for nothing)."""
    with socket.create_connection(("127.0.0.1", port), timeout=3) as sock:
        sock.sendall(data)
        try:
            return sock.recv(65536)
        except (TimeoutError, ConnectionResetError):
            return b""


async def _answered(store: FileStore, app: web.Application, data: bytes, caplog: pytest.LogCaptureFixture) -> bytes:
    caplog.set_level(logging.INFO)
    async with serving(app) as port:
        answer = await asyncio.get_running_loop().run_in_executor(None, _send_and_wait, port, data)
        await _until(lambda: _REASON in caplog.text or "attachment stored" in caplog.text, "the handler's end")
    return answer


def test_a_stream_that_ends_clean_below_the_declared_length_is_a_failed_upload(tmp_path, caplog, monkeypatch):
    """Whatever the layer below does at the cut, fewer bytes than ``Content-Length`` never become a file."""
    w, store = wiring(tmp_path), make_store(tmp_path)
    seen: dict[int, int] = {}
    real_read = streams.StreamReader.read

    async def _ends_early(self: streams.StreamReader, n: int = -1) -> bytes:
        if seen.get(id(self), 0) >= 100 * _KIB:
            return b""
        data = await real_read(self, n)
        seen[id(self)] = seen.get(id(self), 0) + len(data)
        return data

    monkeypatch.setattr(streams.StreamReader, "read", _ends_early)
    data = _edge_request(w.token, f"Content-Length: {300 * _KIB}") + b"x" * (300 * _KIB)
    answer = asyncio.run(_answered(store, make_app(w, store), data, caplog))
    assert _REASON in caplog.text
    assert answer.startswith(b"HTTP/1.1 400 ")
    assert _store_files(store) == []


def test_a_complete_chunked_body_stores_the_file_whatever_the_host_header_says(tmp_path, caplog):
    w, store = wiring(tmp_path), make_store(tmp_path)
    body = b"x" * (200 * _KIB)
    data = _edge_request(w.token, "Transfer-Encoding: chunked") + b"%x\r\n%s\r\n0\r\n\r\n" % (len(body), body)
    answer = asyncio.run(_answered(store, make_app(w, store), data, caplog))
    assert answer.startswith(b"HTTP/1.1 201 ")
    assert len(_store_files(store)) == 2  # the file and its record
