# SPDX-License-Identifier: Apache-2.0
"""T1.06b: duplicate object keys are refused at parse, without echo (protocol/README.md, Limits and validation notes);
moved out of ``test_envelope_rules.py`` (size limit), its helpers imported from there."""

from __future__ import annotations

import json

import pytest

from glasses import envelope_scan
from glasses.envelope import InvalidJson, decode

from test_envelope_rules import MARKER, VALIDATOR, assert_no_echo, load

# ---------------------------------------------------------------------------------------- duplicate keys


def duplicated(where: str) -> str:
    frame = load("valid/skill.result.json")
    raw = json.dumps(frame)
    if where == "top":
        return raw.replace('"v": 1', f'"v": 1, "v": 1, "{MARKER}": 1', 1)
    if where == "body":
        return raw.replace('"status": "ok"', f'"status": "ok", "status": "{MARKER}"', 1)
    if where == "nested":
        return raw.replace('"percent": 30', f'"percent": 30, "x": [{{"k": 1, "k": "{MARKER}"}}]', 1)
    return raw.replace('"type": "skill.result"', f'"type": "skill.result", "\\u0074ype": "{MARKER}"', 1)


@pytest.mark.parametrize("where", ["top", "body", "nested", "escaped"])
def test_duplicate_keys_are_refused_without_echo(where: str) -> None:
    with pytest.raises(InvalidJson) as caught:
        decode(duplicated(where), VALIDATOR)
    assert_no_echo(caught.value)


def test_the_same_key_in_sibling_objects_is_accepted() -> None:
    frame = load("valid/skill.result.json")
    frame["body"]["output"] = {"a": {"k": 1}, "b": {"k": 2}, "c": [{"k": 3}, {"k": 4}]}
    assert decode(json.dumps(frame), VALIDATOR) == frame


def test_two_top_level_type_keys_are_refused_as_duplicates() -> None:
    raw = json.dumps(load("valid/msg.in.json")).replace('"type": "msg.in"', '"type": "audio.chunk", "type": "msg.in"')
    assert envelope_scan.scan(raw).top_level_types == frozenset({"audio.chunk", "msg.in"})
    assert json.loads(raw)["type"] == "msg.in"  # a parser that keeps the last key would read msg.in
    with pytest.raises(InvalidJson) as caught:
        decode(raw, VALIDATOR)
    assert_no_echo(caught.value)
