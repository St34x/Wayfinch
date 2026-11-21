# SPDX-License-Identifier: Apache-2.0
"""Agent names of the lanes (protocol/README.md, "Agent names"): the profile of each lane from the gateway's route
table (a route, no route = the gateway's own profile, a target it does not serve = no name), which devices read
names (``hello.protocol`` 2 or more), ``welcome.agents`` built from the same table, a stored ``msg.out`` replayed to a
protocol-1 phone without ``agent``, and ``lane_routes.read`` over a stand-in running gateway."""

from __future__ import annotations

import json
import logging
import sys
from collections.abc import Callable, Iterator
from pathlib import Path
from types import ModuleType, SimpleNamespace
from typing import Any

import pytest
from server_helpers import SCHEMA

from glasses import lane_routes, outbound
from glasses.envelope_encode import encode
from glasses.lane_agents import AgentNames, Routes, key_names, plain, profile_of

ROUTED = {"glasses:work": "work", "glasses:lab": "lab", "glasses:spare": "ghost", "glasses:odd": "Not_A_Name"}
SERVED = frozenset({"default", "work", "lab", "Not_A_Name"})
ROUTES = Routes(lambda chat_id, _user: ROUTED.get(chat_id), SERVED, "default")
PHONE, OLD_PHONE = "0123456789abcdef", "fedcba9876543210"
HEADER = (1, "01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-11-15T10:00:00Z")
CORR = "01JABCDEFGHJKMNPQRSTVWXYZ1"


def names(*readers: str) -> AgentNames:
    table = AgentNames(ROUTES)
    for device_id in readers:
        table.hello(device_id, 2)
    return table


@pytest.mark.parametrize(
    ("lane", "expected"),
    [("work", "work"), ("lab", "lab"), ("assistant", "default"), ("spare", None), ("odd", None)],
)
def test_each_lane_gets_the_profile_of_its_route_and_no_route_is_the_gateways_own_profile(lane, expected):
    # spare: routed to a profile this gateway does not serve; odd: a name the protocol's profile pattern refuses
    assert profile_of(ROUTES, lane, PHONE) == expected


def test_a_route_match_that_failed_gives_no_name_never_the_home_profile():
    failed = Routes(lambda _chat, _user: "", SERVED, "default")
    assert profile_of(failed, "work", PHONE) is None


def test_the_route_is_matched_with_the_chat_id_of_the_lane_and_the_device_as_user():
    asked: list[tuple[str, str]] = []
    routes = Routes(lambda chat, user: asked.append((chat, user)) or None, SERVED, "default")  # type: ignore[func-returns-value]
    assert profile_of(routes, "work", PHONE) == "default"
    assert asked == [("glasses:work", PHONE)]


def test_only_a_device_whose_last_hello_said_protocol_2_or_more_gets_a_name():
    table = names(PHONE)
    table.hello(OLD_PHONE, 1)
    assert table.agent(PHONE, "work") == "work" and table.agent(PHONE, "assistant") == "default"
    assert table.agent(OLD_PHONE, "work") is None
    assert table.agent("1111111111111111", "work") is None  # no hello since the start: no name
    table.hello(PHONE, 1)  # the same phone, now with an older app
    assert table.agent(PHONE, "work") is None
    table.hello(PHONE, 255)
    assert table.agent(PHONE, "work") == "work"


def test_without_a_route_table_no_device_gets_a_name():
    table = AgentNames()
    table.hello(PHONE, 2)
    assert table.agent(PHONE, "work") is None and table.welcome(PHONE, ["work"]) == []


def test_an_unknown_lane_gets_no_agent_field_and_no_welcome_item():
    table = names(PHONE)
    frame = outbound.with_agent(outbound.msg_out("hi", "glasses:spare", None, HEADER), table.agent(PHONE, "spare"))
    assert "agent" not in frame["body"]
    assert table.welcome(PHONE, ["spare", "odd"]) == []


def test_welcome_agents_come_from_the_same_table_in_lane_order_once_per_lane():
    table = names(PHONE)
    items = table.welcome(PHONE, ["work", "assistant", "spare", "work", "lab"])
    assert items == [
        {"lane": "work", "profile": "work"},
        {"lane": "assistant", "profile": "default"},
        {"lane": "lab", "profile": "lab"},
    ]
    assert names().welcome(PHONE, ["work"]) == []  # a protocol-1 (or unknown) device: the key is left out


def test_each_lane_is_looked_up_once_per_device():
    calls: list[str] = []
    table = AgentNames(Routes(lambda chat, _user: calls.append(chat) or None, SERVED, "default"))  # type: ignore[func-returns-value]
    table.hello(PHONE, 2)
    assert [table.agent(PHONE, "work") for _ in range(3)] == ["default"] * 3
    assert calls == ["glasses:work"]


def test_the_agent_is_the_last_key_of_the_body_and_the_frame_is_schema_valid():
    frame = outbound.with_agent(outbound.as_delta(outbound.msg_out("hi", "glasses:work", CORR, HEADER)), "work")
    assert list(frame["body"])[-1] == "agent" and frame["body"]["kind"] == "delta"
    assert json.loads(encode(frame, SCHEMA))["body"]["agent"] == "work"
    assert outbound.with_agent(outbound.msg_out("hi", "glasses:work", None, HEADER), None) == outbound.msg_out(
        "hi", "glasses:work", None, HEADER
    )


def test_a_stored_named_frame_replayed_to_a_protocol_1_phone_is_byte_identical_to_one_built_without_a_name():
    named = encode(outbound.with_agent(outbound.msg_out('say "agent"', "glasses:work", CORR, HEADER), "work"), SCHEMA)
    bare = encode(outbound.msg_out('say "agent"', "glasses:work", CORR, HEADER), SCHEMA)
    table = names(PHONE)
    table.hello(OLD_PHONE, 1)
    assert table.replay(OLD_PHONE, [named, bare], SCHEMA) == [bare, bare]
    assert table.replay(PHONE, [named], SCHEMA) == [named]  # a phone that reads names keeps them
    assert plain(bare, SCHEMA) is bare


def test_plain_leaves_every_frame_but_a_named_msg_out_alone():
    other = json.dumps({"type": "agent.status", "body": {"agent": "x"}})
    assert plain(other, SCHEMA) == other


def test_metadata_is_logged_by_key_name_only():
    assert key_names(None) == [] and key_names({}) == []
    names = key_names({"thread_id": "t-secret", "chat_type": "dm", "x y": 1, 7: 2})
    assert names == ["<other>", "chat_type", "thread_id"]


# ---------------------------------------------------------------- lane_routes over a stand-in running gateway


def _install(mp: pytest.MonkeyPatch, match: Any, active: str) -> list[bool]:
    """Stand-in ``gateway.profile_routing`` and ``hermes_cli.profiles``; returns the ``multiplex`` flags asked."""
    asked: list[bool] = []
    routing, profiles = ModuleType("gateway.profile_routing"), ModuleType("hermes_cli.profiles")
    routing.match_profile_route = match  # type: ignore[attr-defined]

    def profiles_to_serve(multiplex: bool) -> list[tuple[str, Path]]:
        asked.append(multiplex)
        return [("default", Path("/h")), ("lab", Path("/h/p/lab"))] if multiplex else [(active, Path("/h"))]

    profiles.profiles_to_serve = profiles_to_serve  # type: ignore[attr-defined]
    profiles.get_active_profile_name = lambda: active  # type: ignore[attr-defined]
    for name, module in {"gateway": ModuleType("gateway"), "hermes_cli": ModuleType("hermes_cli")}.items():
        if name not in sys.modules:
            mp.setitem(sys.modules, name, module)
    mp.setitem(sys.modules, "gateway.profile_routing", routing)
    mp.setitem(sys.modules, "hermes_cli.profiles", profiles)
    return asked


@pytest.fixture
def hermes() -> Iterator[Callable[..., list[bool]]]:
    """Installs the stand-in Hermes modules for one test (an own MonkeyPatch: undone before the no-Hermes check)."""
    with pytest.MonkeyPatch.context() as mp:
        yield lambda match, active="default": _install(mp, match, active)


def _match(routes: list[Any], platform: str, chat_id: str | None = None, user_id: str | None = None) -> Any:
    for route in routes:
        if route.platform == platform and route.chat_id == chat_id:
            return route
    return None


def _runner(multiplex: bool) -> SimpleNamespace:
    routes = [SimpleNamespace(platform="glasses", chat_id="glasses:lab", profile="lab")]
    return SimpleNamespace(config=SimpleNamespace(multiplex_profiles=multiplex, profile_routes=routes))


def test_the_running_gateways_routes_name_the_lanes(hermes):
    asked = hermes(_match)
    routes = lane_routes.read(_runner(multiplex=True))
    assert routes is not None and asked == [True]
    assert [profile_of(routes, lane, PHONE) for lane in ("lab", "assistant")] == ["lab", "default"]


def test_without_multiplexing_every_lane_is_the_gateways_own_profile(hermes):
    hermes(_match, active="assistant")
    routes = lane_routes.read(_runner(multiplex=False))
    assert routes is not None
    assert [profile_of(routes, lane, PHONE) for lane in ("lab", "assistant")] == ["assistant", "assistant"]


def test_a_matcher_that_raises_gives_that_lane_no_name(hermes):
    def broken(*_a: Any, **_k: Any) -> Any:
        raise RuntimeError("bad route")

    hermes(broken)
    routes = lane_routes.read(_runner(multiplex=True))
    assert routes is not None and profile_of(routes, "lab", PHONE) is None


def test_no_runner_or_a_table_that_cannot_be_read_gives_no_names_with_one_warning_by_type(hermes, caplog):
    assert lane_routes.read(None) is None and lane_routes.read(SimpleNamespace(config=None)) is None
    hermes(_match)

    def unreadable(_multiplex: bool) -> list[tuple[str, Path]]:
        raise PermissionError("/h/p/secret-profile-dir")

    sys.modules["hermes_cli.profiles"].profiles_to_serve = unreadable  # type: ignore[attr-defined]
    with caplog.at_level(logging.WARNING, logger="glasses.lane_routes"):
        assert lane_routes.read(_runner(multiplex=True)) is None
    assert [r.getMessage() for r in caplog.records] == [
        "glasses adapter: no agent names (route table not read: PermissionError)"
    ]
