# SPDX-License-Identifier: Apache-2.0
"""The display name and description of each lane on ``welcome.agents`` (``name``, ``about``): taken from the config's
``agents.name`` / ``agents.about`` (written by the server's operator, never by an agent), sent only on the items of
the lanes a protocol-2 phone holds, each key left out when the lane has none, and a value the wire would refuse never
sent. The config check refuses an empty, too long, multi-line or control-character value and a lane outside ``lanes``,
naming the key, never the value.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import pytest
from server_helpers import SCHEMA, wiring
from signer_registry_helpers import FP, SIGNER_UID, publish

from glasses import config as gcfg
from glasses import server_session
from glasses.lane_agents import AgentNames
from glasses.registry import Device
from glasses.registry_signer_file import SignerFileRegistry

from test_adapter import adapter_module, new_adapter  # noqa: F401 - the fixture is used by name
from test_lane_agents import ROUTES
from test_lane_agents_wiring import _first_frames, fixed_clock  # noqa: F401 - the fixture is used by name

_PHONE = "0123456789abcdef"
_CONFIG = ("assistant", "lab", "beta")
_ABOUT_120 = "Builds and fixes the code; " + "x" * 93


def _device(tmp_path: Path, lanes: tuple[str, ...]) -> Device:
    """The published device as the plugin reads it: the signer's file, granted against the config lanes."""
    _target, _device, token = publish(tmp_path, lanes=lanes)
    found, _tombstoned = SignerFileRegistry(tmp_path / "public", SIGNER_UID, grant=_CONFIG).lookup(token, FP)
    assert found is not None
    return found


def _agents(device: Device, labels: dict[str, str], about: dict[str, str], protocol: int = 2) -> Any:
    names = AgentNames(ROUTES, labels=labels, about=about)
    names.hello(device.device_id, protocol)
    frame = server_session._welcome(device, 1, 30, names)
    assert SCHEMA.is_valid(json.loads(json.dumps(frame)))
    return frame["body"].get("agents")


def test_a_named_lane_carries_its_name_and_a_lane_without_one_carries_none(tmp_path):
    agents = _agents(_device(tmp_path, ("lab", "beta")), {"lab": "Developer"}, {})
    assert agents == [{"lane": "lab", "profile": "lab", "name": "Developer"}, {"lane": "beta", "profile": "default"}]


def test_an_about_of_exactly_120_characters_is_sent_whole_and_no_about_leaves_the_key_out(tmp_path):
    agents = _agents(_device(tmp_path, ("lab", "beta")), {}, {"lab": _ABOUT_120})
    assert len(_ABOUT_120) == 120
    assert agents == [{"lane": "lab", "profile": "lab", "about": _ABOUT_120}, {"lane": "beta", "profile": "default"}]


def test_name_and_about_come_after_lane_and_profile_and_keep_non_ascii_text(tmp_path):
    (item,) = _agents(_device(tmp_path, ("lab",)), {"lab": "Разработчик"}, {"lab": "Пишет код"}) or []
    assert list(item) == ["lane", "profile", "name", "about"]
    assert (item["name"], item["about"]) == ("Разработчик", "Пишет код")


def test_labels_of_lanes_the_phone_does_not_hold_are_never_sent(tmp_path):
    labels = {"assistant": "Front desk", "lab": "Developer", "beta": "Beta"}
    agents = _agents(_device(tmp_path, ("beta",)), labels, {"assistant": "Answers first"})
    assert agents == [{"lane": "beta", "profile": "default", "name": "Beta"}]


def test_a_protocol_1_phone_gets_no_agents_and_so_no_label(tmp_path):
    assert _agents(_device(tmp_path, ("lab",)), {"lab": "Developer"}, {"lab": "Builds"}, protocol=1) is None


@pytest.mark.parametrize("text", ["", "x" * 121, "Dev\n", "Dev\nOps", "Dev\x07", "\u202eveD", "Dev\u2028", "Dev\x85"])
def test_a_text_the_wire_would_refuse_is_left_out_and_the_welcome_stays_valid(tmp_path, text):
    (item,) = _agents(_device(tmp_path, ("lab",)), {"lab": text}, {"lab": text}) or []
    assert item == {"lane": "lab", "profile": "lab"}


def test_a_name_of_65_characters_is_left_out_but_its_about_is_sent(tmp_path):
    (item,) = _agents(_device(tmp_path, ("lab",)), {"lab": "n" * 65}, {"lab": "a" * 65}) or []
    assert item == {"lane": "lab", "profile": "lab", "about": "a" * 65}


def test_the_router_takes_the_labels_from_the_config(adapter_module):  # noqa: F811 - the imported fixture
    extra = {
        "lanes": list(_CONFIG),
        "home_lane": "assistant",
        "agents": {"name": {"lab": "Developer", "beta": "Beta"}, "about": {"lab": "Builds and fixes the code"}},
    }
    names = new_adapter(adapter_module, extra).router.names
    assert dict(names.labels) == {"lab": "Developer", "beta": "Beta"}
    assert dict(names.about) == {"lab": "Builds and fixes the code"}
    assert new_adapter(adapter_module, {"lanes": list(_CONFIG), "home_lane": "assistant"}).router.names.labels == {}


def test_the_welcome_on_the_wire_carries_the_labels_for_a_protocol_2_phone(
    tmp_path,
    fixed_clock,  # noqa: F811 - the imported fixture
):
    w = wiring(tmp_path, ("assistant", "work"))
    table = AgentNames(ROUTES, labels={"work": "Worker", "spare": "Spare"}, about={"assistant": "Answers first"})
    (welcome,) = _first_frames(w, 2, 1, agent_names=table)
    frame = json.loads(welcome)
    assert SCHEMA.is_valid(frame)
    assert frame["body"]["agents"] == [
        {"lane": "assistant", "profile": "default", "about": "Answers first"},
        {"lane": "work", "profile": "work", "name": "Worker"},
    ]


_BASE = {"lanes": ["assistant", "lab"], "home_lane": "assistant"}


@pytest.mark.parametrize(
    ("agents", "where"),
    [
        ({"name": {"lab": "Quill\n"}}, "agents.name"),  # a trailing line feed, which the pattern's $ lets through
        ({"about": {"lab": "Quarry\n"}}, "agents.about"),
        ({"about": {"lab": ""}}, "agents.about"),  # 1-120 characters
        ({"name": {"fin": "Treasurer"}}, "agents.name"),  # a lane that is not one of lanes
        ({"about": {"fin": "Ledgers"}}, "agents.about"),
    ],
)
def test_the_config_check_refuses_the_value_and_names_only_the_key(agents, where):
    result = gcfg.check({**_BASE, "agents": agents})
    assert result.config is None
    (message,) = result.errors
    assert message.startswith(where), message
    assert not any(word in message for word in ("Quill", "Quarry", "Treasurer", "Ledgers")), message


def test_with_empty_lanes_any_lane_name_may_carry_a_label():
    result = gcfg.check({"lanes": [], "agents": {"name": {"beta": "Beta"}, "about": {"lab": "Builds"}}})
    assert (result.errors, result.warnings) == ([], [])
    assert result.config is not None
    assert (result.config.agent_names, result.config.agent_about) == ((("beta", "Beta"),), (("lab", "Builds"),))
