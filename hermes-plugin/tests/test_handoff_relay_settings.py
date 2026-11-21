# SPDX-License-Identifier: Apache-2.0
"""T1.236: the layer-2b relay settings (plugins.entries.glasses.settings.handoff_* keys) read by the pure parser:
the shapes and bounds of design 10.2; absent keys keep the strict rule; every other shape is invalid. Also pins the
troubleshooting page's Symptom bullets to the relay messages decide() returns. No Hermes import."""

from __future__ import annotations

import math
import re
from pathlib import Path

import pytest

from glasses import handoff_policy as hp
from glasses import handoff_relay as hr

from test_handoff_policy_relay_arguments import relay_messages

ORIGIN = frozenset({"assistant"})
VALID = {
    "handoff_relay_profiles": "*",
    "handoff_max_hops": 6,
    "handoff_max_cards_per_request": 40,
    "handoff_max_cards_per_minute": 15,
}
TROUBLESHOOTING = (
    Path(__file__).resolve().parents[2] / "docs" / "troubleshooting" / "hermes-handoff-refused-loop-guard.md"
)


def parse(**changes):
    settings = {**VALID, **changes}
    return hr.rules_from_settings({k: v for k, v in settings.items() if v is not ...}, ORIGIN)


def test_the_host_values_give_the_relay_rules():
    rules = parse()
    assert rules == hp.RelayRules(
        relay=hp.ProfileSet(frozenset(), everyone=True),
        origin=hp.ProfileSet(ORIGIN),
        max_hops=6,
        max_per_request=40,
        max_per_minute=15,
    )


def test_a_list_and_an_exception_list_are_read():
    assert parse(handoff_relay_profiles=["Role-a", " role-b"]).relay == hp.ProfileSet(frozenset({"role-a", "role-b"}))
    rules = parse(handoff_relay_except=["BETA"])
    assert rules.relay == hp.ProfileSet(frozenset(), everyone=True, excluded=frozenset({"beta"}))


@pytest.mark.parametrize(
    ("key", "top"),
    [("handoff_max_hops", 8), ("handoff_max_cards_per_request", 1000), ("handoff_max_cards_per_minute", 120)],
)
def test_each_limit_takes_its_whole_range(key, top):
    assert parse(**{key: 1}) is not None and parse(**{key: top}) is not None
    for wrong in (0, top + 1, -1):
        with pytest.raises(hr.InvalidRelaySettings, match=key):
            parse(**{key: wrong})


def test_no_relay_key_keeps_the_strict_rule():
    assert hr.rules_from_settings({}, ORIGIN) is None
    assert hr.rules_from_settings({"handoff_origin_profiles": ["assistant"], "other": 1}, ORIGIN) is None


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("handoff_relay_profiles", ...),
        ("handoff_max_hops", ...),
        ("handoff_max_cards_per_request", ...),
        ("handoff_max_cards_per_minute", ...),
        ("handoff_max_hops", None),
        ("handoff_max_hops", True),
        ("handoff_max_hops", 6.0),
        ("handoff_max_hops", "6"),
        ("handoff_max_hops", math.nan),
        ("handoff_max_hops", math.inf),
        ("handoff_max_hops", "Infinity"),
        ("handoff_max_hops", "1e0"),
        ("handoff_max_cards_per_request", 1e0),
        ("handoff_relay_profiles", []),
        ("handoff_relay_profiles", "role-a,role-b"),
        ("handoff_relay_profiles", "**"),
        ("handoff_relay_profiles", ["role-a", "Role-a"]),  # a duplicate name
        ("handoff_relay_profiles", ["role-a", ""]),
        ("handoff_relay_profiles", ["role-a", "fr\u212a"]),
        ("handoff_relay_profiles", ["role-a", 7]),
        ("handoff_relay_profiles", {"role-a": 1}),
        ("handoff_relay_profiles", ["*"]),
        ("handoff_relay_except", []),
        ("handoff_relay_except", "beta"),
        ("handoff_relay_except", ["beta", "BETA"]),
        ("handoff_relay_except", None),
    ],
)
def test_every_other_shape_is_invalid_and_names_the_key(key, value):
    with pytest.raises(hr.InvalidRelaySettings, match=key) as caught:
        parse(**{key: value})
    assert "Infinity" not in str(caught.value) and "role-a" not in str(caught.value)  # the key, never the value


def test_an_exception_list_needs_everyone():
    with pytest.raises(hr.InvalidRelaySettings, match="handoff_relay_except"):
        parse(handoff_relay_profiles=["role-a"], handoff_relay_except=["beta"])


def test_an_exception_list_alone_is_invalid():
    with pytest.raises(hr.InvalidRelaySettings):
        hr.rules_from_settings({"handoff_relay_except": ["beta"]}, ORIGIN)


def test_relay_rules_without_a_front_desk_are_invalid():
    with pytest.raises(hr.InvalidRelaySettings, match="handoff_origin_profiles"):
        hr.rules_from_settings(VALID, frozenset())


# --------------------------------------------------------------------------------------------
# the troubleshooting page names every relay message (the Symptom bullets are pinned to decide())
# --------------------------------------------------------------------------------------------


def symptom_patterns():
    text = TROUBLESHOOTING.read_text(encoding="utf-8").split("## Symptom", 1)[1].split("## Context", 1)[0]
    bullets = re.findall(r"`(loop-guard: [^`]*)`", " ".join(text.split()))
    return {b: re.compile(re.sub(r"<[a-z]+>", ".+", re.escape(b))) for b in bullets}


def test_every_relay_message_is_a_symptom_bullet_and_every_relay_bullet_is_a_message():
    patterns = symptom_patterns()
    messages = {v.message for v in relay_messages()}
    for message in messages:
        assert any(p.fullmatch(message) for p in patterns.values()), message
    words = (": at most", "front desk", "relay profiles", "argument", "scheduling", "invalid profile name")
    relay_bullets = [b for b in patterns if any(word in b for word in words)]
    assert len(relay_bullets) >= 8
    for bullet in relay_bullets:
        assert any(patterns[bullet].fullmatch(m) for m in messages), bullet
