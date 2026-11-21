# SPDX-License-Identifier: Apache-2.0
"""Probe routes for the request body limit tests (T1.336 QA): the real ``build_app`` plus test-only POST routes, added
before the runner freezes the router. ``/probe`` and ``/probe-json`` read the body and record its length; ``/noread``
answers without touching the body."""

from __future__ import annotations

from pathlib import Path

from aiohttp import web
from server_helpers import app_for, wiring


def probe_app(tmp_path: Path) -> tuple[web.Application, list[int]]:
    seen: list[int] = []

    async def read_probe(request: web.Request) -> web.Response:
        seen.append(len(await request.read()))
        return web.Response(text="ok")

    async def json_probe(request: web.Request) -> web.Response:
        await request.json()
        seen.append(request.content_length or 0)
        return web.Response(text="ok")

    async def no_read(request: web.Request) -> web.Response:
        return web.Response(text="ok")

    app = app_for(wiring(tmp_path))
    app.router.add_post("/probe", read_probe)
    app.router.add_post("/probe-json", json_probe)
    app.router.add_post("/noread", no_read)
    return app, seen
