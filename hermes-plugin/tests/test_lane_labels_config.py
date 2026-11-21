# SPDX-License-Identifier: Apache-2.0
"""The optional per-lane label and ``about`` of the config key ``agents``: written by
the server's operator, checked by the config check, sent on ``welcome.agents`` (``test_lane_labels_welcome.py``).
Shape: ``agents: {name: {<lane>: <label>}, about: {<lane>: <text>}}``."""

from __future__ import annotations

import pytest

from glasses import config as gcfg

_BASE = {"lanes": ["assistant", "work"], "home_lane": "assistant"}


def _check(agents: object) -> gcfg.CheckResult:
    return gcfg.check({**_BASE, "agents": agents})


def test_a_label_and_an_about_per_lane_are_accepted_without_a_warning():
    agents = {"name": {"work": "Developer", "assistant": "Front desk"}, "about": {"work": "x" * 120}}
    result = _check(agents)
    assert (result.errors, result.warnings) == ([], [])
    assert result.config is not None


def test_the_key_is_built_and_defaults_to_no_entry():
    node = gcfg.schema()["properties"]["agents"]
    assert "x-status" not in node and node["default"] == {} and gcfg.DEFAULTS["agents"] == {}
    assert node["properties"]["about"]["additionalProperties"]["maxLength"] == 120
    assert node["properties"]["about"]["additionalProperties"]["minLength"] == 1
    assert node["properties"]["name"]["additionalProperties"]["maxLength"] == 64


def test_another_key_is_ignored_with_a_warning_as_everywhere_in_the_config():
    result = _check({"title": {"work": "Dev"}})
    assert result.errors == [] and result.warnings == ["agents.<an unknown key of 5 characters>: unknown key, ignored"]


@pytest.mark.parametrize(
    ("agents", "where"),
    [
        ({"about": {"work": "x" * 121}}, "agents.about"),  # at most 120 characters (spec section 13, S-5)
        ({"name": {"work": ""}}, "agents.name"),  # leave the lane out to fall back to the profile or the lane
        ({"name": {"work": "x" * 65}}, "agents.name"),
        ({"name": {"work": "Dev\nOps"}}, "agents.name"),  # one line
        ({"about": {"work": "a\u202eb"}}, "agents.about"),  # no bidi control
        ({"name": {"Dev!": "Dev"}}, "agents.name"),  # the keys are lane names
        ({"about": {f"lane{i}": "x" for i in range(33)}}, "agents.about"),  # at most 32 lanes
        ({"name": "Developer"}, "agents.name"),
    ],
)
def test_a_bad_entry_is_one_error_of_its_key(agents, where):
    result = _check(agents)
    assert result.config is None
    (message,) = result.errors
    assert message.startswith(f"{where}"), message
    assert "Dev!" not in message and "\u202e" not in message  # a value is never echoed
