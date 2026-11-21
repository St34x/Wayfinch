# SPDX-License-Identifier: Apache-2.0
"""The optional display name and description of a `welcome.agents` item (`name`, `about`): server-written from the
server operator's config, one line, `name` 1-64 and `about` 1-120 characters counted in code points, no control or
bidi override character; an item without them stays valid (an older server), and both come after `lane` and
`profile` so the generated Kotlin constructor keeps its positional order.
"""

import pytest

from test_schema import assert_invalid, assert_valid, frame

_FORBIDDEN = [
    "\n",
    "\r",
    "\t",
    "\x00",
    "\x07",
    "\x1f",
    "\x7f",
    "\x85",
    "\x9f",
    "\u2028",
    "\u2029",
    "\u202a",
    "\u202e",
    "\u2066",
    "\u2069",
]
_NOT_STRINGS = [None, 7, True, ["Dev"], {"text": "Dev"}]
_LIMITS = {"name": 64, "about": 120}


def _welcome(**fields):
    f = frame("welcome")
    f["body"]["agents"] = [{"lane": "work", "profile": "helper", **fields}]
    return f


def test_an_item_without_name_and_about_stays_valid_and_they_follow_lane_and_profile(schema, validator):
    assert_valid(validator, _welcome())
    item = schema["$defs"]["body.welcome"]["properties"]["agents"]["items"]
    assert list(item["properties"]) == ["lane", "profile", "name", "about"]
    assert item["required"] == ["lane", "profile"]


@pytest.mark.parametrize("key", ["name", "about"])
def test_a_text_of_one_character_up_to_its_limit_is_valid(validator, key):
    for text in ("D", "Developer", "Разработчик", "x" * _LIMITS[key], "\U0001f916" * _LIMITS[key]):
        assert_valid(validator, _welcome(**{key: text}))


@pytest.mark.parametrize("key", ["name", "about"])
def test_an_empty_text_or_one_over_its_limit_is_refused(validator, key):
    for text in ("", "x" * (_LIMITS[key] + 1), "\U0001f916" * (_LIMITS[key] + 1)):
        assert_invalid(validator, _welcome(**{key: text}))


@pytest.mark.parametrize("key", ["name", "about"])
@pytest.mark.parametrize("char", _FORBIDDEN)
def test_a_control_or_bidi_override_character_anywhere_is_refused(validator, key, char):
    for text in (f"Dev{char}Ops", f"{char}Dev", f"Dev{char}"):
        assert_invalid(validator, _welcome(**{key: text}))


@pytest.mark.parametrize("key", ["name", "about"])
@pytest.mark.parametrize("value", _NOT_STRINGS)
def test_a_value_that_is_not_a_string_is_refused(validator, key, value):
    assert_invalid(validator, _welcome(**{key: value}))
