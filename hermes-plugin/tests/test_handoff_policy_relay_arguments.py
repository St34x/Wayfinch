# SPDX-License-Identifier: Apache-2.0
"""T1.236: what a relay may carry, in the pure hand-off policy: profile names that are not plain names (rule 0), the
kanban_create argument allowlist and its values (rule 7, triage included), scheduled jobs, the T1.154 rows that the
relay rules must not change, and the shape of every relay message. No Hermes import."""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

import test_handoff_policy as strict_rows

ORIGIN = hp.ProfileSet(frozenset({"assistant"}))
RULES = hp.RelayRules(
    relay=hp.ProfileSet(frozenset(), everyone=True), origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15
)
OWN_TASK, TREE_CARD, OTHER_CARD = "t_0000000a", "t_0000000b", "t_0000000c"
FACTS = hp.RelayFacts(depth=2, request_cards=0, minute_cards=0, tree_ids=frozenset({OWN_TASK, TREE_CARD}))
WORKER = hp.Context(worker=True, glasses=True, own_profile="role-a", relay_rules=RULES, relay_facts=FACTS)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant", relay_rules=RULES, relay_facts=FACTS)
INVALID = "loop-guard: refused a hand-off to an invalid profile name"
JOB = "loop-guard: refused scheduling a job from a glasses task"
FORBIDDEN_KEYS = [
    *("board", "session_id", "project", "project_id", "model", "provider", "goal_mode", "goal_max_turns", "skills"),
    *("workspace_kind", "workspace_path", "tenant", "max_runtime_seconds", "completion_contract", "initial_status"),
    "a_key_hermes_adds_later",
]


def create(ctx, assignee="role-b", **extra):
    return hp.decide("kanban_create", {"title": "t", "assignee": assignee, **extra}, ctx)


# --------------------------------------------------------------------------------------------
# rule 0: a target that is not a plain profile name (AC17)
# --------------------------------------------------------------------------------------------

ODD_TARGETS = ["assi\u017ftant", "\uff41ssistant", "a" * 65, "assis\0tant", "", ["assistant"], None, 7, "role-a\u3000"]


@pytest.mark.parametrize("target", ODD_TARGETS, ids=repr)
def test_an_odd_target_is_refused_and_stops_the_task_before_the_relay_set(target):
    v = create(WORKER, target)
    assert (v.refuse, v.stop_task, v.message) == (True, True, INVALID)
    assert v.target in {"<invalid>", "<none>"}


@pytest.mark.parametrize("target", ODD_TARGETS, ids=repr)
def test_an_odd_target_is_refused_in_a_session_too(target):
    v = create(SESSION, target)
    assert (v.refuse, v.stop_task, v.message) == (True, False, INVALID)


@pytest.mark.parametrize("target", ODD_TARGETS[:4], ids=repr)
def test_an_odd_reviewer_is_refused(target):
    v = hp.decide("kanban_request_review", {"summary": "s", "reviewer": target}, WORKER)
    assert (v.refuse, v.stop_task, v.message) == (True, True, INVALID)


def test_a_kelvin_sign_never_matches_an_excluded_profile():
    relay = hp.ProfileSet(frozenset(), everyone=True, excluded=frozenset({"role-c"}))
    rules = hp.RelayRules(relay=relay, origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15)
    ctx = hp.Context(worker=True, glasses=True, own_profile="role-a", relay_rules=rules, relay_facts=FACTS)
    assert create(ctx, "tikto\u212a").message == INVALID
    assert "relay profiles" in create(ctx, "role-c").message


@pytest.mark.parametrize("name", ["<invalid>", "<none>", "<unreadable>", "<unknown-tool>", *ODD_TARGETS])
def test_a_profile_set_of_everyone_holds_no_odd_name(name):
    assert not hp.ProfileSet(frozenset(), everyone=True).contains(name)


@pytest.mark.parametrize("name", ["assi\u017ftant", "\uff41ssistant", "assis\0tant"])
def test_an_origin_list_holds_no_look_alike_of_its_name(name):
    assert not ORIGIN.contains(name)


# --------------------------------------------------------------------------------------------
# rule 7: the kanban_create argument allowlist (AC13, AC15)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("ctx", [WORKER, SESSION], ids=["worker", "session"])
@pytest.mark.parametrize("key", FORBIDDEN_KEYS)
def test_an_argument_outside_the_allowlist_is_refused_by_name_without_stopping(ctx, key):
    v = create(ctx, **{key: "x"})
    assert v.refuse and not v.stop_task
    assert v.message.startswith(f"loop-guard: refused the kanban_create argument {key};")


def test_the_named_argument_is_ascii_and_cut_to_forty_characters():
    v = create(WORKER, **{"k" * 100: 1})
    assert "k" * 40 in v.message and "k" * 41 not in v.message
    v = create(WORKER, **{"cl\u00e9\nINJECTED": 1})
    assert v.message.isascii() and "\n" not in v.message and v.refuse


def test_only_allowlisted_arguments_follow_the_normal_rules():
    args = {"body": "b", "parents": [OWN_TASK], "priority": 3, "idempotency_key": "k" * 128, "triage": True}
    assert create(WORKER, **args) == hp.ALLOW
    assert create(SESSION, **{**args, "parents": []}) == hp.ALLOW


@pytest.mark.parametrize(
    ("key", "value"),
    [
        ("triage", "true"),
        ("triage", 1),
        ("triage", "yes"),
        ("triage", None),
        ("priority", True),
        ("priority", "3"),
        ("priority", 1.5),
        ("idempotency_key", "k" * 129),
        ("idempotency_key", 5),
        ("parents", [f"t_{i:08x}" for i in range(9)]),
        ("parents", ["not an id"]),
        ("parents", OWN_TASK),
        ("parents", None),
        ("parents", [OTHER_CARD]),
    ],
)
def test_an_allowlisted_argument_with_a_wrong_value_is_refused_by_name_without_stopping(key, value):
    v = create(WORKER, **{key: value})
    assert v.refuse and not v.stop_task
    assert v.message.startswith(f"loop-guard: refused the kanban_create argument {key}:")


@pytest.mark.parametrize("parents", [[OWN_TASK], [TREE_CARD], [OWN_TASK, TREE_CARD], []])
def test_parents_from_the_own_tree_follow_the_normal_rules(parents):
    assert create(WORKER, parents=parents) == hp.ALLOW


def test_a_session_may_not_name_parents():
    v = create(SESSION, parents=[TREE_CARD])
    assert v.refuse and not v.stop_task and "argument parents" in v.message


@pytest.mark.parametrize("triage", [True, False])
def test_a_triage_card_is_counted_like_any_other(triage):
    def at(request):
        facts = hp.RelayFacts(depth=2, request_cards=request, minute_cards=0, tree_ids=FACTS.tree_ids)
        ctx = hp.Context(worker=True, glasses=True, own_profile="role-a", relay_rules=RULES, relay_facts=facts)
        return create(ctx, triage=triage)

    assert at(39) == hp.ALLOW
    assert at(40).refuse and at(40).stop_task


def test_the_argument_rule_comes_before_the_front_desk_rule():
    v = create(WORKER, "assistant", model="m")
    assert "argument model" in v.message and not v.stop_task


# --------------------------------------------------------------------------------------------
# scheduled jobs (AC19)
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("action", ["create", "update", " Create "])
def test_a_glasses_worker_cannot_schedule_a_job_while_relay_rules_are_set(action):
    v = hp.decide("cronjob_manage", {"action": action, "schedule": "1m", "prompt": "p"}, WORKER)
    assert (v.refuse, v.stop_task, v.message) == (True, False, JOB)


@pytest.mark.parametrize("action", ["list", "remove", "run", None, 3])
def test_other_job_actions_pass(action):
    assert hp.decide("cronjob_manage", {"action": action}, WORKER) == hp.ALLOW


@pytest.mark.parametrize(
    "ctx",
    [
        hp.Context(worker=True, glasses=False, relay_rules=RULES, relay_facts=FACTS),
        SESSION,
        hp.Context(worker=True, glasses=True),  # no relay rules: the T1.154 behaviour, the job route stays open
    ],
    ids=["non-glasses-worker", "session", "strict-rule"],
)
def test_a_job_is_scheduled_outside_a_relaying_glasses_worker(ctx):
    assert hp.decide("cronjob_manage", {"action": "create"}, ctx) == hp.ALLOW


# --------------------------------------------------------------------------------------------
# the T1.154 rows keep their verdicts with relay rules set (AC7: the rows are read from that file)
# --------------------------------------------------------------------------------------------


def rows(test):
    return test.pytestmark[0].args[1]


TERMINAL_ROWS = [
    *rows(strict_rows.test_worker_terminal_kanban_hand_off_is_refused),
    *rows(strict_rows.test_worker_terminal_other_commands_pass),
    *rows(strict_rows.test_worker_terminal_action_outside_the_allowlist_is_refused),
]


@pytest.mark.parametrize("command", TERMINAL_ROWS)
def test_terminal_rows_give_the_t1154_verdict_with_relay_rules(command):
    assert hp.decide("terminal", {"command": command}, WORKER) == hp.decide(
        "terminal", {"command": command}, strict_rows.WORKER
    )
    assert hp.decide("terminal", {"command": command}, SESSION) == hp.decide(
        "terminal", {"command": command}, strict_rows.SESSION
    )


@pytest.mark.parametrize("args", rows(strict_rows.test_terminal_without_a_text_command_is_refused_in_a_guarded_worker))
def test_unreadable_rows_give_the_t1154_verdict_with_relay_rules(args):
    assert hp.decide("terminal", args, WORKER) == hp.decide("terminal", args, strict_rows.WORKER)


@pytest.mark.parametrize("tool", ["kanban_frobnicate", *rows(strict_rows.test_other_tools_pass_in_a_worker)])
def test_unknown_and_other_tool_rows_give_the_t1154_verdict_with_relay_rules(tool):
    args = {"assignee": "work", "reviewer": "work", "command": "hermes kanban create x"}
    assert hp.decide(tool, args, WORKER) == hp.decide(tool, args, strict_rows.WORKER)


# --------------------------------------------------------------------------------------------
# every relay message (AC9)
# --------------------------------------------------------------------------------------------

MARKERS = {"title": "PLANTED-TITLE-\u00e9", "body": "PLANTED-BODY"}


def relay_messages():
    def ctx(worker=True, **counts):
        facts = hp.RelayFacts(**{"depth": 2, "request_cards": 0, "minute_cards": 0, **counts}, tree_ids=FACTS.tree_ids)
        return hp.Context(worker=worker, glasses=True, own_profile="role-a", relay_rules=RULES, relay_facts=facts)

    calls = [
        (ctx(depth=6), {}),
        (ctx(request_cards=40), {}),
        (ctx(minute_cards=15), {}),
        (ctx(worker=False, minute_cards=15), {}),
        (ctx(), {"assignee": "assistant"}),
        (ctx(), {"assignee": "fr\u212a"}),
        (ctx(), {"model": "m"}),
        (ctx(), {"parents": [OTHER_CARD]}),
        (ctx(worker=False), {"parents": [OWN_TASK]}),
        (ctx(), {"triage": "y"}),
        (ctx(), {"priority": True}),
        (ctx(), {"idempotency_key": 1}),
    ]
    found = [hp.decide("kanban_create", {"assignee": "role-b", **MARKERS, **args}, c) for c, args in calls]
    found.append(hp.decide("cronjob_manage", {"action": "create", "prompt": MARKERS["body"]}, ctx()))
    other = hp.RelayRules(
        relay=hp.ProfileSet(frozenset({"role-a"})), origin=ORIGIN, max_hops=6, max_per_request=40, max_per_minute=15
    )
    found.append(
        hp.decide(
            "kanban_create",
            {"assignee": "role-b", **MARKERS},
            hp.Context(worker=True, glasses=True, own_profile="role-a", relay_rules=other, relay_facts=FACTS),
        )
    )
    return found


def test_every_relay_message_is_plain_ascii_without_model_text():
    found = relay_messages()
    assert len(found) == 14 and all(v.refuse for v in found)
    for v in found:
        assert v.message.startswith("loop-guard: ") and v.message.isascii(), v.message
        assert not any(marker in v.message for marker in MARKERS.values()), v.message
