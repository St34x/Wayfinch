# SPDX-License-Identifier: Apache-2.0
"""T1.236: relay of glasses work in the pure hand-off policy (option A, stage 1): steps, cards per request and per
minute, the front desk, the relay set, revisits, reviews, and the strict rule whenever rules or facts are missing.
Argument and name rules are in test_handoff_policy_relay_arguments.py. No Hermes import."""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

EVERYONE = hp.ProfileSet(frozenset(), everyone=True)
ORIGIN = hp.ProfileSet(frozenset({"assistant"}))
RULES = hp.RelayRules(relay=EVERYONE, origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15)
OWN_TASK = "t_0000000a"
STRICT = hp.Context(worker=True, glasses=True)
STRICT_SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def facts(depth=1, request=0, minute=0):
    return hp.RelayFacts(depth=depth, request_cards=request, minute_cards=minute, tree_ids=frozenset({OWN_TASK}))


def worker(own="role-a", rules=RULES, **counts):
    return hp.Context(worker=True, glasses=True, own_profile=own, relay_rules=rules, relay_facts=facts(**counts))


def session(**counts):
    return hp.Context(
        worker=False, glasses=True, own_profile="assistant", relay_rules=RULES, relay_facts=facts(**counts)
    )


def create(assignee="role-b", **extra):
    return {"title": "t", "assignee": assignee, **extra}


def verdict(ctx, assignee="role-b", **extra):
    return hp.decide("kanban_create", create(assignee, **extra), ctx)


def review(ctx, reviewer="role-b"):
    return hp.decide("kanban_request_review", {"summary": "s", "reviewer": reviewer}, ctx)


# A card that says "review" in its title or body, or goes to the role-b, is a card like any other (AC12).
CARD_SHAPES = [
    {},
    {"title": "please review the draft"},
    {"body": "review: check the facts"},
]


# --------------------------------------------------------------------------------------------
# steps, cards per request, cards per minute (AC2, AC12)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("shape", CARD_SHAPES)
@pytest.mark.parametrize("depth", [1, 2, 3, 4, 5])
def test_a_relay_within_the_steps_is_allowed(depth, shape):
    assert verdict(worker(depth=depth), **shape) == hp.ALLOW


@pytest.mark.parametrize("shape", CARD_SHAPES)
def test_the_sixth_step_is_refused_and_stops_the_task(shape):
    v = verdict(worker(depth=6), **shape)
    assert (v.refuse, v.stop_task, v.target) == (True, True, "role-b")
    assert v.message == "loop-guard: refused hand-off to role-b: at most 6 steps from the front desk"


@pytest.mark.parametrize("shape", CARD_SHAPES)
def test_the_fortieth_card_of_a_request_is_refused_and_stops_the_task(shape):
    assert verdict(worker(depth=2, request=39), **shape) == hp.ALLOW
    v = verdict(worker(depth=2, request=40), **shape)
    assert v.refuse and v.stop_task and "at most 40 cards" in v.message


@pytest.mark.parametrize("shape", CARD_SHAPES)
def test_the_fifteenth_card_of_a_minute_is_refused_without_stopping_the_task(shape):
    assert verdict(worker(depth=2, request=10, minute=14), **shape) == hp.ALLOW
    v = verdict(worker(depth=2, request=10, minute=15), **shape)
    assert v.refuse and not v.stop_task
    assert v.message == "loop-guard: refused hand-off to role-b: at most 15 new cards per minute; try again in a minute"


@pytest.mark.parametrize("target", ["assistant", " Assistant ", "ASSISTANT"])
@pytest.mark.parametrize(
    "relay", [EVERYONE, hp.ProfileSet(frozenset({"role-a", "assistant"})), hp.ProfileSet(frozenset({"Assistant"}))]
)
def test_a_hand_off_to_the_front_desk_is_refused_whatever_the_relay_set(target, relay):
    rules = hp.RelayRules(relay=relay, origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15)
    v = verdict(worker(rules=rules, depth=1), target)
    assert v.refuse and v.stop_task and "front desk" in v.message


def test_the_step_rule_is_checked_before_the_card_counts():
    v = verdict(worker(depth=6, request=40, minute=15))
    assert "6 steps" in v.message and v.stop_task


# --------------------------------------------------------------------------------------------
# revisits (AC3) and the relay set (AC4)
# --------------------------------------------------------------------------------------------


def test_a_revisit_is_one_more_step():
    assert verdict(worker(own="role-a", depth=2), "role-b") == hp.ALLOW
    assert verdict(worker(own="role-b", depth=3), "role-a") == hp.ALLOW


def test_an_alternating_chain_is_refused_exactly_at_the_sixth_step():
    seen = []
    for depth in range(1, 9):
        own, target = ("role-a", "role-b") if depth % 2 else ("role-b", "role-a")
        seen.append((depth, verdict(worker(own=own, depth=depth), target).refuse))
    assert [depth for depth, refused in seen if refused] == [6, 7, 8]


def listed(*names, excluded=()):
    relay = hp.ProfileSet(frozenset(names), excluded=frozenset(excluded), everyone=not names)
    return hp.RelayRules(relay=relay, origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15)


def test_a_relay_list_binds_both_the_worker_and_the_target():
    rules = listed("role-a", "Role-b")
    assert verdict(worker(own="role-a", rules=rules, depth=2), "role-b") == hp.ALLOW
    for own, target in [("role-a", "beta"), ("beta", "role-a")]:
        v = verdict(worker(own=own, rules=rules, depth=2), target)
        assert v.refuse and v.stop_task and "relay profiles" in v.message, (own, target)


def test_everyone_except_a_profile_refuses_both_directions_of_it():
    rules = listed(excluded=["BETA"])
    assert verdict(worker(own="role-a", rules=rules, depth=2), "role-b") == hp.ALLOW
    for own, target in [("role-a", "beta"), ("beta", "role-a"), ("role-a", " Beta ")]:
        v = verdict(worker(own=own, rules=rules, depth=2), target)
        assert v.refuse and v.stop_task and "relay profiles" in v.message, (own, target)


def test_a_worker_without_a_known_profile_does_not_relay():
    v = verdict(worker(own="", depth=2))
    assert v.refuse and v.stop_task and "relay profiles" in v.message


def test_profile_set_membership_is_normalised():
    assert hp.ProfileSet(frozenset({" Role-a "})).contains("ROLE-A")
    assert not hp.ProfileSet(frozenset({"role-a"})).contains("role-b")
    assert not hp.ProfileSet(frozenset(), everyone=True, excluded=frozenset({"beta"})).contains(" BETA")


# --------------------------------------------------------------------------------------------
# missing rules or facts: the strict rule, byte-equal (AC1, AC5)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("tool", ["kanban_create", "kanban_request_review"])
@pytest.mark.parametrize(
    "ctx",
    [
        hp.Context(worker=True, glasses=True, own_profile="role-a", relay_rules=RULES, relay_facts=None),
        hp.Context(worker=True, glasses=True, own_profile="role-a", relay_rules=None, relay_facts=facts()),
    ],
    ids=["rules-without-facts", "facts-without-rules"],
)
def test_a_relay_without_both_rules_and_facts_gets_the_strict_refusal_byte_for_byte(tool, ctx):
    args = {"title": "t", "assignee": "role-b"} if tool == "kanban_create" else {"summary": "s", "reviewer": "role-b"}
    expected = hp.decide(tool, args, STRICT)
    assert expected.message == "loop-guard: refused hand-off to role-b (glasses tasks are one hop)"
    assert hp.decide(tool, args, ctx) == expected


def test_the_new_context_fields_default_to_the_strict_rule():
    assert STRICT.relay_rules is None and STRICT.relay_facts is None


def test_facts_alone_change_nothing_in_a_session():
    ctx = hp.Context(worker=False, glasses=True, own_profile="assistant", relay_facts=facts(minute=99))
    for assignee in ["role-b", "assistant", "<x>"]:
        assert hp.decide("kanban_create", create(assignee), ctx) == hp.decide(
            "kanban_create", create(assignee), STRICT_SESSION
        )


# --------------------------------------------------------------------------------------------
# request review and request changes (AC18, replaces AC6)
# --------------------------------------------------------------------------------------------


def test_a_review_inside_the_relay_set_is_capped_by_the_request_count():
    assert review(worker(depth=2, request=39)) == hp.ALLOW
    v = review(worker(depth=2, request=40))
    assert v.refuse and v.stop_task and "at most 40 cards and reviews per request" in v.message


def test_a_review_is_capped_by_the_minute_count_without_stopping():
    v = review(worker(depth=2, request=1, minute=15))
    assert v.refuse and not v.stop_task and "15 new cards per minute" in v.message


def test_a_review_takes_no_step():
    assert review(worker(depth=6)) == hp.ALLOW


def test_a_review_to_the_front_desk_or_outside_the_set_is_refused():
    assert "front desk" in review(worker(depth=2), "assistant").message
    v = review(worker(rules=listed("role-a", "role-b"), depth=2), "beta")
    assert v.refuse and v.stop_task and "relay profiles" in v.message


@pytest.mark.parametrize(
    ("counts", "refused", "stopped"),
    [({"request": 39}, False, False), ({"request": 40}, True, True), ({"minute": 15}, True, False)],
)
def test_request_changes_with_a_target_gives_the_same_rows(counts, refused, stopped):
    v = hp.verdict_for("kanban_request_changes", "role-b", worker(depth=2, **counts), {"reason": "r"})
    assert (v.refuse, v.stop_task) == (refused, stopped)
    assert hp.verdict_for("kanban_request_changes", "assistant", worker(depth=2), {}).refuse


# --------------------------------------------------------------------------------------------
# glasses session (AC8, AC16 policy part)
# --------------------------------------------------------------------------------------------


def test_a_session_is_capped_by_the_minute_count_without_stopping():
    assert verdict(session(minute=14)) == hp.ALLOW
    v = verdict(session(minute=15))
    assert v.refuse and not v.stop_task and "15 new cards per minute" in v.message


def test_a_session_hand_off_to_the_front_desk_is_refused():
    other = hp.Context(worker=False, glasses=True, own_profile="lane", relay_rules=RULES, relay_facts=facts())
    v = verdict(other, "Assistant")
    assert v.refuse and not v.stop_task and "front desk" in v.message


def test_a_session_takes_no_step_and_no_request_count():
    assert verdict(session(depth=8, request=1000)) == hp.ALLOW


@pytest.mark.parametrize(
    ("own", "dispatch", "assignee", "refused"),
    [
        ("role-b", None, "Role-b", True),  # own profile
        ("lane", frozenset({"role-b"}), "ghost", True),  # outside kanban.dispatch_profiles
        ("lane", frozenset({"role-b"}), "role-b", False),
        ("lane", frozenset(), "role-b", True),  # an empty dispatch list lists nobody
    ],
)
def test_session_own_profile_and_dispatch_rows_are_unchanged(own, dispatch, assignee, refused):
    fields = {"worker": False, "glasses": True, "own_profile": own, "dispatch_profiles": dispatch}
    strict = verdict(hp.Context(**fields), assignee)
    assert strict.refuse is refused
    assert verdict(hp.Context(**fields, relay_rules=RULES, relay_facts=facts()), assignee) == strict


def test_a_non_glasses_worker_or_session_ignores_the_rules():
    plain = hp.Context(worker=True, glasses=False, own_profile="role-a", relay_rules=RULES, relay_facts=facts(depth=8))
    assert verdict(plain, "assistant") == hp.ALLOW
    plain_session = hp.Context(worker=False, glasses=False, relay_rules=RULES, relay_facts=facts(minute=99))
    assert verdict(plain_session) == hp.ALLOW
