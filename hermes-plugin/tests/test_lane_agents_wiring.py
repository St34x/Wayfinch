# SPDX-License-Identifier: Apache-2.0
"""Agent names on the wire: every ``msg.out`` part of an answer names the lane's profile for a phone that said
``hello.protocol`` 2, a protocol-1 phone gets frames byte-identical to the ones built without names (answers,
``welcome`` and the replay), ``welcome.agents`` lists the device's lanes from the route table, and the adapter wires
the router's table into the server and takes the routes from the running gateway at ``connect()``."""

from __future__ import annotations

import asyncio
import copy
import json
import sys
from types import SimpleNamespace
from typing import Any

import aiohttp
import pytest
from edge_helpers import short_dir
from server_helpers import HELLO, SCHEMA, Wiring, wiring
from signer_registry_helpers import publish

from glasses import outbound, server, server_session
from glasses.envelope_encode import encode
from glasses.lane_agents import AgentNames, Routes

import test_adapter
from test_adapter import ROUTER_MODULE, adapter_module, new_adapter  # noqa: F401 - the fixture is used by name
from test_adapter_edge_registry import _extra, _state, as_signer  # noqa: F401 - the fixture is used by name
from test_lane_agents import _match, _runner, hermes  # noqa: F401 - the fixture is used by name
from test_server_session import run as run_session

ULID, TS = "01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-11-15T10:00:00Z"
ROUTED = {"glasses:work": "work", "glasses:spare": "ghost"}
ROUTES = Routes(lambda chat_id, _user: ROUTED.get(chat_id), frozenset({"default", "work"}), "default")
NEW, OLD = "0123456789abcdef", "fedcba9876543210"
EXTRA = {"lanes": ["assistant", "work", "spare"], "home_lane": "assistant"}


@pytest.fixture
def router(adapter_module, monkeypatch):  # noqa: F811 - the imported fixture
    adapter = new_adapter(adapter_module, EXTRA)
    adapter.router.bind(SimpleNamespace(send=lambda *_: True), SCHEMA)  # type: ignore[arg-type]
    adapter.router.names.routes = ROUTES
    adapter.router.names.hello(NEW, 2)
    adapter.router.names.hello(OLD, 1)
    module = sys.modules[ROUTER_MODULE]
    monkeypatch.setattr(module, "_ulid", lambda: ULID)
    monkeypatch.setattr(module, "_now", lambda: TS)
    return adapter.router


def _today(text: str, chat_id: str, final: bool) -> str:
    """The frame as the router built it before agent names existed (msg_out, as_delta, encode)."""
    frame = outbound.msg_out(text, chat_id, None, (1, ULID, TS))
    return encode(frame if final else outbound.as_delta(frame), SCHEMA)


@pytest.mark.parametrize(("lane", "agent"), [("work", "work"), ("assistant", "default")])
def test_every_part_of_an_answer_names_the_lanes_profile_for_a_protocol_2_phone(router, lane, agent):
    builds = router.answer(f"glasses:{lane}", "x" * 3000, None)  # two parts: a delta, then the final one
    frames = [json.loads(build(NEW, 1)) for build in builds]
    assert [f["body"]["kind"] for f in frames] == ["delta", "answer"]
    assert [f["body"]["agent"] for f in frames] == [agent, agent]
    assert all(list(f["body"])[-1] == "agent" and SCHEMA.is_valid(f) for f in frames)


def test_a_protocol_1_phone_gets_byte_identical_frames_as_before(router):
    builds = router.answer("glasses:work", "x" * 3000, None)
    assert [build(OLD, 1) for build in builds] == [
        _today("x" * 2048, "glasses:work", False),
        _today("x" * 952, "glasses:work", True),
    ]


def test_an_unknown_lane_gets_no_agent_field(router):
    (build,) = router.answer("glasses:spare", "hi", None)  # routed to a profile this gateway does not serve
    assert build(NEW, 1) == _today("hi", "glasses:spare", True)


# ---------------------------------------------------------------- welcome and replay over the real session


@pytest.fixture
def fixed_clock(monkeypatch):
    monkeypatch.setattr(server_session, "_ulid", lambda: ULID)
    monkeypatch.setattr(server_session, "_now", lambda: TS)


def _first_frames(w: Wiring, protocol: int, count: int, **changes: Any) -> list[str]:
    async def scenario(ws: aiohttp.ClientWebSocketResponse) -> list[str]:
        frame = copy.deepcopy(HELLO)
        frame["body"]["protocol"] = protocol
        await ws.send_str(json.dumps(frame))
        return [(await ws.receive(timeout=5)).data for _ in range(count)]

    got: list[str] = run_session(w, scenario, **changes)
    return got


def _device(tmp_path: Any) -> Wiring:
    return wiring(tmp_path, ("assistant", "work", "spare"))


def _table() -> AgentNames:
    return AgentNames(ROUTES)


def test_welcome_agents_list_the_devices_lanes_from_the_route_table_for_protocol_2(tmp_path, fixed_clock):
    (welcome,) = _first_frames(_device(tmp_path), 2, 1, agent_names=_table())
    frame = json.loads(welcome)
    assert SCHEMA.is_valid(frame) and list(frame["body"])[-1] == "agents"
    assert frame["body"]["agents"] == [{"lane": "assistant", "profile": "default"}, {"lane": "work", "profile": "work"}]


@pytest.mark.parametrize("table", [_table, lambda: AgentNames(None)])
def test_a_protocol_1_welcome_is_byte_identical_to_the_one_without_agent_names(tmp_path, fixed_clock, table):
    w = _device(tmp_path)
    (before,) = _first_frames(w, 1, 1)
    (after,) = _first_frames(w, 1, 1, agent_names=table())
    (no_routes,) = _first_frames(w, 2, 1, agent_names=AgentNames(None))
    assert after == before == no_routes and "agents" not in json.loads(before)["body"]


@pytest.mark.parametrize(("protocol", "named"), [(1, False), (2, True)])
def test_a_stored_named_answer_is_replayed_without_agent_to_a_protocol_1_phone(tmp_path, fixed_clock, protocol, named):
    stored = encode(outbound.with_agent(outbound.msg_out("q1", "glasses:work", None, (5, ULID, TS)), "work"), SCHEMA)

    async def on_hello(_device_id: str, _acked: int, _conn: Any) -> tuple[int, list[str]]:
        return 5, [stored]

    _welcome, replayed = _first_frames(_device(tmp_path), protocol, 2, agent_names=_table(), on_hello=on_hello)
    bare = encode(outbound.msg_out("q1", "glasses:work", None, (5, ULID, TS)), SCHEMA)
    assert replayed == (stored if named else bare)


def test_the_adapter_wires_the_routers_table_into_the_server_and_reads_the_gateways_routes(
    adapter_module,  # noqa: F811 - the imported fixture
    tmp_path,
    as_signer,  # noqa: F811 - the imported fixture
    hermes,  # noqa: F811 - the imported fixture
):
    publish(tmp_path)
    _state(tmp_path)
    hermes(_match)
    with short_dir() as d:
        adapter = test_adapter.new_adapter(adapter_module, {**_extra(d / "edge.sock", tmp_path), **EXTRA})
        adapter.gateway_runner = _runner(multiplex=True)

        async def main() -> tuple[Any, Any]:
            assert await adapter.connect() is True
            try:
                return adapter._edge.runner.app[server._DEPS].agent_names, adapter.router.names.routes
            finally:
                await adapter.disconnect()

        wired, routes = asyncio.run(main())
    assert wired is adapter.router.names and routes is not None
    adapter.router.names.hello(NEW, 2)
    assert adapter.router.names.agent(NEW, "lab") == "lab"
