# SPDX-License-Identifier: Apache-2.0
"""Hand-off loop guard, Hermes side (T1.154; docs/architecture.md section 2.3): the ``pre_tool_call`` hook.

Registered by ``register()``; the decision table is ``handoff_policy``, the board reads are ``handoff_scope``. Tools
other than the hand-off tools (and unknown ``kanban_*`` tools), and calls of them that hand nothing on, return at
once: no board read, no log. For a hand-off attempt the hook learns where it runs (Hermes modules are imported
lazily, only in the adapters, never at import time):

* worker (``HERMES_KANBAN_TASK``): is the worker's task, or a task up its creator chain, in glasses scope
  (a ``glasses`` subscription or a creator profile from ``handoff_origin_profiles``)? Board reads only.
* session: is it a glasses session, which profile is it, what is ``kanban.dispatch_profiles``?

A refused worker hand-off logs one WARNING (task id, tool, target; never title, body or command text). A refused
``kanban_create`` / ``kanban_request_review`` also runs the native ``kanban_block`` for the worker's own task (kind
``needs_input``, reason ``loop-guard: ...``), which ends the run and reaches the glasses lane of its origin as a blocked
notice; a refused terminal command or unknown tool is a plain tool error. With the layer-2b relay settings
(T1.236, ``handoff_scope.relay_rules``) a glasses worker's ``kanban_create`` / review hand-off and a glasses session's
``kanban_create`` also get the relay rules and the board facts they need (``handoff_relay``); a relay refused at the
per-minute limit or for an argument does not stop the task, and a relaying worker's scheduled job is refused. Fails
closed: when the context or the facts cannot be read, or it looks like a worker without a task id, the hand-off is
refused with ``UNVERIFIED_MESSAGE``. The first
hook call in a worker or glasses session checks that Hermes still has the three guarded tools and logs one ERROR
if not. Hermes refs: the pinned clone ``bf0203a794``.
"""

from __future__ import annotations

import json
import logging
import os
from collections.abc import Mapping
from dataclasses import replace

from . import handoff_policy as policy
from . import handoff_relay as relay
from . import handoff_scope as scope
from .config import PLATFORM_NAME

logger = logging.getLogger(__name__)

UNVERIFIED_MESSAGE = "loop-guard: could not verify where this call runs; hand-off refused"
TASK_ENV = "HERMES_KANBAN_TASK"  # set by the dispatcher for a worker (hermes_cli/kanban_db_dispatch.py)
SOURCE_ENV, RUN_ENV = "HERMES_SESSION_SOURCE", "HERMES_KANBAN_RUN_ID"  # set by the dispatcher together with the task id
_HOOKED_TOOLS = policy.GUARDED_TOOLS | {relay.JOB_TOOL}  # the job tool only for a relaying worker (T1.236)

Directive = dict[str, str]
_state = {"canary_done": False}


def _worker_task() -> str:
    """The worker's task id, ``""`` in a session. Worker variables without a task id refuse (Hermes renamed one)."""
    task_id = os.environ.get(TASK_ENV, "").strip()
    if not task_id and (os.environ.get(SOURCE_ENV) == "kanban" or os.environ.get(RUN_ENV, "").strip()):
        raise scope.ScopeUnverified("worker variables are set without a task id")
    return task_id


def _in_guarded_context() -> bool:
    if os.environ.get(TASK_ENV, "").strip() or os.environ.get(RUN_ENV, "").strip():
        return True
    try:
        from gateway.session_context import get_session_env
    except ImportError:
        return False
    return bool(get_session_env("HERMES_SESSION_PLATFORM", "") == PLATFORM_NAME)


def _canary() -> None:
    """Once per process, in a worker or glasses session: log an ERROR when Hermes lost a guarded tool name."""
    if _state["canary_done"] or not _in_guarded_context():
        return
    _state["canary_done"] = True
    try:
        from tools.registry import registry

        missing = sorted(policy.GUARDED_TOOLS - set(registry.get_all_tool_names()))
    except Exception as exc:  # noqa: BLE001 - a canary never breaks a tool call
        logger.error("loop-guard: could not read the Hermes tool registry (%s)", type(exc).__name__)
        return
    if missing:
        logger.error("loop-guard: Hermes has no tool named %s; the hand-off guard cannot see it", ", ".join(missing))


def _dispatch_list(normalize: object) -> frozenset[str] | None:
    try:
        from hermes_cli.kanban_db_dispatch import _dispatch_profile_allowlist  # same list the dispatcher applies
    except ImportError:
        logger.warning("loop-guard: Hermes has no dispatch-profile reader; the dispatch_profiles rule is off")
        return None
    allowed = _dispatch_profile_allowlist(normalize)
    return None if allowed is None else frozenset(allowed)


def _session_context() -> policy.Context:
    from gateway.session_context import get_session_env

    if get_session_env("HERMES_SESSION_PLATFORM", "") != PLATFORM_NAME:
        return policy.Context(worker=False, glasses=False)
    from hermes_cli.profiles import current_profile_name, normalize_profile_name

    return policy.Context(
        worker=False,
        glasses=True,
        own_profile=str(current_profile_name("default")),
        dispatch_profiles=_dispatch_list(normalize_profile_name),
    )


def _with_relay(ctx: policy.Context, tool_name: str, task_id: str) -> policy.Context:
    """The context plus the relay rules and the board facts a relay check needs (T1.236); only for a glasses
    worker or session and a tool those rules judge, so other calls read nothing more than under T1.154."""
    wanted = relay.RELAY_TOOLS | {relay.JOB_TOOL} if task_id else {"kanban_create"}
    if not ctx.glasses or tool_name not in wanted or (rules := scope.relay_rules()) is None:
        return ctx
    if not task_id:
        minute = scope.session_minute_cards(rules.origin.names, rules.max_per_minute)
        return replace(ctx, relay_rules=rules, relay_facts=policy.RelayFacts(0, 0, minute))
    from hermes_cli.profiles import current_profile_name

    facts = scope.relay_facts(task_id, rules) if tool_name in relay.RELAY_TOOLS else None
    return replace(ctx, own_profile=str(current_profile_name("default")), relay_rules=rules, relay_facts=facts)


def _stop_task(reason: str) -> bool:
    """Block the worker's own task through the native tool (not through the hook: no recursion)."""
    from tools.registry import registry

    answer = registry.dispatch("kanban_block", {"reason": reason, "kind": "needs_input"})
    result = json.loads(answer) if isinstance(answer, str) else answer
    return isinstance(result, dict) and result.get("ok") is True


def _decide(
    tool_name: str, target: str | None, task_id: str, params: Mapping[str, object] | None = None
) -> policy.Verdict:
    """The verdict of a hand-off attempt (``target``) or of a scheduled job (``target`` None, T1.236)."""
    ctx = policy.Context(worker=True, glasses=scope.task_in_scope(task_id)) if task_id else _session_context()
    ctx = _with_relay(ctx, tool_name, task_id)
    args = params if params is not None else {}
    if target is None:
        verdict = policy.decide(tool_name, args, ctx)
    else:
        verdict = policy.verdict_for(tool_name, target, ctx, args)
    if verdict.refuse and ctx.worker:
        logger.warning("loop-guard: task %s: refused %s to %s", task_id, tool_name, verdict.target)
    if verdict.stop_task:
        try:
            stopped = _stop_task(verdict.message)
        except Exception as exc:  # noqa: BLE001 - the refusal stands whether or not the task could be blocked
            logger.warning("loop-guard: could not stop task %s (%s)", task_id, type(exc).__name__)
        else:
            if not stopped:
                logger.warning("loop-guard: could not stop task %s (kanban_block refused)", task_id)
    return verdict


def _check(tool_name: str, params: Mapping[str, object]) -> policy.Verdict | None:
    target = policy.handoff_target(tool_name, params)
    if target is None and not relay.schedules_job(tool_name, params):
        return None
    task_id = _worker_task()
    if target is None and (not task_id or scope.relay_rules() is None):
        return None  # a job outside a relaying worker is not read, as under T1.154
    return _decide(tool_name, target, task_id, params)


def pre_tool_call(tool_name: str = "", args: object = None, **_payload: object) -> Directive | None:
    """Hermes ``pre_tool_call`` hook: a ``block`` directive vetoes the call, ``None`` lets it run."""
    _canary()
    if tool_name not in _HOOKED_TOOLS and not policy.is_unknown_kanban_tool(tool_name):
        return None
    params: Mapping[str, object] = args if isinstance(args, dict) else {}
    try:
        verdict = _check(tool_name, params)
    except Exception as exc:  # noqa: BLE001 - fail closed: no verdict, no hand-off; the class name only is logged
        logger.warning("loop-guard: check failed for %s (%s); hand-off refused", tool_name, type(exc).__name__)
        return {"action": "block", "message": UNVERIFIED_MESSAGE}
    return {"action": "block", "message": verdict.message} if verdict is not None and verdict.refuse else None
