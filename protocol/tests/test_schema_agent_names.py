# SPDX-License-Identifier: Apache-2.0
"""The optional agent names: `msg.out.agent` and `welcome.agents` (lane -> Hermes profile, server-written).

Both fields are optional, so a frame without them (an older server) stays valid; both are the last property of their
body, so the generated Kotlin constructors keep their positional order for existing callers; values follow the
`$defs/profile` and `$defs/lane` patterns and `welcome.agents` is bounded like `welcome.lanes` (32 items, unique).
"""

import pytest

from test_schema import assert_invalid, assert_valid, frame

PROFILES_OK = ["default", "helper", "0x", "a-b_c", "a" * 64]
PROFILES_BAD = ["", "Helper", "-helper", "_helper", "a" * 65, "helper\n", "helper\r", "h\u0435lper", "helper ", "a.b"]
NOT_STRINGS = [None, 7, True, ["helper"], {"name": "helper"}]
LANES_BAD = ["Work", "9work", "a" * 33, "work\n", ""]


def _msg_out(**fields):
    f = frame("msg.out")
    f["body"].update(fields)
    return f


def _welcome(agents):
    f = frame("welcome")
    f["body"]["agents"] = agents
    return f


def _item(lane="work", profile="helper"):
    return {"lane": lane, "profile": profile}


def test_frames_without_the_new_fields_stay_valid(schema, validator):
    assert_valid(validator, frame("msg.out"))
    assert_valid(validator, frame("welcome"))
    assert "agent" not in schema["$defs"]["body.msg.out"]["required"]
    assert "agents" not in schema["$defs"]["body.welcome"]["required"]


def test_the_new_fields_are_the_last_property_of_their_body(schema):
    # level 4 appended `file` after `agent` (protocol/README.md "Attachments"): new keys only ever go last
    assert list(schema["$defs"]["body.msg.out"]["properties"])[-2:] == ["agent", "file"]
    assert list(schema["$defs"]["body.welcome"]["properties"])[-1] == "agents"


def test_agent_is_a_profile_and_agents_items_are_lane_and_profile(schema):
    assert schema["$defs"]["body.msg.out"]["properties"]["agent"]["$ref"] == "#/$defs/profile"
    agents = schema["$defs"]["body.welcome"]["properties"]["agents"]
    assert (agents["maxItems"], agents["uniqueItems"]) == (32, True)
    item = agents["items"]
    assert {k: item["properties"][k] for k in ("lane", "profile")} == {
        "lane": {"$ref": "#/$defs/lane"},
        "profile": {"$ref": "#/$defs/profile"},
    }
    assert (item["required"], item["additionalProperties"]) == (["lane", "profile"], False)


@pytest.mark.parametrize("profile", PROFILES_OK)
def test_msg_out_agent_accepts_a_profile_name(validator, profile):
    assert_valid(validator, _msg_out(agent=profile))
    assert_valid(validator, _welcome([_item(profile=profile)]))


@pytest.mark.parametrize("value", PROFILES_BAD + NOT_STRINGS)
def test_msg_out_agent_refuses_a_value_outside_the_profile_pattern(validator, value):
    assert_invalid(validator, _msg_out(agent=value))


@pytest.mark.parametrize("value", PROFILES_BAD + NOT_STRINGS)
def test_welcome_agents_refuses_a_profile_outside_its_pattern(validator, value):
    assert_invalid(validator, _welcome([_item(profile=value)]))


@pytest.mark.parametrize("lane", LANES_BAD + NOT_STRINGS)
def test_welcome_agents_refuses_a_lane_outside_its_pattern(validator, lane):
    assert_invalid(validator, _welcome([_item(lane=lane)]))


def test_msg_out_agent_beside_notice_and_long_ref(validator):
    notice = frame("msg.out", body={"kind": "notice", "text": "done", "chatId": "glasses:work", "final": True})
    notice["body"]["notice"] = {"kind": "kanban_done"}
    notice["body"]["agent"] = "helper"
    assert_valid(validator, notice)


def test_welcome_agents_empty_one_and_32_items_are_valid(validator):
    assert_valid(validator, _welcome([]))
    assert_valid(validator, _welcome([_item()]))
    assert_valid(validator, _welcome([_item(f"l{i}", f"p{i}") for i in range(32)]))


def test_welcome_agents_33_items_are_refused(validator):
    assert_invalid(validator, _welcome([_item(f"l{i}", f"p{i}") for i in range(33)]))


def test_welcome_agents_a_repeated_item_is_refused(validator):
    assert_invalid(validator, _welcome([_item(), _item()]))


@pytest.mark.parametrize(
    "item",
    [
        {"lane": "work"},
        {"profile": "helper"},
        {},
        {"lane": "work", "profile": "helper", "label": "Helper"},
        {"lane": "work", "profile": "helper", "agent": "helper"},
        "work",
        ["work", "helper"],
        None,
    ],
)
def test_welcome_agents_item_is_exactly_lane_and_profile(validator, item):
    assert_invalid(validator, _welcome([item]))


@pytest.mark.parametrize("agents", [None, {"work": "helper"}, "work=helper", 1])
def test_welcome_agents_is_a_list(validator, agents):
    assert_invalid(validator, _welcome(agents))


@pytest.mark.parametrize("level", [1, 2])
def test_hello_protocol_levels_1_and_2_are_valid(validator, level):
    f = frame("hello")
    f["body"]["protocol"] = level
    assert_valid(validator, f)
