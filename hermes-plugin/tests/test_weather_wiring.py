# SPDX-License-Identifier: Apache-2.0
"""The ``weather.request`` wiring in the adapter's frame router: its own task (the frame loop is not held by the
fetch), one live encoded answer with ``corr``, the configured settings, and no coordinate in the log (no network: the
fetch port is replaced by a fake)."""

from __future__ import annotations

import asyncio
import json
import logging
from types import SimpleNamespace
from typing import Any

from server_helpers import PROTOCOL, SCHEMA
from weather_helpers import COORD_TEXTS, normal

import test_adapter

adapter_module = test_adapter.adapter_module  # the fixture of test_adapter, used by name as a test argument
DEV = "0123456789abcdef"
REQUEST = json.loads((PROTOCOL / "fixtures" / "valid" / "weather.request.json").read_text(encoding="utf-8"))


class Table:
    def __init__(self) -> None:
        self.sent: list[tuple[str, str]] = []

    def send(self, device_id: str, text: str) -> bool:
        self.sent.append((device_id, text))
        return True


def routed(module: Any, weather: dict[str, Any]) -> tuple[Any, Table, asyncio.Event, list[str]]:
    adapter = test_adapter.new_adapter(module, {"lanes": ["assistant"], "home_lane": "assistant", "weather": weather})
    table, gate, urls = Table(), asyncio.Event(), []
    adapter.router.bind(table, SCHEMA, None, None)  # type: ignore[arg-type]

    async def fetch(url: str) -> object:
        urls.append(url)
        await gate.wait()
        return normal()

    adapter.router.weather._ports = adapter.router.weather._ports.__class__(
        fetch, *[getattr(adapter.router.weather._ports, f) for f in ("send", "stamp", "monotonic", "sleep")]
    )
    return adapter, table, gate, urls


async def route(adapter: Any, gate: asyncio.Event) -> bool:
    on_frame = adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), REQUEST)
    await asyncio.wait_for(on_frame, 2)
    waiting = bool(adapter.router._tasks) and not gate.is_set()
    gate.set()
    await asyncio.gather(*adapter.router._tasks)
    return waiting


def test_a_weather_request_is_answered_in_its_own_task(adapter_module, caplog) -> None:
    caplog.set_level(logging.DEBUG)
    adapter, table, gate, urls = routed(adapter_module, {"cache_minutes": 10})
    assert adapter.router.weather._cfg.cache_minutes == 10
    assert asyncio.run(route(adapter, gate)) is True  # the frame loop returned while the fetch waited
    [(to, text)] = table.sent
    frame = json.loads(text)
    assert to == DEV and frame["type"] == "weather.current" and frame["corr"] == REQUEST["id"] and "seq" not in frame
    assert len(urls) == 1 and adapter.router._tasks == set()
    assert not any(c in r.getMessage() for r in caplog.records for c in COORD_TEXTS)


def test_weather_disabled_answers_without_a_fetch(adapter_module) -> None:
    adapter, table, gate, urls = routed(adapter_module, {"enabled": False})
    asyncio.run(route(adapter, gate))
    [(_, text)] = table.sent
    assert json.loads(text)["body"] == {"reason": "disabled"} and urls == []
