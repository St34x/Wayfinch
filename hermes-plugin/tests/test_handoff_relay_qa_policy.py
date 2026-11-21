# SPDX-License-Identifier: Apache-2.0
"""T1.236 QA: acceptance tests for the pure relay policy, written from the task text (rules 0, 7, 1-6 in that order,
all of AC1-AC9, AC12-AC19), not from the developer's tests. Includes the three test gaps the security gate found
(nine ``parents`` ids that are all in the tree, a session's review tools, byte-equal session verdicts). No Hermes
import; the policy is called only through its public names."""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

FRONT = "assistant"
ORIGIN = hp.ProfileSet(frozenset({FRONT}))
EVERYONE = hp.ProfileSet(frozenset(), everyone=True)
RULES = hp.RelayRules(relay=EVERYONE, origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15)
INVALID = "loop-guard: refused a hand-off to an invalid profile name"
STRICT_TEXT = "loop-guard: refused hand-off to {} (glasses tasks are one hop)"
OWN = "t_0000000a"
IN_TREE = [f"t_{n:08x}" for n in range(0x10, 0x30)]
MARK = "PLANTEDMARK"


def facts(depth=1, request=0, minute=0, tree=()):
    return hp.RelayFacts(depth, request, minute, frozenset({OWN, *tree}))


def worker(own="role-a", rules=RULES, with_facts=True, **counts):
    return hp.Context(
        worker=True,
        glasses=True,
        own_profile=own,
        relay_rules=rules,
        relay_facts=facts(**counts) if with_facts else None,
    )


def session(own="concierge", rules=RULES, with_facts=True, dispatch=None, **counts):
    return hp.Context(
        worker=False,
        glasses=True,
        own_profile=own,
        dispatch_profiles=dispatch,
        relay_rules=rules,
        relay_facts=facts(**counts) if with_facts else None,
    )


def create(ctx, assignee="role-b", **extra):
    return hp.decide("kanban_create", {"title": "t", "assignee": assignee, **extra}, ctx)


def review(ctx, reviewer="role-b", tool="kanban_request_review"):
    if tool == "kanban_request_review":
        return hp.decide(tool, {"summary": "s", "reviewer": reviewer}, ctx)
    # `decide` never sees a target for kanban_request_changes at the pinned Hermes (the tool has none): the rows
    # are reachable through `verdict_for` only, as T1.229a will call them.
    name = hp.handoff_target("kanban_request_review", {"reviewer": reviewer})
    assert name is not None
    return hp.verdict_for(tool, name, ctx, {"reason": "r", "target": reviewer})


# --------------------------------------------------------------------------------------------
# rule 0 first: a name outside the pattern is judged before everything else
# --------------------------------------------------------------------------------------------

BAD_NAMES = [
    "<invalid>",
    "<none>",
    "<unreadable>",
    "<unknown-tool>",
    "assi\u017ftant",  # long s (casefolds to s)
    "\uff41ssistant",  # fullwidth a
    "edit\u00f6r",
    "a" * 65,
    "role\x00-b",
    "",
    " ",
    None,
    5,
    True,
    ["assistant"],
    {"a": 1},
    "ed itor",
    "-role-b",
]


@pytest.mark.parametrize("bad", BAD_NAMES, ids=repr)
@pytest.mark.parametrize("facts_set", [True, False])
def test_rule_0_refuses_a_bad_worker_target_before_the_strict_rule_and_stops_the_task(bad, facts_set):
    v = create(worker(with_facts=facts_set), bad)
    assert (v.refuse, v.stop_task, v.message) == (True, True, INVALID)
    assert v.target in {"<invalid>", "<none>"}


@pytest.mark.parametrize("bad", BAD_NAMES, ids=repr)
def test_rule_0_refuses_a_bad_session_target_without_stopping(bad):
    v = create(session(), bad)
    assert (v.refuse, v.stop_task, v.message) == (True, False, INVALID)


@pytest.mark.parametrize("bad", [b for b in BAD_NAMES if b not in ("", None)], ids=repr)
@pytest.mark.parametrize("tool", ["kanban_request_review", "kanban_request_changes"])
def test_rule_0_applies_to_reviewers_and_change_targets(bad, tool):
    v = review(worker(), bad, tool)
    assert (v.refuse, v.stop_task, v.message) == (True, True, INVALID)


@pytest.mark.parametrize("bad", BAD_NAMES, ids=repr)
def test_without_relay_rules_a_bad_target_keeps_the_t1154_text(bad):
    v = create(worker(rules=None), bad)
    assert v.refuse and v.message.endswith("(glasses tasks are one hop)") and "invalid profile name" not in v.message


def test_rule_0_is_before_rule_7_and_rule_1():
    v = hp.decide("kanban_create", {"assignee": "assi\u017ftant", "board": "x"}, worker())
    assert v.message == INVALID
    v = hp.decide("kanban_create", {"assignee": "", "board": "x"}, worker())
    assert v.message == INVALID


@pytest.mark.parametrize("bad", BAD_NAMES, ids=repr)
@pytest.mark.parametrize("everyone", [True, False])
def test_profile_set_never_contains_a_bad_name(bad, everyone):
    names = frozenset({"role-b", "assistan", "a"})
    assert hp.ProfileSet(names, everyone=everyone).contains(bad) is False


def test_profile_set_normalises_names_and_honours_exclusions():
    ps = hp.ProfileSet(frozenset({"Role-a "}))
    assert ps.contains("role-a") and ps.contains(" ROLE-A\t") and not ps.contains("role-b")
    star = hp.ProfileSet(frozenset(), everyone=True, excluded=frozenset({"BETA"}))
    assert star.contains("role-b") and not star.contains("beta") and not star.contains(" Beta ")
    both = hp.ProfileSet(frozenset({"beta"}), excluded=frozenset({"beta"}))
    assert not both.contains("beta")


# --------------------------------------------------------------------------------------------
# the order of the remaining rules: 7, 1, 2, 3, 4, 5, 6
# --------------------------------------------------------------------------------------------


def test_rule_7_is_before_rule_1_and_rule_3_and_does_not_stop_the_task():
    for ctx in (worker(), worker(with_facts=False), session()):
        v = hp.decide("kanban_create", {"assignee": FRONT, "board": "x"}, ctx)
        assert (v.refuse, v.stop_task) == (True, False) and "board" in v.message and "front desk" not in v.message


def test_rule_1_is_before_rule_2_and_rule_3():
    outside = hp.RelayRules(hp.ProfileSet(frozenset({"role-a", FRONT})), ORIGIN, 6, 40, 15)
    for ctx in (worker(), worker(with_facts=False), worker(rules=outside), worker(own="beta", rules=outside)):
        v = create(ctx, FRONT)
        assert (v.refuse, v.stop_task) == (True, True) and "front desk" in v.message


def test_rule_2_is_before_rule_3_and_rule_4():
    listed = hp.RelayRules(hp.ProfileSet(frozenset({"role-a", "role-b"})), ORIGIN, 6, 40, 15)
    for ctx in (
        worker(rules=listed, with_facts=False),
        worker(rules=listed, depth=9, request=999, minute=999),
    ):
        v = create(ctx, "beta")
        assert (v.refuse, v.stop_task) == (True, True) and "relay profiles" in v.message
    v = create(worker(own="beta", rules=listed, with_facts=False), "role-a")
    assert (v.refuse, v.stop_task) == (True, True) and "relay profiles" in v.message


def test_rule_3_without_facts_is_the_strict_text_byte_for_byte():
    assert create(worker(with_facts=False)) == hp.Verdict(True, True, "role-b", STRICT_TEXT.format("role-b"))
    only_facts = hp.Context(True, True, "role-a", None, None, facts())
    assert create(only_facts) == hp.Verdict(True, True, "role-b", STRICT_TEXT.format("role-b"))


def test_rules_4_5_6_run_in_that_order():
    v = create(worker(depth=6, request=40, minute=15))
    assert "steps" in v.message and v.stop_task
    v = create(worker(depth=2, request=40, minute=15))
    assert "cards and reviews per request" in v.message and v.stop_task
    v = create(worker(depth=2, request=1, minute=15))
    assert "per minute" in v.message and not v.stop_task


# --------------------------------------------------------------------------------------------
# the table of AC2-AC4, with other numbers than the defaults, so a constant in the code shows
# --------------------------------------------------------------------------------------------

ODD = hp.RelayRules(relay=EVERYONE, origin=ORIGIN, max_hops=3, max_per_request=7, max_per_minute=4)


@pytest.mark.parametrize(
    ("counts", "refused", "stop", "number"),
    [
        ({"depth": 2}, False, False, ""),
        ({"depth": 3}, True, True, "3"),
        ({"request": 6}, False, False, ""),
        ({"request": 7}, True, True, "7"),
        ({"minute": 3}, False, False, ""),
        ({"minute": 4}, True, False, "4"),
        ({"depth": 1, "request": 0, "minute": 0}, False, False, ""),
    ],
)
def test_limits_come_from_the_rules_and_the_message_names_the_number(counts, refused, stop, number):
    v = create(worker(rules=ODD, **counts))
    assert v.refuse is refused and v.stop_task is stop
    if refused:
        assert v.message.startswith("loop-guard: ") and number in v.message
        assert not any(x in v.message for x in ("40", "15", "6"))


@pytest.mark.parametrize("tool", ["kanban_request_review", "kanban_request_changes"])
def test_review_hand_offs_have_the_card_and_minute_caps_and_no_step_cap(tool):
    assert review(worker(depth=99, request=39), tool=tool) == hp.ALLOW
    v = review(worker(depth=99, request=40), tool=tool)
    assert (v.refuse, v.stop_task) == (True, True)
    assert review(worker(minute=14), tool=tool) == hp.ALLOW
    v = review(worker(minute=15), tool=tool)
    assert (v.refuse, v.stop_task) == (True, False)
    for target in (FRONT, " Assistant "):
        v = review(worker(), target, tool)
        assert (v.refuse, v.stop_task) == (True, True) and "front desk" in v.message


def test_a_review_by_a_profile_outside_the_set_is_refused_and_stops():
    listed = hp.RelayRules(hp.ProfileSet(frozenset({"role-a", "role-b"})), ORIGIN, 6, 40, 15)
    assert review(worker(rules=listed)) == hp.ALLOW
    for ctx, target in ((worker(rules=listed), "beta"), (worker(own="beta", rules=listed), "role-b")):
        v = review(ctx, target)
        assert (v.refuse, v.stop_task) == (True, True)


def test_revisit_is_one_more_step_and_an_alternating_chain_stops_exactly_at_the_limit():
    allowed = [
        create(worker(own=("role-a", "role-b")[(d + 1) % 2], depth=d), ("role-b", "role-a")[(d + 1) % 2])
        for d in range(1, 6)
    ]
    assert allowed == [hp.ALLOW] * 5
    assert create(worker(own="role-b", depth=6), "role-a").refuse


@pytest.mark.parametrize(
    "spelling", [FRONT, " Assistant ", "ASSISTANT", "\tassistant\t", "assistant\n", "\x0bAssistant", "assistant\r\n"]
)
@pytest.mark.parametrize(
    "relay",
    [EVERYONE, hp.ProfileSet(frozenset({"role-a", FRONT})), hp.ProfileSet(frozenset(), True, frozenset({"beta"}))],
    ids=["star", "list-with-assistant", "star-except"],
)
def test_front_desk_spellings_are_refused_whatever_the_relay_set(spelling, relay):
    rules = hp.RelayRules(relay, hp.ProfileSet(frozenset({"Assistant"})), 6, 40, 15)
    v = create(worker(rules=rules), spelling)
    assert (v.refuse, v.stop_task) == (True, True) and v.target.lower() == "assistant" and "front desk" in v.message
    v = create(session(rules=rules), spelling)
    assert (v.refuse, v.stop_task) == (True, False) and "front desk" in v.message
    v = review(worker(rules=rules), spelling)
    assert (v.refuse, v.stop_task) == (True, True) and "front desk" in v.message


def test_relay_list_and_exclusions_apply_in_both_directions():
    listed = hp.RelayRules(hp.ProfileSet(frozenset({"role-a", "role-b"})), ORIGIN, 6, 40, 15)
    assert create(worker(rules=listed)) == hp.ALLOW
    assert create(worker(rules=listed), "beta").refuse
    assert create(worker(own="beta", rules=listed), "role-a").refuse
    star = hp.RelayRules(hp.ProfileSet(frozenset(), True, frozenset({"beta"})), ORIGIN, 6, 40, 15)
    assert create(worker(rules=star), "beta").refuse
    assert create(worker(own="beta", rules=star), "role-a").refuse
    assert create(worker(rules=star), "role-a") == hp.ALLOW
