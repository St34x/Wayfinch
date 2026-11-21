# SPDX-License-Identifier: Apache-2.0
"""Hand-off loop guard, board reads (T1.154; docs/architecture.md section 2.3): is a worker's task in glasses scope?

Adapter layer: Hermes modules are imported lazily, here only. This module writes nothing to the board, but Hermes'
``connect()`` can initialise a board that does not exist yet and its config loader may write a backup copy of
``config.yaml`` into the worker's home. A worker's task is in
scope when it, or a task up its creator chain, has a ``glasses`` notify subscription or was created by a profile in
``plugins.entries.glasses.settings.handoff_origin_profiles``. The creator chain (``creator_task_id`` of the
``created`` event) is a tool-path anchor only: ``hermes kanban create`` from a worker's terminal records none.
A subscription row is mutable (``notify-unsubscribe``, Hermes drops it after repeated send failures), which is why
it is never the only anchor. Anything that cannot be read raises ``ScopeUnverified``: the caller refuses.

The stage-1 ledger signal (``design/origin-attestation.md``, T1.218-T1.220) will be a second anchor next to this
one; until then a guard outside the Hermes process is the control for cards whose subscription is gone.

Relay (T1.236): ``relay_rules`` reads the five ``handoff_*`` relay settings (absent: ``None``, the strict rule;
invalid: ``None`` and one WARNING per process). ``relay_facts`` reads, with SQL on the Hermes tables ``tasks`` and
``task_events``, the steps from the worker's card up its creator edges (``creator_task_id``, else
``from_decompose_of``: a split piece is one step below its root) to the top card, then the cards of the top card's
tree (both edges, at most 8 levels and ``max_per_request + 1`` cards), their review hand-off events and how many of
both are from the last 60 s; ``session_minute_cards`` counts the cards the front-desk profiles created in the last
60 s, any session. A loop, a card without a ``created`` event, both edges on one card, a top card that a
``decomposed`` event lists as a piece, or an unreadable ``decomposed`` event raise ``ScopeUnverified``; a chain longer
than the walk gets a depth above every ``max_hops``. Created events whose payload is not JSON name no parent.
"""

from __future__ import annotations

import contextlib
import json
import logging
import time
from collections.abc import Iterator, Mapping
from typing import Any

from . import handoff_relay as relay
from .config import PLATFORM_NAME

logger = logging.getLogger(__name__)

CHAIN_DEPTH = 8
ORIGIN_SETTING = "handoff_origin_profiles"
_state = {"origin_warned": False, "relay_warned": False}
_EDGES = ("creator_task_id", "from_decompose_of")
_CREATED = "SELECT payload FROM task_events WHERE task_id = ? AND kind = 'created' ORDER BY id LIMIT 1"
_CHILDREN = (  # the cards whose created event names one of the ids as creator or split root
    "SELECT task_id FROM task_events WHERE kind = 'created' AND json_valid(payload) AND ("
    "json_extract(payload, '$.creator_task_id') IN (SELECT value FROM json_each(?)) OR "
    "json_extract(payload, '$.from_decompose_of') IN (SELECT value FROM json_each(?))) LIMIT ?"
)
_REVIEWS = (
    "SELECT created_at FROM task_events WHERE kind IN ('review_requested', 'changes_requested') "
    "AND task_id IN (SELECT value FROM json_each(?)) LIMIT ?"
)
_CARD_TIMES = "SELECT created_at FROM tasks WHERE id IN (SELECT value FROM json_each(?))"
_DECOMPOSED = "SELECT payload FROM task_events WHERE kind = 'decomposed'"
_SESSION = (
    "SELECT COUNT(*) FROM (SELECT 1 FROM tasks WHERE lower(trim(created_by)) IN (SELECT value FROM json_each(?)) "
    "AND created_at >= ? LIMIT ?)"
)


class ScopeUnverified(Exception):
    """The scope of a task could not be established (the message carries no board text)."""


def _settings(config: object) -> Mapping[str, object]:
    for key in ("plugins", "entries", PLATFORM_NAME, "settings"):
        config = config.get(key) if isinstance(config, Mapping) else None
    return config if isinstance(config, Mapping) else {}


def _load_settings() -> Mapping[str, object]:
    from hermes_cli.config_effective import load_user_config_effective  # the reader of kanban.dispatch_profiles

    return _settings(load_user_config_effective(fail_closed=True))


def origin_profiles(settings: Mapping[str, object] | None = None) -> frozenset[str]:
    """Profiles whose cards are glasses hand-offs (the front-desk profile); empty (one WARNING) when unset."""
    raw = (_load_settings() if settings is None else settings).get(ORIGIN_SETTING)
    if raw is None:
        if not _state["origin_warned"]:
            _state["origin_warned"] = True
            logger.warning(
                "loop-guard: %s is not set; only subscriptions and the creator chain anchor glasses tasks",
                ORIGIN_SETTING,
            )
        return frozenset()
    if not isinstance(raw, list | tuple) or not all(isinstance(x, str) for x in raw):
        raise ScopeUnverified(f"{ORIGIN_SETTING} is not a list of names")
    return frozenset(x.strip().lower() for x in raw if x.strip())


def _subscribed(conn: Any, task_id: str) -> bool:
    from hermes_cli import kanban_db_notify

    subs = kanban_db_notify.list_notify_subs(conn, task_id)
    if subs and not any("platform" in sub for sub in subs):
        raise ScopeUnverified("subscription rows have no platform key")  # Hermes renamed the column
    return any(sub.get("platform") == PLATFORM_NAME for sub in subs)


def _creator(conn: Any, task_id: str) -> str | None:
    from hermes_cli import kanban_db

    for event in kanban_db.list_events(conn, task_id):
        if event.kind == "created":
            creator = (event.payload or {}).get("creator_task_id")
            return str(creator) if creator else None
    raise ScopeUnverified("task has no created event")


def task_in_scope(task_id: str) -> bool:
    """A subscription or a listed creator profile on the task or up its creator chain; reads the board."""
    from hermes_cli import kanban_db, kanban_db_connect

    origins = origin_profiles()
    conn = kanban_db_connect.connect(board=None)
    try:
        seen: set[str] = set()
        current: str | None = task_id
        while current is not None and len(seen) <= CHAIN_DEPTH:
            task = kanban_db.get_task(conn, current)
            if task is None or current in seen:
                raise ScopeUnverified("task is missing from the board or the creator chain loops")
            seen.add(current)
            if str(task.created_by or "").strip().lower() in origins or _subscribed(conn, current):
                return True
            current = _creator(conn, current)
    finally:
        conn.close()
    if current is not None:
        raise ScopeUnverified(f"creator chain is deeper than {CHAIN_DEPTH}")
    return False


def relay_rules() -> relay.RelayRules | None:
    """The layer-2b relay rules; ``None`` (the strict rule) when the keys are absent or invalid (one WARNING), or
    when Hermes has no config reader (then the T1.154 rules apply, as before relays existed)."""
    try:
        settings = _load_settings()
        return relay.rules_from_settings(settings, origin_profiles(settings))
    except ImportError:
        return None
    except relay.InvalidRelaySettings as exc:
        if not _state["relay_warned"]:
            _state["relay_warned"] = True
            logger.warning("loop-guard: %s; relays are off and the strict rule applies", exc)
        return None


@contextlib.contextmanager
def _board() -> Iterator[Any]:
    from hermes_cli import kanban_db_connect

    conn = kanban_db_connect.connect(board=None)
    try:
        yield conn
    finally:
        conn.close()


def _edge(conn: Any, task_id: str) -> str | None:
    """The card's creator edge: ``creator_task_id``, else ``from_decompose_of`` (a split piece), else ``None``."""
    row = conn.execute(_CREATED, (task_id,)).fetchone()
    try:
        payload = json.loads(row[0] or "{}") if row is not None else None
    except ValueError:
        payload = None
    if not isinstance(payload, dict):
        raise ScopeUnverified("a card of the chain has no readable created event")
    edges = [payload[key] for key in _EDGES if payload.get(key)]
    if len(edges) > 1 or not all(isinstance(edge, str) for edge in edges):
        raise ScopeUnverified("a created event carries both creator edges or a malformed one")
    return edges[0] if edges else None


def _chain_top(conn: Any, task_id: str) -> tuple[int, str | None]:
    """The worker card's step and the top card of its chain; ``(CHAIN_DEPTH + 2, None)`` beyond the walk."""
    seen: list[str] = []
    current: str | None = task_id
    while current is not None and len(seen) <= CHAIN_DEPTH:
        if current in seen:
            raise ScopeUnverified("the creator chain loops")
        seen.append(current)
        parent = _edge(conn, current)
        if parent is None:
            return len(seen), current
        current = parent
    return CHAIN_DEPTH + 2, None


def _check_top(conn: Any, top: str) -> None:
    """A top card must not be a split piece whose edge is missing (it would get a fresh budget)."""
    for (payload,) in conn.execute(_DECOMPOSED):
        try:
            pieces = json.loads(payload or "").get("child_ids")
        except (ValueError, AttributeError):
            pieces = None
        if not isinstance(pieces, list) or not all(isinstance(x, str) for x in pieces):
            raise ScopeUnverified("a decomposed event does not list its pieces")
        if top in pieces:
            raise ScopeUnverified("a split piece has no from_decompose_of edge")


def _tree(conn: Any, top: str, limit: int) -> list[str]:
    """The top card and the cards below it, level by level, at most ``limit + 1`` cards and CHAIN_DEPTH levels."""
    tree, level = [top], [top]
    for _ in range(CHAIN_DEPTH):
        if not level or len(tree) > limit:
            break
        ids = json.dumps(level)
        rows = conn.execute(_CHILDREN, (ids, ids, limit + 1 - len(tree))).fetchall()
        level = list(dict.fromkeys(row[0] for row in rows if row[0] not in tree))
        tree += level
    return tree[: limit + 1]


def relay_facts(task_id: str, rules: relay.RelayRules) -> relay.RelayFacts:
    """Step, request count (cards and review hand-offs) and last-minute count of the worker's request tree."""
    limit = rules.max_per_request
    with _board() as conn:
        depth, top = _chain_top(conn, task_id)
        if top is None:  # deeper than the walk: no step is left, and the request counts as full
            return relay.RelayFacts(depth, limit, 0, frozenset({task_id}))
        _check_top(conn, top)
        tree = _tree(conn, top, limit)
        ids = json.dumps(tree)
        reviews = [row[0] for row in conn.execute(_REVIEWS, (ids, limit + 1))]
        times = [row[0] for row in conn.execute(_CARD_TIMES, (ids,))] + reviews
    since = int(time.time()) - 60
    recent = sum(1 for stamp in times if isinstance(stamp, int) and stamp >= since)
    return relay.RelayFacts(depth, len(tree) + len(reviews), recent, frozenset(tree) | {task_id})


def session_minute_cards(origin: frozenset[str], limit: int) -> int:
    """Cards created by a front-desk profile in the last 60 s, whatever their session (at most ``limit + 1``)."""
    with _board() as conn:
        row = conn.execute(_SESSION, (json.dumps(sorted(origin)), int(time.time()) - 60, limit + 1)).fetchone()
    return int(row[0])
