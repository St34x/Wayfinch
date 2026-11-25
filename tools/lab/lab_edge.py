# SPDX-License-Identifier: Apache-2.0
"""TLS edge stand-in for the lab clean install: what nginx or Caddy does in front of the plugin, on loopback only.

Listens on ``127.0.0.1:PORT`` with TLS, requires a client certificate issued by the device CA, drops any
``X-Client-Cert`` header the client sent, adds the verified certificate as that header (``pem-urlescaped``, like
nginx ``$ssl_client_escaped_cert``) and relays the connection to the plugin's ``edge.socket``. Must run as the
configured ``edge.user`` (the plugin admits only that uid on the socket). One request head per connection, then a
plain byte relay: the ``/ws`` upgrade, or one ``/files/`` request (upload body or download), which goes upstream with
``Connection: close`` so a kept-alive second request can never pass without the rewritten header. No body cap of its
own (the plugin's ``attachments.max_upload_bytes`` applies). Lab tool, not a product edge: no rate limits, no access
log.

Usage: ``lab_edge.py PORT EDGE_DIR SOCKET`` (EDGE_DIR holds server.pem, server.key, device-ca.pem).
"""

from __future__ import annotations

import asyncio
import ssl
import sys
from collections.abc import Awaitable, Callable
from pathlib import Path
from urllib.parse import quote

HEADER = b"x-client-cert"
HEAD_CAP = 16384


async def _pump(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    try:
        while chunk := await reader.read(65536):
            writer.write(chunk)
            await writer.drain()
    except (ConnectionError, asyncio.IncompleteReadError):
        pass
    finally:
        writer.close()


def _head_with_cert(head: bytes, der: bytes) -> bytes:
    lines = head[:-4].split(b"\r\n")
    kept = [line for line in lines[1:] if not line.lower().startswith(HEADER + b":")]
    if not any(line.lower().startswith(b"upgrade:") for line in kept):  # a plain request: one per connection
        kept = [line for line in kept if not line.lower().startswith(b"connection:")] + [b"Connection: close"]
    pem = ssl.DER_cert_to_PEM_cert(der)
    kept.append(b"X-Client-Cert: " + quote(pem, safe="").encode("ascii"))
    return b"\r\n".join([lines[0], *kept]) + b"\r\n\r\n"


Handler = Callable[[asyncio.StreamReader, asyncio.StreamWriter], Awaitable[None]]


def handler(socket_path: str) -> Handler:
    async def handle(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        der = writer.get_extra_info("ssl_object").getpeercert(binary_form=True)
        try:
            head = await reader.readuntil(b"\r\n\r\n")
        except (asyncio.LimitOverrunError, asyncio.IncompleteReadError, ConnectionError):
            writer.close()
            return
        up_reader, up_writer = await asyncio.open_unix_connection(socket_path)
        up_writer.write(_head_with_cert(head, der))
        await up_writer.drain()
        await asyncio.gather(_pump(reader, up_writer), _pump(up_reader, writer))

    return handle


async def main(port: int, edge_dir: Path, socket_path: str) -> None:
    ctx = ssl.create_default_context(ssl.Purpose.CLIENT_AUTH, cafile=str(edge_dir / "device-ca.pem"))
    ctx.verify_mode = ssl.CERT_REQUIRED
    ctx.load_cert_chain(str(edge_dir / "server.pem"), str(edge_dir / "server.key"))
    server = await asyncio.start_server(handler(socket_path), "127.0.0.1", port, ssl=ctx, limit=HEAD_CAP)
    sys.stdout.write(f"lab_edge: listening on 127.0.0.1:{port}\n")
    sys.stdout.flush()
    async with server:
        await server.serve_forever()


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit("usage: lab_edge.py PORT EDGE_DIR SOCKET")
    asyncio.run(main(int(sys.argv[1]), Path(sys.argv[2]), sys.argv[3]))
