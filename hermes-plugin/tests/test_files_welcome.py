# SPDX-License-Identifier: Apache-2.0
"""``welcome.limits.maxUpload``: the upload cap for a level-4 device while ``/files/`` is on, absent otherwise."""

from __future__ import annotations

import asyncio
import copy
import json

import pytest
from aiohttp.test_utils import TestClient, TestServer
from files_helpers import make_app, make_store
from server_auth_helpers import creds
from server_helpers import HELLO, wiring


async def _welcome_limits(app: object, token: str, protocol: int) -> dict[str, int]:
    hello = copy.deepcopy(HELLO)
    hello["body"]["protocol"] = protocol
    async with TestClient(TestServer(app, host="127.0.0.1")) as client:  # type: ignore[arg-type]
        ws = await client.ws_connect("/ws", headers=creds(token))
        await ws.send_str(json.dumps(hello))
        welcome = json.loads((await ws.receive()).data)
        await ws.close()
        return welcome["body"]["limits"]


@pytest.mark.parametrize(
    ("protocol", "settings", "expected"),
    [
        (4, {}, 524_288_000),  # the default: 500 MiB, the edge example's client_max_body_size 500m
        (4, {"max_upload_bytes": 0}, 0),
        (4, {"enabled": False}, None),
        (3, {}, None),
    ],
)
def test_the_welcome_carries_the_upload_cap_only_for_a_level_4_device_with_attachments_on(
    tmp_path, protocol, settings, expected
):
    w = wiring(tmp_path)
    store = make_store(tmp_path, **settings)
    limits = asyncio.run(_welcome_limits(make_app(w, store), w.token, protocol))
    assert limits.get("maxUpload") == expected
    assert limits["maxFrame"] == 65_536
