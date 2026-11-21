# SPDX-License-Identifier: Apache-2.0
"""T1.236 QA: acceptance tests for the pure relay policy, part 2 (rule 7, the session rows, the T1.154 rows with and
without rules, scheduled jobs, message hygiene). Part 1 and the helpers are in test_handoff_relay_qa_policy.py.
Includes the security gate's test gaps (nine ``parents`` ids that are all in the tree, a session's review tools)."""

from __future__ import annotations

import pytest

from glasses import handoff_policy as hp

from test_handoff_relay_qa_policy import (
    IN_TREE,
    MARK,
    ORIGIN,
    OWN,
    RULES,
    STRICT_TEXT,
    create,
    facts,
    review,
    session,
    worker,
)

FRONT = "assistant"


# --------------------------------------------------------------------------------------------
# rule 7: the argument allowlist (worker and session)
# --------------------------------------------------------------------------------------------

DENIED_KEYS = [
    "board",
    "session_id",
    "project",
    "project_id",
    "model",
    "provider",
    "goal_mode",
    "goal_max_turns",
    "skills",
    "workspace_kind",
    "workspace_path",
    "tenant",
    "max_runtime_seconds",
    "completion_contract",
    "initial_status",
    "something_new",
    "Title",
    "title ",
    "",
]


@pytest.mark.parametrize("key", DENIED_KEYS, ids=repr)
@pytest.mark.parametrize("who", ["worker", "session"])
def test_any_argument_outside_the_allowlist_is_refused_naming_it_and_the_task_is_not_stopped(key, who):
    ctx = worker() if who == "worker" else session()
    v = create(ctx, **{key: "x"})
    assert v.refuse and not v.stop_task and v.message.startswith("loop-guard: ")
    shown = "".join(c if c.isalnum() or c in "_-" else "?" for c in key)[:40]
    assert shown in v.message and v.message.isascii()


def test_a_long_or_odd_key_is_cut_to_forty_ascii_characters_and_values_never_appear():
    key = "k\u00e9y" + "z" * 80
    v = create(worker(), **{key: f"{MARK}-value"})
    assert v.refuse and v.message.isascii() and MARK not in v.message and "z" * 41 not in v.message
    assert "k?y" in v.message


def test_the_allowlisted_keys_alone_follow_the_normal_rules():
    ok = {"body": "b", "priority": 3, "idempotency_key": "k" * 128, "triage": False, "parents": [OWN, IN_TREE[0]]}
    assert create(worker(tree=IN_TREE[:1]), **ok) == hp.ALLOW
    assert create(session(), **{k: v for k, v in ok.items() if k != "parents"}) == hp.ALLOW
    assert create(session(), parents=[]) == hp.ALLOW


@pytest.mark.parametrize("count", [8, 9, 12])
def test_parents_take_at_most_eight_ids_when_all_are_in_the_tree(count):
    v = create(worker(tree=IN_TREE), parents=IN_TREE[:count])
    assert (v.refuse, v.stop_task) == (count > 8, False)
    if v.refuse:
        assert "parents" in v.message


@pytest.mark.parametrize(
    "parents",
    [
        "t_00000010",
        ("t_00000010",),
        {"t_00000010": 1},
        5,
        None,
        ["nonsense"],
        [5],
        ["T_00000010"],
        ["t_0000001"],
        ["t_00000010\n"],
        ["t_000000100"],
    ],
    ids=repr,
)
def test_parents_of_the_wrong_shape_are_refused(parents):
    v = create(worker(tree=IN_TREE), parents=parents)
    assert v.refuse and not v.stop_task and "parents" in v.message


def test_a_worker_parent_outside_its_tree_is_refused_and_its_own_task_is_fine():
    v = create(worker(tree=IN_TREE[:3]), parents=[IN_TREE[3]])
    assert v.refuse and not v.stop_task and "parents" in v.message
    assert create(worker(tree=IN_TREE[:3]), parents=[OWN, IN_TREE[2]]) == hp.ALLOW


def test_a_session_may_not_name_parents_inside_the_tree():
    v = create(session(tree=IN_TREE), parents=[IN_TREE[0]])
    assert v.refuse and not v.stop_task and "parents" in v.message


@pytest.mark.parametrize("value", [True, False, 1.0, "1", None, [1], 1.5], ids=repr)
def test_priority_must_be_a_json_integer_not_a_boolean(value):
    v = create(worker(), priority=value)
    assert v.refuse and not v.stop_task and "priority" in v.message


@pytest.mark.parametrize("value", [0, -3, 7, 2**40])
def test_integer_priorities_pass(value):
    assert create(worker(), priority=value) == hp.ALLOW


@pytest.mark.parametrize("value", ["k" * 129, 5, None, ["k"], True])
def test_idempotency_key_is_text_of_at_most_128_characters(value):
    v = create(session(), idempotency_key=value)
    assert v.refuse and not v.stop_task and "idempotency_key" in v.message


@pytest.mark.parametrize("value", ["true", 1, 0, "yes", None, "false", [True]], ids=repr)
def test_triage_must_be_a_json_boolean(value):
    for ctx in (worker(), session()):
        v = create(ctx, triage=value)
        assert v.refuse and not v.stop_task and "triage" in v.message


def test_a_triage_card_is_a_card_like_any_other():
    assert create(worker(request=39), triage=True) == hp.ALLOW
    v = create(worker(request=40), triage=True)
    assert v.refuse and v.stop_task
    assert create(worker(), triage=False) == hp.ALLOW and create(session(), triage=True) == hp.ALLOW


# --------------------------------------------------------------------------------------------
# a glasses session
# --------------------------------------------------------------------------------------------


def test_session_rules_are_target_in_origin_and_minute_only():
    assert create(session(minute=14)) == hp.ALLOW
    v = create(session(minute=15))
    assert (v.refuse, v.stop_task) == (True, False) and "per minute" in v.message
    assert create(session(depth=99, request=999)) == hp.ALLOW
    assert create(session(), "beta") == hp.ALLOW  # no relay-set rule for a session


def test_session_own_profile_and_dispatch_rows_keep_their_t1154_text():
    own = create(session(own="concierge"), "Concierge")
    assert own == hp.Verdict(
        True,
        False,
        "Concierge",
        "loop-guard: kanban_create to your own profile (Concierge) is refused; hand off to another profile",
    )
    listed = create(session(dispatch=frozenset({"role-a"})), "role-b")
    assert (
        listed.message
        == "loop-guard: profile role-b is not in kanban.dispatch_profiles; no worker would start the card"
    )
    assert create(session(dispatch=frozenset({"role-b"}))) == hp.ALLOW


@pytest.mark.parametrize("tool", ["kanban_request_review", "kanban_request_changes"])
@pytest.mark.parametrize("target", ["role-b", FRONT, "assi\u017ftant", "<invalid>", "a" * 65, "concierge"], ids=repr)
def test_a_session_review_call_is_not_touched_by_the_relay_rules(tool, target):
    """The security gate's surviving mutant: relay rules must not add refusals to a session's review tools."""
    with_rules = review(session(request=999, minute=999), target, tool)
    without = review(session(rules=None, with_facts=False), target, tool)
    assert with_rules == without


# --------------------------------------------------------------------------------------------
# AC1/AC5/AC7: no rules, or no facts: the T1.154 verdicts, byte for byte
# --------------------------------------------------------------------------------------------

ROWS = [
    ("kanban_request_changes", {"reason": "r"}),
    ("terminal", {"command": "hermes kanban create x --assignee role-b"}),
    ("terminal", {"command": "hermes kanban decompose t_00000001"}),
    ("terminal", {"command": "hermes kanban swarm"}),
    ("terminal", {"command": "hermes kanban complete t_00000001 --summary done"}),
    ("terminal", {"command": "ls $(echo hermes) kanban"}),
    ("terminal", {"command": "hermes kanban 'create"}),
    ("terminal", {"command": 5}),
    ("terminal", {}),
    ("kanban_frobnicate", {}),
    ("kanban_list", {}),
    ("cronjob_manage", {"action": "list"}),
    ("web_search", {"q": "x"}),
]


@pytest.mark.parametrize(("tool", "args"), ROWS, ids=[f"{t}-{i}" for i, (t, _) in enumerate(ROWS)])
@pytest.mark.parametrize("is_worker", [True, False])
def test_terminal_unknown_tool_and_unreadable_rows_are_unchanged_with_relay_rules(tool, args, is_worker):
    plain = hp.Context(worker=is_worker, glasses=True, own_profile="concierge")
    relayed = worker(minute=0) if is_worker else session(minute=0)
    assert hp.decide(tool, args, relayed) == hp.decide(tool, args, plain)


def test_with_no_rules_the_worker_and_session_verdicts_are_the_t1154_ones_for_every_facts_value():
    for f in (None, facts(), facts(depth=99, request=999, minute=999)):
        w = hp.Context(True, True, "role-a", None, None, f)
        s = hp.Context(False, True, "concierge", None, None, f)
        assert create(w) == hp.Verdict(True, True, "role-b", STRICT_TEXT.format("role-b"))
        assert create(w, "assi\u017ftant") == hp.Verdict(True, True, "<invalid>", STRICT_TEXT.format("<invalid>"))
        assert hp.decide("kanban_create", {"title": "t"}, w) == hp.Verdict(
            True, True, "<none>", STRICT_TEXT.format("<none>")
        )
        assert review(w) == hp.Verdict(True, True, "role-b", STRICT_TEXT.format("role-b"))
        assert create(s) == hp.ALLOW and create(s, "Concierge").message.startswith(
            "loop-guard: kanban_create to your own"
        )
        assert hp.decide("kanban_create", {"assignee": "role-b", "board": "x"}, w).message == STRICT_TEXT.format(
            "role-b"
        )
        assert hp.decide("cronjob_manage", {"action": "create"}, w) == hp.ALLOW
    t = hp.decide("terminal", {"command": "hermes kanban create x"}, hp.Context(True, True, "role-a"))
    assert t == hp.Verdict(True, False, "hermes kanban create", STRICT_TEXT.format("hermes kanban create"))
    u = hp.decide("terminal", {"command": 5}, hp.Context(True, True, "role-a"))
    assert u.message == "loop-guard: refused a terminal call whose command could not be read"
    k = hp.decide("kanban_frobnicate", {}, hp.Context(True, True, "role-a"))
    assert k.message == "loop-guard: refused an unknown kanban tool in a glasses task (update the glasses plugin)"


def test_a_non_glasses_call_is_never_judged_by_the_relay_rules():
    for ctx in (
        hp.Context(True, False, "role-a", None, RULES, facts(depth=99)),
        hp.Context(False, False, "x", None, RULES, facts()),
    ):
        assert create(ctx, "assi\u017ftant", board="x") == hp.ALLOW
        assert hp.decide("cronjob_manage", {"action": "create"}, ctx) == hp.ALLOW


# --------------------------------------------------------------------------------------------
# AC19: scheduled jobs
# --------------------------------------------------------------------------------------------


@pytest.mark.parametrize("action", ["create", "update", " CREATE ", "Update"])
def test_a_relaying_glasses_worker_may_not_create_or_update_a_job(action):
    v = hp.decide("cronjob_manage", {"action": action, "prompt": "x"}, worker())
    assert (v.refuse, v.stop_task) == (
        True,
        False,
    ) and v.message == "loop-guard: refused scheduling a job from a glasses task"


@pytest.mark.parametrize("action", ["list", "remove", "pause", None, 5])
def test_other_job_actions_and_a_non_glasses_worker_follow_the_early_allow(action):
    assert hp.decide("cronjob_manage", {"action": action}, worker()) == hp.ALLOW
    plain = hp.Context(True, False, "role-a", None, RULES, facts())
    assert hp.decide("cronjob_manage", {"action": "create"}, plain) == hp.ALLOW


# --------------------------------------------------------------------------------------------
# AC9: every refusal is plain ASCII, starts with the loop-guard prefix and carries no card text
# --------------------------------------------------------------------------------------------


def _matrix():
    for ctx in (
        worker(depth=6),
        worker(request=40),
        worker(minute=15),
        worker(with_facts=False),
        session(minute=15),
        session(),
        worker(own="beta", rules=hp.RelayRules(hp.ProfileSet(frozenset({"role-a"})), ORIGIN, 6, 40, 15)),
    ):
        for target in ("role-b", FRONT, "assi\u017ftant", "", "beta"):
            yield (
                ctx,
                hp.decide(
                    "kanban_create", {"title": MARK, "body": MARK, "assignee": target, "idempotency_key": MARK}, ctx
                ),
            )
            yield (
                ctx,
                hp.decide("kanban_create", {"title": MARK, "assignee": target, "parents": [MARK], "board": MARK}, ctx),
            )
            yield ctx, hp.decide("kanban_request_review", {"summary": MARK, "reviewer": target or "role-b"}, ctx)
            yield ctx, hp.decide("cronjob_manage", {"action": "create", "prompt": MARK, "name": MARK}, ctx)


def test_every_relay_message_is_ascii_prefixed_and_free_of_card_text():
    refusals = [v for _, v in _matrix() if v.refuse]
    assert len(refusals) > 40
    for v in refusals:
        assert v.message.startswith("loop-guard: ") and v.message.isascii() and MARK not in v.message
        assert v.target.isascii() and MARK not in v.target
