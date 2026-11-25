# SPDX-License-Identifier: Apache-2.0
"""The reply-channel frames of protocol level 3: `reply.channel` (S→D) and `reply.channel.set` (D→S).

`reply.channel` carries the choice in effect and the offered channels by platform name and a bounded display label,
nothing else; it is ephemeral (no `seq`). `reply.channel.set` carries one platform name and nothing else, so a phone can
never name a chat, user, address or profile. Each case below is a frame the schema must refuse; the valid base frames
come from the golden fixtures.
"""

import copy
import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

PROTO = Path(__file__).resolve().parent.parent
SCHEMA = json.loads((PROTO / "envelope.schema.json").read_text(encoding="utf-8"))
V = Draft202012Validator(SCHEMA)


def _fixture(name):
    return json.loads((PROTO / "fixtures" / "valid" / name).read_text(encoding="utf-8"))


def _set_frame(platform):
    frame = _fixture("reply.channel.set.json")
    frame["body"]["platform"] = platform
    return frame


def _channel_frame(**item):
    frame = _fixture("reply.channel.json")
    frame["body"]["channels"][0].update(item)
    return frame


def _items(count):
    return [{"platform": f"platform{n:02d}", "label": f"Platform {n}"} for n in range(count)]


def test_the_valid_fixtures_of_both_frames_pass():
    for name in (
        "reply.channel.json",
        "reply.channel-app-only.json",
        "reply.channel-sixteen.json",
        "reply.channel.set.json",
        "reply.channel.set-glasses.json",
        "error-reply-channel-unavailable.json",
    ):
        assert V.is_valid(_fixture(name)), name


@pytest.mark.parametrize("extra", ["chatId", "chat_id", "profile", "userId", "homeChannel", "channel"])
def test_a_set_frame_with_any_field_beside_platform_is_invalid(extra):
    frame = _set_frame("telegram")
    frame["body"][extra] = "990011223344"
    assert not V.is_valid(frame)


@pytest.mark.parametrize(
    "platform",
    [
        "Telegram",
        "GLASSES",
        "glasses ",
        "",
        "t" * 33,
        "tele gram",
        "t\u0435legram",
        "telegram\u200b",
        "1telegram",
        7,
        None,
    ],
)
def test_a_set_frame_whose_platform_is_off_the_platform_pattern_is_invalid(platform):
    assert not V.is_valid(_set_frame(platform))


def test_a_platform_of_32_characters_is_the_longest_valid_one():
    assert V.is_valid(_set_frame("t" * 32))


def test_seventeen_channels_are_invalid_and_sixteen_valid():
    frame = _fixture("reply.channel.json")
    frame["body"]["channels"] = _items(16)
    assert V.is_valid(frame)
    frame["body"]["channels"] = _items(17)
    assert not V.is_valid(frame)


def test_the_same_channel_twice_is_invalid():
    frame = _fixture("reply.channel.json")
    frame["body"]["channels"] = frame["body"]["channels"] * 2
    assert not V.is_valid(frame)


@pytest.mark.parametrize(
    "label",
    [
        "",
        "T" * 65,
        "Tele\u202egram",
        "Tele\u2066gram",
        "Telegram\u200f",
        "Tele\u200egram",
        "\u061cTelegram",
        "Tele\u0000gram",
        "Tele\u001bgram",
        "Tele\u0085gram",
        "Tele\ngram",
        "Telegram\n",
        "Tele\u2028gram",
    ],
)
def test_a_label_that_is_empty_too_long_or_holds_a_control_or_bidi_character_is_invalid(label):
    assert not V.is_valid(_channel_frame(label=label))


@pytest.mark.parametrize("label", ["T" * 64, "\U0001f4ac" * 64, "Slack (work)", "Телеграм"])
def test_a_one_line_label_of_up_to_64_characters_is_valid(label):
    assert V.is_valid(_channel_frame(label=label))


def test_a_reply_channel_frame_with_an_extra_body_field_is_invalid():
    frame = _fixture("reply.channel.json")
    frame["body"]["homeChannel"] = "990011223344"
    assert not V.is_valid(frame)


@pytest.mark.parametrize("extra", ["chatId", "homeChannel", "userId", "profile"])
def test_a_channel_item_with_a_field_beside_platform_and_label_is_invalid(extra):
    assert not V.is_valid(_channel_frame(**{extra: "990011223344"}))


@pytest.mark.parametrize("missing", ["current", "channels"])
def test_a_reply_channel_frame_without_current_or_channels_is_invalid(missing):
    frame = _fixture("reply.channel.json")
    del frame["body"][missing]
    assert not V.is_valid(frame)


def test_a_reply_channel_frame_with_seq_is_invalid():
    frame = _fixture("reply.channel.json")
    frame["seq"] = 1
    assert not V.is_valid(frame)


def test_a_set_frame_with_seq_is_invalid():
    frame = _fixture("reply.channel.set.json")
    frame["seq"] = 1
    assert not V.is_valid(frame)


def test_both_bodies_are_closed_and_name_only_their_fields():
    channel = SCHEMA["$defs"]["body.reply.channel"]
    item = channel["properties"]["channels"]["items"]
    chosen = SCHEMA["$defs"]["body.reply.channel.set"]
    assert channel["additionalProperties"] is False and set(channel["properties"]) == {"current", "channels"}
    assert item["additionalProperties"] is False and set(item["properties"]) == {"platform", "label"}
    assert chosen["additionalProperties"] is False and set(chosen["properties"]) == {"platform"}
    assert chosen["required"] == ["platform"]


def test_the_level_text_names_level_3():
    text = SCHEMA["$defs"]["body.hello"]["properties"]["protocol"]["description"]
    assert "3 = level 2 and the device reads `reply.channel` and may send `reply.channel.set`" in text


def test_long_ref_is_unchanged():
    long_ref = SCHEMA["$defs"]["body.msg.out"]["properties"]["longRef"]
    assert set(long_ref["properties"]) == {"id", "channel", "profile", "status", "fullText", "truncated"}
    assert copy.deepcopy(long_ref["properties"]["channel"]) == {"$ref": "#/$defs/platform"}
