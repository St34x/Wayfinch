# SPDX-License-Identifier: Apache-2.0
"""WS server request body limit, edges (T1.336 QA): ``client_max_size`` at the limit and one byte over, a chunked body
without ``Content-Length``, a ``Content-Length`` that lies low, an empty body, ``/enroll`` at its own cap (the app limit
must neither loosen nor replace it), ``/ws`` unaffected, and routes that never read a body. Raw sockets, so the framing
is exactly what is written here."""

from __future__ import annotations

import asyncio
import json
from collections.abc import Awaitable
from typing import Any

import aiohttp
import enroll_helpers
import pytest
from enroll_helpers import BODY, factory
from server_helpers import HELLO, MSG_IN, app_for, raw, serving, wiring
from web_probe import probe_app

from glasses.enroll import BODY_CAP
from glasses.server import CLIENT_MAX_SIZE

fake = enroll_helpers.fake
ONE_MIB = 1024 * 1024
JSON_TYPE = b"Content-Type: application/json\r\n"


def run(coro: Awaitable[Any]) -> Any:
    return asyncio.run(asyncio.wait_for(coro, 30))  # type: ignore[arg-type]


def status(reply: bytes) -> int:
    return int(reply.split(b" ", 2)[1]) if reply.startswith(b"HTTP/1.") else 0


def post(path: str, body: bytes, *, length: int | None = None, extra: bytes = b"") -> bytes:
    declared = len(body) if length is None else length
    return (
        b"POST " + path.encode() + b" HTTP/1.1\r\nHost: x\r\n" + extra + b"Content-Length: %d\r\n\r\n" % declared + body
    )


def chunked(path: str, body: bytes, piece: int = 4096, extra: bytes = b"") -> bytes:
    head = b"POST " + path.encode() + b" HTTP/1.1\r\nHost: x\r\n" + extra + b"Transfer-Encoding: chunked\r\n\r\n"
    parts = [b"%x\r\n%s\r\n" % (len(body[i : i + piece]), body[i : i + piece]) for i in range(0, len(body), piece)]
    return head + b"".join(parts) + b"0\r\n\r\n"


def exchange(tmp_path, sent: list[bytes]) -> tuple[list[bytes], list[int]]:
    """Each raw request on its own connection against the probe app; the replies and what ``/probe`` read."""
    app, seen = probe_app(tmp_path)

    async def main() -> list[bytes]:
        async with serving(app) as port:
            return [await raw(port, data) for data in sent]

    return run(main()), seen


# --- the limit itself, by the two framings -------------------------------------------------------------------------


def test_a_content_length_body_exactly_at_the_limit_is_read_in_full(tmp_path):
    (reply,), seen = exchange(tmp_path, [post("/probe", b"x" * CLIENT_MAX_SIZE)])
    assert status(reply) == 200 and seen == [CLIENT_MAX_SIZE]


def test_a_content_length_one_byte_over_is_413_and_the_handler_never_ran(tmp_path):
    (reply,), seen = exchange(tmp_path, [post("/probe", b"x" * (CLIENT_MAX_SIZE + 1))])
    assert status(reply) == 413 and seen == []


def test_a_chunked_body_without_content_length_exactly_at_the_limit_is_read_in_full(tmp_path):
    (reply,), seen = exchange(tmp_path, [chunked("/probe", b"x" * CLIENT_MAX_SIZE)])
    assert status(reply) == 200 and seen == [CLIENT_MAX_SIZE]


def test_a_chunked_body_one_byte_over_the_limit_is_413(tmp_path):
    (reply,), seen = exchange(tmp_path, [chunked("/probe", b"x" * (CLIENT_MAX_SIZE + 1))])
    assert status(reply) == 413 and seen == []


@pytest.mark.parametrize("piece", [1, 4096, CLIENT_MAX_SIZE, CLIENT_MAX_SIZE + 1])
def test_a_chunked_body_over_the_limit_is_413_whatever_the_chunk_size(tmp_path, piece):
    size = CLIENT_MAX_SIZE + 1 if piece == 1 else 3 * CLIENT_MAX_SIZE
    (reply,), seen = exchange(tmp_path, [chunked("/probe", b"x" * size, piece)])
    assert status(reply) == 413 and seen == []


def test_a_one_mib_chunked_body_is_refused_with_413_not_buffered_into_the_handler(tmp_path):
    (reply,), seen = exchange(tmp_path, [chunked("/probe", b"x" * ONE_MIB, 65536)])
    assert status(reply) == 413 and seen == []


def test_a_huge_declared_length_is_413_once_the_bytes_past_the_limit_arrive(tmp_path):
    """aiohttp's ``read()`` counts received bytes, it does not pre-check ``Content-Length``: 1 MiB declared, one byte
    over the limit sent, is refused at that byte (a smaller send simply waits, see the 'lies high' test)."""
    (reply,), seen = exchange(tmp_path, [post("/probe", b"x" * (CLIENT_MAX_SIZE + 1), length=ONE_MIB)])
    assert status(reply) == 413 and seen == []


def test_the_json_reader_is_bounded_by_the_same_limit(tmp_path):
    big = json.dumps({"k": "x" * CLIENT_MAX_SIZE}).encode()
    small = json.dumps({"k": "x"}).encode()
    (over, under), seen = exchange(tmp_path, [post("/probe-json", big), post("/probe-json", small)])
    assert status(over) == 413 and status(under) == 200 and seen == [len(small)]


# --- a client that lies about the length ---------------------------------------------------------------------------


def test_a_content_length_that_lies_low_never_turns_the_surplus_into_body(tmp_path):
    """Ten bytes declared, 20 000 sent: the surplus is parsed as a new (malformed) request, answered 400; the handler is
    not handed it as body, no 200 and no 413 (aiohttp refuses the pipelined garbage and the first request with it)."""
    (reply,), seen = exchange(tmp_path, [post("/probe", b"y" * 20_000, length=10)])
    assert status(reply) == 400 and seen == []


def test_a_smuggled_second_request_behind_a_low_content_length_gets_no_body_credit(tmp_path):
    """The surplus after the declared three bytes is its own request: it is bounded on its own (413 above the limit)."""
    tail = post("/probe", b"z" * (CLIENT_MAX_SIZE + 1))
    (reply,), seen = exchange(tmp_path, [post("/probe", b"abc" + tail, length=3)])
    assert seen == [3] and reply.count(b"HTTP/1.1 200") == 1 and b"HTTP/1.1 413" in reply


def test_a_content_length_that_lies_high_never_reaches_the_handler_as_a_complete_body(tmp_path):
    (reply,), seen = exchange(tmp_path, [post("/probe", b"x" * 100, length=CLIENT_MAX_SIZE)])
    assert seen == [] and status(reply) != 200  # the connection ends short; no 200 with a truncated body


def test_an_empty_body_is_read_as_zero_bytes(tmp_path):
    no_length = b"POST /probe HTTP/1.1\r\nHost: x\r\n\r\n"
    replies, seen = exchange(tmp_path, [no_length, post("/probe", b""), chunked("/probe", b"")])
    assert [status(r) for r in replies] == [200, 200, 200] and seen == [0, 0, 0]


# --- routes that do not read a body, and the other mounts ----------------------------------------------------------


def test_a_route_that_never_reads_the_body_is_not_limited(tmp_path):
    big = b"x" * ONE_MIB
    replies, seen = exchange(tmp_path, [post("/noread", big), chunked("/noread", big, 65536)])
    assert [status(r) for r in replies] == [200, 200] and seen == []


def test_an_unknown_path_with_a_big_body_is_the_404_not_a_413(tmp_path):
    (reply,), seen = exchange(tmp_path, [post("/nope", b"x" * (CLIENT_MAX_SIZE + 1))])
    assert status(reply) == 404 and seen == []


def test_the_websocket_upgrade_and_a_frame_over_the_body_limit_are_unaffected(tmp_path):
    """A text frame of 20 000 bytes (over ``CLIENT_MAX_SIZE``, under ``MAX_MSG_SIZE``) is read by the frame loop."""
    w = wiring(tmp_path)
    frame = json.dumps(MSG_IN) + " " * (20_000 - len(json.dumps(MSG_IN)))
    assert len(frame) > CLIENT_MAX_SIZE

    async def main() -> tuple[str, bool, int | None]:
        async with serving(app_for(w)) as port, aiohttp.ClientSession() as session:
            ws = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=w.headers())
            await ws.send_str(json.dumps(HELLO))
            welcome = (await ws.receive_json())["type"]
            await ws.send_str(frame)
            await asyncio.sleep(0.3)
            result = (welcome, ws.closed, ws.close_code)
            await ws.close()
            return result

    welcome, closed, code = run(main())
    assert welcome == "welcome" and not closed and code is None
    assert [kind for _, kind in w.frames] == ["msg.in"]  # the frame reached on_frame whole


# --- /enroll keeps its own cap -------------------------------------------------------------------------------------


def padded_enroll_body(size: int) -> bytes:
    body = json.dumps(BODY).encode()
    return body + b" " * (size - len(body))  # trailing blanks keep it one strict JSON object


def enroll(w, fake_signer, sent: list[bytes]) -> list[int]:
    async def main() -> list[int]:
        app = app_for(w, signer_client=factory(fake_signer))
        async with serving(app) as port:
            return [status(await raw(port, data)) for data in sent]

    return run(main())  # type: ignore[no-any-return]


def test_an_enroll_body_at_its_cap_is_not_refused_as_too_large(tmp_path, fake):
    ok = padded_enroll_body(BODY_CAP)
    got = enroll(
        wiring(tmp_path), fake, [post("/enroll", ok, extra=JSON_TYPE), chunked("/enroll", ok, extra=JSON_TYPE)]
    )
    assert 413 not in got and len(got) == 2


@pytest.mark.parametrize(
    "size", [BODY_CAP + 1, 2 * BODY_CAP, CLIENT_MAX_SIZE, CLIENT_MAX_SIZE + 1, 4 * CLIENT_MAX_SIZE]
)
def test_an_enroll_body_over_its_cap_is_413_and_reaches_no_signer(tmp_path, fake, size):
    """The app limit (16 KiB) must not have become the enrol limit: 4 KiB + 1 .. 16 KiB is still refused."""
    big = padded_enroll_body(size)
    got = enroll(
        wiring(tmp_path), fake, [post("/enroll", big, extra=JSON_TYPE), chunked("/enroll", big, extra=JSON_TYPE)]
    )
    assert got == [413, 413] and fake.requests == []


def test_the_enroll_cap_is_below_the_app_limit_so_the_enroll_check_is_the_one_that_answers():
    assert BODY_CAP < CLIENT_MAX_SIZE
