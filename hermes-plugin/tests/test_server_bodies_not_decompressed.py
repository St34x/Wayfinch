# SPDX-License-Identifier: Apache-2.0
"""The one runner (``build_runner``) never decompresses a request body: a ``Content-Encoding`` gzip, deflate or br
body reaches the route as the bytes on the wire (no decoder runs on pre-auth bytes, e.g. of ``/enroll``), and an
aiohttp whose request handler takes no ``auto_decompress`` is refused as a drift."""

from __future__ import annotations

import asyncio
import gzip
import hashlib
import zlib
from typing import Any

import aiohttp
import pytest
from aiohttp import web
from server_helpers import serving

from glasses.server import AiohttpDrift, build_runner

_BODY = b'{"csr": "' + b"A" * 4096 + b'"}'
_WIRE = {"gzip": gzip.compress(_BODY), "deflate": zlib.compress(_BODY), "br": b"\x8b\x00\x80not-really-brotli\x03"}


def _echo_app() -> web.Application:
    async def _echo(request: web.Request) -> web.Response:
        data = await request.read()
        return web.Response(text=f"{len(data)} {hashlib.sha256(data).hexdigest()}")

    app = web.Application()
    app.router.add_post("/echo", _echo)
    return app


@pytest.mark.parametrize("encoding", sorted(_WIRE))
def test_a_compressed_body_reaches_the_route_as_the_bytes_on_the_wire(encoding):
    sent = _WIRE[encoding]

    async def _main() -> tuple[int, str]:
        async with serving(_echo_app()) as port, aiohttp.ClientSession() as client:
            headers = {"Content-Encoding": encoding, "Content-Type": "application/json"}
            async with client.post(f"http://127.0.0.1:{port}/echo", data=sent, headers=headers) as answer:
                return answer.status, await answer.text()

    status, text = asyncio.run(asyncio.wait_for(_main(), 20))
    assert status == 200  # never a decoder error: no decoder runs
    assert text == f"{len(sent)} {hashlib.sha256(sent).hexdigest()}"  # what was sent, not the decoded body


def test_a_request_handler_without_auto_decompress_is_a_drift(monkeypatch):
    def _no_decompress(self: Any, manager: Any, *, loop: Any, **_kwargs: Any) -> None:  # pragma: no cover - not run
        raise AssertionError

    monkeypatch.setattr(web.RequestHandler, "__init__", _no_decompress)
    with pytest.raises(AiohttpDrift, match="auto_decompress"):
        build_runner(_echo_app())
