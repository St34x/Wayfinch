# SPDX-License-Identifier: Apache-2.0
"""WS server (T1.336), the explicit request body limit: ``build_app`` states ``client_max_size`` itself instead of
relying on aiohttp's 1 MiB default, so a later handler that reads a body (``request.read()``) is bounded by our
constant. The test adds a probe route that does so; ``/ws`` and ``/enroll`` read no body this way (``/enroll`` has its
own ``BODY_CAP``)."""

from __future__ import annotations

import asyncio

import aiohttp
from aiohttp import web
from server_helpers import app_for, serving, wiring

from glasses.enroll import BODY_CAP
from glasses.server import CLIENT_MAX_SIZE

ONE_MIB = 1024 * 1024


async def _read_probe(request: web.Request) -> web.Response:
    body = await request.read()
    return web.json_response({"read": len(body)})


async def _post(tmp_path, size: int) -> tuple[int, str]:
    app = app_for(wiring(tmp_path))
    app.router.add_post("/probe", _read_probe)  # test-only route, added before the runner freezes the router
    async with serving(app) as port, aiohttp.ClientSession() as session:
        response = await session.post(f"http://127.0.0.1:{port}/probe", data=b"x" * size)
        async with response:
            return response.status, await response.text()


def test_a_body_at_the_limit_is_read_by_a_handler(tmp_path):
    status, text = asyncio.run(asyncio.wait_for(_post(tmp_path, CLIENT_MAX_SIZE), 20))
    assert status == 200
    assert text == f'{{"read": {CLIENT_MAX_SIZE}}}'


def test_a_body_one_byte_over_the_limit_is_refused_with_413(tmp_path):
    status, _ = asyncio.run(asyncio.wait_for(_post(tmp_path, CLIENT_MAX_SIZE + 1), 20))
    assert status == 413


def test_build_app_states_the_limit_itself(tmp_path):
    assert app_for(wiring(tmp_path))._client_max_size == CLIENT_MAX_SIZE


def test_the_limit_is_not_below_the_enroll_cap_and_well_under_the_aiohttp_default():
    assert CLIENT_MAX_SIZE >= BODY_CAP
    assert CLIENT_MAX_SIZE <= ONE_MIB // 16
