# SPDX-License-Identifier: Apache-2.0
"""WS server: a malformed request pipelined behind an upgrade refused as revoked (``403``). aiohttp 3.14.4 delivers
the upgrade's own answer and then answers the tail ``400`` with the status phrase only; 3.14.3 (the Hermes pin) loses
both answers. On both, neither the reply nor any log record nor the access lines carry anything of the tail, and the
connection ends with the cap slot free. docs/operator-listener.md names the 403 in its list of upgrade answers that
precede the tail's 400."""

from __future__ import annotations

import asyncio
import logging
import re
from collections.abc import Callable

import pytest
from server_helpers import app_for, serving, wiring
from server_log_helpers import (
    FRESH_REQUEST,
    REFUSED_TAIL_ANSWERED,
    Capture,
    capturing,
    end_of_connection,
    fake_token,
    tail_answers,
)

from glasses.server import _CAP

HOST = b"Host: x\r\n"
TAILS: dict[str, Callable[[str], bytes]] = {
    "invalid-method": lambda t: f"G@T /{t} HTTP/1.1\r\n".encode() + HOST + b"\r\n",
    "ipv6-with-userinfo": lambda t: f"GET http://u:{t}@[::1/ HTTP/1.1\r\n".encode() + HOST + b"\r\n",
}
STATUS = re.compile(rb"HTTP/1\.[01] (\d{3}) ")


def upgrade(headers: dict[str, str]) -> bytes:
    return ("GET /ws HTTP/1.1\r\nHost: x\r\n" + "".join(f"{k}: {v}\r\n" for k, v in headers.items()) + "\r\n").encode()


def revoked_exchange(tmp_path, tail: bytes) -> tuple[bytes, bytes, dict[str, int], Capture]:
    w = wiring(tmp_path)
    w.revoked = True
    app = app_for(w)

    async def main() -> tuple[bytes, bytes, dict[str, int]]:
        async with serving(app) as port:
            reply = await end_of_connection(port, upgrade(w.headers()) + tail)
            fresh = await end_of_connection(port, FRESH_REQUEST)
            return reply, fresh, dict(app[_CAP]._open)

    with capturing() as log:
        reply, fresh, slots = asyncio.run(asyncio.wait_for(main(), 30))
    return reply, fresh, slots, log


@pytest.mark.parametrize("name", list(TAILS))
def test_a_refused_tail_behind_a_revoked_device_403_is_answered_400_after_it(tmp_path, name):
    token = fake_token()
    reply, fresh, slots, log = revoked_exchange(tmp_path, TAILS[name](token))
    assert [int(s) for s in STATUS.findall(reply)] == tail_answers(403), reply[:200]
    assert reply == b"" or reply.endswith(b"\r\n\r\nBad Request")  # 3.14.3 (b""): both answers lost
    assert token.encode() not in reply
    assert slots == {} and fresh.startswith(b"HTTP/1.1 404")
    assert not [text for text in log.rendered if token in text or "Traceback" in text]
    assert [r for r in log.records if r.levelno >= logging.ERROR] == []
    access = [r.getMessage() for r in log.of("aiohttp.access")]
    if not REFUSED_TAIL_ANSWERED:
        # 3.14.3: no access line for the lost 403 or for the tail; only the fresh 404 is logged
        assert len(access) == 1 and ' "GET /nothing" 404 ' in access[0], access
        return
    assert len(access) == 3 and ' "GET /ws" 403 ' in access[0], access  # upgrade, the tail's 400, the fresh 404
    assert re.search(r' "UNKNOWN /" 400 \d+$', access[1]) and ' "GET /nothing" 404 ' in access[2], access
