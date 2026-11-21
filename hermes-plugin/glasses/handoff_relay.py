# SPDX-License-Identifier: Apache-2.0
"""Hand-off relay of glasses work (T1.236; option A stage 1, docs/handoff-guard.md), pure rules.

With relay rules in the ``handoff_policy.Context`` a glasses-scope worker may hand work on with ``kanban_create``;
the checks run in this order and the first one that fails decides:

0. the target is not a plain profile name (ASCII, at most 64 characters): refused, task stopped;
7. ``kanban_create`` carries an argument outside ``title assignee body parents priority idempotency_key triage``, or
   one of them with a wrong value (``parents``: at most 8 card ids of the worker's own request tree, none from a
   session; ``priority`` an integer; ``idempotency_key`` text of at most 128 characters; ``triage`` a boolean):
   refused naming the argument, not stopped;
1. the target is a front-desk profile (``origin``): refused, stopped;
2. the worker's profile or the target is outside the ``relay`` set: refused, stopped;
3. no facts: the caller applies today's strict rule (``None``);
4. ``kanban_create`` only: ``depth + 1 > max_hops``: refused, stopped;
5. ``request_cards >= max_per_request``: refused, stopped;
6. ``minute_cards >= max_per_minute``: refused, not stopped (the worker may retry later).

A review hand-off (``kanban_request_review`` with a reviewer, ``kanban_request_changes`` with a target) gets rules
0-3, 5 and 6. A glasses session's ``kanban_create`` gets 0, 7, 1 and, with facts, 6; its own-profile and dispatch
rules follow in the policy. A glasses-scope worker's ``cronjob_manage`` ``create``/``update`` is refused, not
stopped. Without relay rules nothing here applies (the T1.154 rule). No I/O here.
"""

from __future__ import annotations

import re
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from typing import Protocol

NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")  # a profile name; `[A-Za-z]` never matches U+212A
TASK_ID = re.compile(r"t_[0-9a-f]{8}")  # the shape of a Hermes task id
RELAY_TOOLS = frozenset({"kanban_create", "kanban_request_review", "kanban_request_changes"})
JOB_TOOL = "cronjob_manage"
CREATE_ARGS = ("title", "assignee", "body", "parents", "priority", "idempotency_key", "triage")
INVALID_NAME_MESSAGE = "loop-guard: refused a hand-off to an invalid profile name"
JOB_MESSAGE = "loop-guard: refused scheduling a job from a glasses task"
_TARGET_ARG = {"kanban_create": "assignee", "kanban_request_review": "reviewer"}
_LIMITS = {"handoff_max_hops": 8, "handoff_max_cards_per_request": 1000, "handoff_max_cards_per_minute": 120}
RELAY_KEY, EXCEPT_KEY = "handoff_relay_profiles", "handoff_relay_except"
SETTING_KEYS = (RELAY_KEY, EXCEPT_KEY, *_LIMITS)


def profile_key(name: object) -> str | None:
    """The normalised profile name (stripped, lower case), or ``None`` for a name outside the pattern."""
    if not isinstance(name, str) or not NAME.fullmatch(name.strip(" \t")):
        return None
    return name.strip(" \t").lower()


@dataclass(frozen=True)
class ProfileSet:
    names: frozenset[str]
    everyone: bool = False
    excluded: frozenset[str] = frozenset()

    def contains(self, name: object) -> bool:
        key = profile_key(name)
        if key is None or key in {profile_key(x) for x in self.excluded}:
            return False
        return self.everyone or key in {profile_key(x) for x in self.names}


@dataclass(frozen=True)
class RelayRules:
    relay: ProfileSet
    origin: ProfileSet
    max_hops: int
    max_per_request: int
    max_per_minute: int


@dataclass(frozen=True)
class RelayFacts:
    depth: int  # step of the worker's own card; the front desk's card is 1
    request_cards: int  # cards (and review hand-offs) in the tree under the first-hop card, that card included
    minute_cards: int  # those of the last 60 s
    tree_ids: frozenset[str] = frozenset()  # ids of the cards of that tree the board walk read


@dataclass(frozen=True)
class Verdict:
    refuse: bool
    stop_task: bool = False
    target: str = ""
    message: str = ""


ALLOW = Verdict(refuse=False)


class Where(Protocol):
    @property
    def worker(self) -> bool: ...
    @property
    def glasses(self) -> bool: ...
    @property
    def own_profile(self) -> str: ...
    @property
    def relay_rules(self) -> RelayRules | None: ...
    @property
    def relay_facts(self) -> RelayFacts | None: ...


@dataclass(frozen=True)
class _Call:
    tool: str
    target: str
    args: Mapping[str, object]
    where: Where
    rules: RelayRules


def _refuse(call: _Call, message: str, stop: bool) -> Verdict:
    target = call.target if NAME.fullmatch(call.target) else "<invalid>"
    return Verdict(refuse=True, stop_task=stop and call.where.worker, target=target, message=message)


def _limit(call: _Call, limit: str, stop: bool) -> Verdict:
    return _refuse(call, f"loop-guard: refused hand-off to {call.target}: {limit}", stop)


def _bad_name(call: _Call) -> Verdict | None:  # rule 0
    raw = call.args.get(_TARGET_ARG.get(call.tool, ""), call.target)
    if isinstance(raw, str) and raw.isascii() and NAME.fullmatch(call.target):
        return None
    shown = "<none>" if call.target == "<none>" else "<invalid>"
    return Verdict(refuse=True, stop_task=call.where.worker, target=shown, message=INVALID_NAME_MESSAGE)


def _parents_ok(value: object, call: _Call) -> bool:
    if (
        not isinstance(value, list)
        or len(value) > 8
        or not all(isinstance(x, str) and TASK_ID.fullmatch(x) for x in value)
    ):
        return False
    facts = call.where.relay_facts
    if not call.where.worker:
        return not value
    return facts is None or set(value) <= facts.tree_ids  # without facts rule 3 refuses anyway


_VALUES: dict[str, tuple[Callable[[object, _Call], bool], str]] = {
    "parents": (_parents_ok, "at most 8 card ids of this request's own tree, none from a glasses session"),
    "priority": (lambda v, _: type(v) is int, "a whole number"),
    "idempotency_key": (lambda v, _: isinstance(v, str) and len(v) <= 128, "text of at most 128 characters"),
    "triage": (lambda v, _: isinstance(v, bool), "true or false"),
}


def _bad_argument(call: _Call) -> Verdict | None:  # rule 7
    if call.tool != "kanban_create":
        return None
    for key in call.args:
        if key not in CREATE_ARGS:
            shown = re.sub(r"[^A-Za-z0-9_-]", "?", str(key))[:40]
            only = ", ".join(CREATE_ARGS)
            return _refuse(
                call, f"loop-guard: refused the kanban_create argument {shown}; glasses work may set only {only}", False
            )
    for key, (valid, rule) in _VALUES.items():
        if key in call.args and not valid(call.args[key], call):
            return _refuse(call, f"loop-guard: refused the kanban_create argument {key}: {rule}", stop=False)
    return None


def _front_desk(call: _Call) -> Verdict | None:  # rule 1
    if call.rules.origin.contains(call.target):
        return _limit(call, "glasses work never goes back to the front desk", stop=True)
    return None


def _outside(call: _Call) -> Verdict | None:  # rule 2, workers
    relay = call.rules.relay
    if not call.where.worker or (relay.contains(call.where.own_profile) and relay.contains(call.target)):
        return None
    return _limit(call, "your profile and the target must both be relay profiles", stop=True)


def _counts(call: _Call, facts: RelayFacts) -> Verdict | None:  # rules 4-6
    rules = call.rules
    if call.where.worker and call.tool == "kanban_create" and facts.depth + 1 > rules.max_hops:
        return _limit(call, f"at most {rules.max_hops} steps from the front desk", stop=True)
    if call.where.worker and facts.request_cards >= rules.max_per_request:
        return _limit(call, f"at most {rules.max_per_request} cards and reviews per request", stop=True)
    if facts.minute_cards >= rules.max_per_minute:
        return _limit(call, f"at most {rules.max_per_minute} new cards per minute; try again in a minute", stop=False)
    return None


def relay_verdict(tool: str, target: str, where: Where, args: Mapping[str, object]) -> Verdict | None:
    """A relay verdict, or ``None`` when the caller's T1.154 rule decides (no rules, a tool or a session call these
    rules do not cover, or a worker without facts). A session gets refusals only: its other rules follow."""
    rules = where.relay_rules
    if rules is None or tool not in RELAY_TOOLS or (not where.worker and tool != "kanban_create"):
        return None
    call = _Call(tool, target, args, where, rules)
    for check in (_bad_name, _bad_argument, _front_desk, _outside):
        if (refused := check(call)) is not None:
            return refused
    facts = where.relay_facts
    if facts is None:
        return None  # rule 3: today's refusal for a worker; the session's own rules for a session
    counted = _counts(call, facts)
    return counted if counted is not None or not where.worker else ALLOW


def schedules_job(tool: str, args: Mapping[str, object]) -> bool:
    """A ``cronjob_manage`` call that creates or changes a scheduled job (Hermes strips and lower-cases the action)."""
    action = args.get("action")
    return tool == JOB_TOOL and isinstance(action, str) and action.strip().lower() in {"create", "update"}


def job_verdict(tool: str, args: Mapping[str, object], where: Where) -> Verdict | None:
    """``cronjob_manage`` ``create``/``update`` from a relaying glasses-scope worker, else ``None``."""
    if not schedules_job(tool, args):
        return None
    if where.relay_rules is None or not (where.worker and where.glasses):
        return ALLOW
    return Verdict(refuse=True, target=JOB_TOOL, message=JOB_MESSAGE)


class InvalidRelaySettings(ValueError):
    """A relay setting has a wrong shape; the message names the key, never its value."""


def _names(key: str, value: object) -> frozenset[str]:
    """A non-empty list of distinct profile names (compared normalised)."""
    keys = [profile_key(x) for x in value] if isinstance(value, list) else []
    if not keys or None in keys or len(set(keys)) != len(keys):
        raise InvalidRelaySettings(f"{key} must be a non-empty list of distinct profile names")
    return frozenset(k for k in keys if k is not None)


def _relay_set(settings: Mapping[str, object]) -> ProfileSet:
    value = settings.get(RELAY_KEY)
    if value == "*":
        excluded = _names(EXCEPT_KEY, settings[EXCEPT_KEY]) if EXCEPT_KEY in settings else frozenset()
        return ProfileSet(frozenset(), everyone=True, excluded=excluded)
    if EXCEPT_KEY in settings:
        raise InvalidRelaySettings(f'{EXCEPT_KEY} is allowed only with {RELAY_KEY} "*"')
    return ProfileSet(_names(RELAY_KEY, value))


def _whole(key: str, value: object) -> int:
    if type(value) is not int or not 1 <= value <= _LIMITS[key]:
        raise InvalidRelaySettings(f"{key} must be a whole number from 1 to {_LIMITS[key]}")
    return value


def rules_from_settings(settings: Mapping[str, object], origin: frozenset[str]) -> RelayRules | None:
    """The relay rules from the plugin settings (design 10.2 shapes and bounds); ``None`` when no relay key is set.
    Raises ``InvalidRelaySettings`` for any other shape, a missing key included, and without a front-desk profile."""
    if not any(key in settings for key in SETTING_KEYS):
        return None
    if not origin:
        raise InvalidRelaySettings("handoff_origin_profiles is not set, so no card is known as the front desk's")
    hops, request, minute = (_whole(key, settings.get(key)) for key in _LIMITS)
    return RelayRules(_relay_set(settings), ProfileSet(origin), hops, request, minute)
