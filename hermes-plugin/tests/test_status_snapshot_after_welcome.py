# SPDX-License-Identifier: Apache-2.0
"""The ``agent.status`` snapshot of the device's lanes follows ``welcome`` at once, before any replayed frame."""

from __future__ import annotations

import json
from typing import Any

import aiohttp
from server_helpers import wiring

from test_server_session import hello
from test_server_session import run as run_session

SNAPSHOT = [json.dumps({"snap": "assistant"}), json.dumps({"snap": "work"})]
REPLAY = [json.dumps({"replay": 1}), json.dumps({"replay": 2})]


def test_snapshot_goes_between_welcome_and_the_replay(tmp_path: Any) -> None:
    w = wiring(tmp_path)
    asked: list[Any] = []

    async def on_hello(device_id: str, acked: int, conn: Any) -> tuple[int, list[str]]:
        return acked + 1, list(REPLAY)

    def snapshot(device: Any) -> list[str]:
        asked.append(device.device_id)
        return list(SNAPSHOT)

    async def scenario(ws: aiohttp.ClientWebSocketResponse) -> list[Any]:
        first = await hello(ws)
        rest = [json.loads((await ws.receive(timeout=5)).data) for _ in range(4)]
        return [first, *rest]

    got = run_session(w, scenario, on_hello=on_hello, status_snapshot=snapshot)
    assert got[0]["type"] == "welcome"
    assert got[1:] == [json.loads(t) for t in [*SNAPSHOT, *REPLAY]]
    assert asked == [w.device.device_id]
