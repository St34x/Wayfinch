# SPDX-License-Identifier: Apache-2.0
"""Immediate revocation (T1.63a): ``Revoker.revoke_now(device_id, reason) -> counts``, ``is_revoked`` and the hook
registry ``on_revoke(name, hook)``. Adapter layer (asyncio, a worker thread for the overlay write).

``revoke_now`` runs these steps; each is fail-safe (a raise or a timeout is logged by type, never by text, and the
next step still runs):

1. the flip: the in-memory revoked set (``is_revoked`` answers from it at once, so a reconnect that reaches
   ``authenticate`` from here on is ``403 device_revoked``) and the device's connection marked revoked, its send queue
   halted and emptied (a burst queued at revoke time never reaches the peer; ``ConnectionTable.send`` is ``False``
   from now on; every later close of that connection, whatever started it, is ``4403``); then the deny overlay
   ``revoked-local.json`` (``DenyOverlay.deny``, T1.179) starts in a worker thread, never on the loop. An id the
   plugin does not hold (``known`` false: not in the signer's registry) gets no persistent record, and it is
   forgotten once the run ends (the memory never grows with ids nobody enrolled);
2. ``close_device(device_id, 4403)`` (T1.07c: queue discarded, transport aborted 500 ms after the close started),
   while the overlay write runs: the close never waits for the disk; the run then waits for the write;
3. the registered hooks, all started at once in registration order and bounded by one shared ``HOOK_TIMEOUT_S``
   window (so the step takes at most ``HOOK_TIMEOUT_S`` however many hooks are registered; a hook still running
   then is cancelled and left behind, never awaited); a hook adds only the count of its own registered name, clamped
   to ``admin_protocol.MAX_COUNT``, merged in registration order (T1.63b and later consumers register them; T1.63a
   registers none);
4. one audit entry: device id, reason code and counts, never a name, token or text (default: one INFO line).

The counts always hold ``sessions_closed`` (1 when the flip found a connection of the device or the close closed one),
set after the hooks (no hook can change it), and ``overlay_failed: 1``
when the overlay write (or the registry read before it) failed. A failed write raises the alert
``overlay_write_failed`` once per episode (from the first failure until no retry is left; the step's WARNING names the
exception type only), and the ``Revoker`` itself runs ``deny`` again for the same id after ``BACKOFF_S`` (1 s, 5 s,
30 s, then every 60 s) until it persists (no later ``deny`` is needed; one INFO line then; later answers carry no
``overlay_failed``); ``close()`` stops the retries and logs one WARNING line naming the ids whose write never
persisted (the operator runs ``revoke`` again after the restart), and a retry that a run still in flight would start
after ``close()`` is not started (its id gets the same WARNING line). One revocation is one run: a second ``revoke_now``
of the same id (the signer's backstop and the admin socket both reach it) waits for the first run and answers its
counts with no second cut and no second audit entry; only a failed overlay write is tried once more. Hooks are
therefore called once per id. A hook whose own task ends cancelled is a failed hook like one that raised (the run goes
on to its audit entry and its answer). A run that is itself cancelled (the gateway stops) cancels its running hooks
and writes no audit entry; the next call, and every caller still waiting on it, runs the whole cut again. A revocation
is never undone in this process.

``is_revoked`` answers only for this process's revocations; the full answer (overlay, outbox, the signer's file) is
``revoked_ids.RevokedIds.is_revoked``.

A bad ``devices.json`` (T1.63c): ``registry_state(True)``, called by ``RevokedIds`` once when a bad-file episode
starts, raises the alert ``registry_bad`` and runs ``cut_all``: every live session is closed ``1001 going_away`` (the
phone reconnects with its backoff and wipes nothing; never ``4403``, on which every phone wipes itself; while the file
stays bad ``server_auth`` answers the reconnect ``503`` with ``Retry-After``) and the table
closes every connection it admits ``1001`` until ``registry_state(False)`` (the episode's end: the alert
``registry_restored``) lifts that. The default alert is one WARNING line by kind (the HUD and Telegram notice is T1.46).
"""

from __future__ import annotations

import asyncio
import itertools
import logging
import re
from collections.abc import Awaitable, Callable, Mapping, Sequence
from typing import Any, Protocol

from .admin_protocol import MAX_COUNT, MAX_COUNTS, OVERLAY_FAILED
from .connections import CLOSE_GOING_AWAY
from .connections import CLOSE_REVOKED as CLOSE_REVOKED  # the phone wipes on this code (protocol/README.md)

_LOG = logging.getLogger(__name__)
HOOK_TIMEOUT_S = 2.0  # all hooks together (they run at once); a hook running longer is logged as a timeout
BACKOFF_S = (1.0, 5.0, 30.0, 60.0)  # the retry of a failed overlay write; the last step repeats until it persists
SESSIONS = "sessions_closed"  # the count name fixed by T1.15e spec item 7
MAX_HOOKS = MAX_COUNTS - 2  # the answer also holds sessions_closed and, on a failed write, overlay_failed
REGISTRY_BAD, REGISTRY_RESTORED, OVERLAY_WRITE_FAILED = "registry_bad", "registry_restored", "overlay_write_failed"
_NAME = re.compile(r"[a-z][a-z0-9_]{0,31}")  # admin_protocol's count-name pattern

Hook = Callable[[str], Awaitable[Mapping[str, int]]]
Audit = Callable[[str, str, Mapping[str, int]], None]
Alert = Callable[[str], None]
Close = Callable[[str, int], Awaitable[bool]]


class Closable(Protocol):
    async def close(self, code: int) -> None: ...


class Table(Protocol):
    """The part of ``connections.ConnectionTable`` the cut uses."""

    def halt(self, device_id: str) -> bool | None: ...

    async def close_device(self, device_id: str, code: int) -> bool: ...

    def hold(self, code: int) -> Sequence[Closable]: ...

    def lift(self) -> None: ...


def log_audit(device_id: str, reason: str, counts: Mapping[str, int]) -> None:
    """The default audit entry (T1.14 not built): one INFO line, id, reason code and counts only."""
    listed = " ".join(f"{name}={value}" for name, value in counts.items())
    _LOG.info("glasses revoke: deviceId=%s reason=%s %s", device_id, reason, listed)


def log_alert(kind: str) -> None:
    """The default alert (the HUD and Telegram notice is T1.46): one WARNING line, the kind only."""
    _LOG.warning("glasses revoke: alert %s", kind)


class Revoker:
    """The revoked set, the hook registry and the cut (see the module); built before the app, bound to its table.
    ``sleep`` is the retry's wait (tests inject their own)."""

    def __init__(
        self,
        deny: Callable[[str], None],
        known: Callable[[str], bool],
        audit: Audit = log_audit,
        alert: Alert = log_alert,
    ) -> None:
        self._deny, self._known, self._audit, self._alert = deny, known, audit, alert
        self._revoked: set[str] = set()
        self._runs: dict[str, asyncio.Future[dict[str, int]]] = {}
        self._hooks: list[tuple[str, Hook]] = []
        self._table: Table | None = None
        self._close: Close | None = None
        self._retries: dict[str, asyncio.Task[None]] = {}  # a failed overlay write per id, retried until it persists
        self._cuts: set[asyncio.Future[int]] = set()  # cut_all's closes, held until they end
        self._closed = False  # close() ran: no retry starts any more
        self.sleep: Callable[[float], Awaitable[None]] = asyncio.sleep

    def bind(self, table: Table, close: Close | None = None) -> None:
        """The connection table the cut halts and closes through (*close*: its ``close_device`` unless given)."""
        self._table, self._close = table, close or table.close_device

    def is_revoked(self, device_id: str) -> bool:
        """True once ``revoke_now`` (or ``flip``) ran for *device_id* in this process."""
        return device_id in self._revoked

    @property
    def count(self) -> int:
        """How many ids were revoked in this process (the admin socket's ``status``)."""
        return len(self._revoked)

    def on_revoke(self, name: str, hook: Hook) -> None:
        """Register *hook* under the count name *name* (unique; ``sessions_closed`` and ``overlay_failed`` are the
        cut's own; at most ``MAX_HOOKS``). The hook is called once per revoked id."""
        if type(name) is not str or _NAME.fullmatch(name) is None or name in (SESSIONS, OVERLAY_FAILED):
            raise ValueError("on_revoke: the name must be a count name")
        if any(name == known for known, _hook in self._hooks):
            raise ValueError("on_revoke: the name is registered already")
        if len(self._hooks) >= MAX_HOOKS:
            raise ValueError("on_revoke: too many hooks")
        self._hooks.append((name, hook))

    def flip(self, device_id: str) -> bool:
        """Step 1's synchronous half: the in-memory set, then the connection marked revoked and its send queue halted
        (no ``await`` in between). True: the device had a connection (its every later close is ``4403``)."""
        self._revoked.add(device_id)
        if self._table is None:
            return False
        try:
            return self._table.halt(device_id) is True
        except Exception as exc:  # noqa: BLE001 - the cut goes on; the type only
            _warn("halt", exc)
            return False

    async def revoke_now(self, device_id: str, reason: str) -> dict[str, int]:
        """Revoke *device_id* now (steps 1-4 of the module, once per id); returns the merged counts."""
        run = self._runs.get(device_id)
        if run is not None and not run.cancelled():
            return await self._joined(device_id, reason, run)
        run = self._runs[device_id] = asyncio.get_running_loop().create_future()
        try:  # the first call runs the cut in its own task (no extra hop between the close and the caller)
            counts = await self._cut(device_id, reason, self.flip(device_id))
        except BaseException:
            run.cancel()  # a cancelled run (shutdown) is run again by the next call and by every waiting joiner
            raise
        run.set_result(counts)
        return dict(counts)

    async def _joined(self, device_id: str, reason: str, run: asyncio.Future[dict[str, int]]) -> dict[str, int]:
        try:
            counts = await asyncio.shield(run)
        except asyncio.CancelledError:
            current = asyncio.current_task()
            if not run.cancelled() or (current is not None and current.cancelling()):
                raise  # this caller itself is cancelled
            return await self.revoke_now(device_id, reason)  # only the run was cancelled: this caller runs it again
        if counts.get(OVERLAY_FAILED) and await _step("deny", asyncio.to_thread(self._persist, device_id)) is not None:
            counts.pop(OVERLAY_FAILED, None)  # written now: later answers report it persisted
            self._end_retry(device_id)
        return dict(counts)

    async def backstop_close(self, device_id: str, _code: int) -> bool:
        """The cut of ``revoked_ids.RevokedIds`` (the mtime backstop): a device the signer's file newly lists as
        revoked goes through ``revoke_now`` (reason ``registry``; joins a run the admin socket started)."""
        counts = await self.revoke_now(device_id, "registry")
        return counts[SESSIONS] > 0

    def cut_all(self, code: int = CLOSE_GOING_AWAY, reason: str = REGISTRY_BAD) -> asyncio.Future[int]:
        """Close every live session with *code* (never ``4403``) and hold the table: it closes every connection it
        admits with *code* until ``registry_state(False)``. Synchronous up to the closes (no admit lands between the
        hold and the taking of the live sessions); the future gives the count of sessions closed (one INFO line)."""
        if code == CLOSE_REVOKED:
            raise ValueError("cut_all: 4403 makes every phone wipe itself")
        conns = self._table.hold(code) if self._table is not None else ()
        _LOG.info("glasses revoke: every session cut (reason=%s sessions=%d)", reason, len(conns))
        cut = asyncio.ensure_future(_close_each(conns, code))
        self._cuts.add(cut)
        cut.add_done_callback(self._cuts.discard)
        return cut

    def registry_state(self, bad: bool) -> None:
        """``RevokedIds``' bad-file episode (called once as it starts, once as it ends): the alert ``registry_bad``
        and ``cut_all``, or the alert ``registry_restored`` and the hold lifted."""
        if bad:
            _safe("cut", self.cut_all)
        elif self._table is not None:
            _safe("lift", self._table.lift)
        _safe("alert", self._alert, REGISTRY_BAD if bad else REGISTRY_RESTORED)

    def close(self) -> None:
        """Stop the overlay retries and the closes of ``cut_all`` (``disconnect()``); a retry a run still in flight
        would start later is not started. Dropped retries are one WARNING line with their ids. Never raises."""
        self._closed = True
        _dropped(sorted(self._retries))
        tasks: list[asyncio.Future[Any]] = [*self._retries.values(), *self._cuts]
        for task in tasks:
            task.cancel()
        self._retries.clear()

    async def _cut(self, device_id: str, reason: str, had: bool) -> dict[str, int]:
        persist = asyncio.ensure_future(_step("deny", asyncio.to_thread(self._persist, device_id)))
        closed = await _step("close", self._closing(device_id))
        held = await persist
        counts = await _run_hooks(list(self._hooks), device_id)
        counts[SESSIONS] = int(had or closed is True)  # the flip's connection closes 4403 whoever closes it
        if held is None:
            counts[OVERLAY_FAILED] = 1
            self._retry(device_id)
        _safe("audit", self._audit, device_id, reason, dict(counts))
        if held is False:  # not an id the plugin holds: nothing to keep (it cannot authenticate anyway)
            self._revoked.discard(device_id)
            self._runs.pop(device_id, None)
        return counts

    def _retry(self, device_id: str) -> None:
        """A failed overlay write: the alert when no retry runs yet (one per episode), then the retry of this id; after
        ``close()`` no retry starts (the id is named in the shutdown WARNING instead)."""
        if self._closed:
            _dropped([device_id])
            return
        if not self._retries:
            _safe("alert", self._alert, OVERLAY_WRITE_FAILED)
        if device_id not in self._retries:
            task = asyncio.get_running_loop().create_task(self._retrying(device_id), name="glasses-revoke-retry")
            self._retries[device_id] = task

    async def _retrying(self, device_id: str) -> None:
        """``deny`` for *device_id* again after each ``BACKOFF_S`` step until it persists (or the id is not held)."""
        for wait in itertools.chain(BACKOFF_S, itertools.repeat(BACKOFF_S[-1])):
            await self.sleep(wait)
            try:
                written = await asyncio.to_thread(self._persist, device_id)
            except Exception as exc:  # noqa: BLE001 - tried again at the next step; the type only, DEBUG
                _LOG.debug("glasses revoke: overlay retry failed (%s)", type(exc).__name__)
            else:
                self._retries.pop(device_id, None)
                run = self._runs.get(device_id)
                if run is not None and run.done() and not run.cancelled():
                    run.result().pop(OVERLAY_FAILED, None)  # later answers of this run report it persisted
                if written:
                    _LOG.info("glasses revoke: overlay write persisted on retry (deviceId=%s)", device_id)
                return

    def _end_retry(self, device_id: str) -> None:
        task = self._retries.pop(device_id, None)
        if task is not None:
            task.cancel()

    def _persist(self, device_id: str) -> bool:
        if self._known(device_id) is not True:  # an id the plugin never held gets no persistent record (T1.187)
            return False
        self._deny(device_id)
        return True

    async def _closing(self, device_id: str) -> bool:
        return self._close is not None and await self._close(device_id, CLOSE_REVOKED) is True


async def _close_each(conns: Sequence[Closable], code: int) -> int:
    """Close *conns* at once with *code*; a close that raises is logged by type and the others still close."""
    results = await asyncio.gather(*(conn.close(code) for conn in conns), return_exceptions=True)
    for result in results:
        if isinstance(result, Exception):
            _warn("cut_all close", result)
    return len(conns)


async def _run_hooks(hooks: list[tuple[str, Hook]], device_id: str) -> dict[str, int]:
    """Every hook at once (started in registration order), so one ``HOOK_TIMEOUT_S`` window bounds them all; the
    valid counts in registration order."""
    values = await asyncio.gather(*(_run_hook(name, hook, device_id) for name, hook in hooks))
    return {name: value for (name, _hook), value in zip(hooks, values, strict=True) if value is not None}


async def _run_hook(name: str, hook: Hook, device_id: str) -> int | None:
    """The hook's own count, or None (raised, timed out, or no valid count under *name*)."""
    try:
        task = asyncio.ensure_future(hook(device_id))
    except Exception as exc:  # noqa: BLE001 - a hook that fails to start is a failed hook; the type only
        _warn(f"hook {name}", exc)
        return None
    try:
        done, _running = await asyncio.wait((task,), timeout=HOOK_TIMEOUT_S)
    except asyncio.CancelledError:  # the run itself is cancelled (shutdown): its hooks end with it
        _leave(task)
        raise
    if not done:  # cancelled and left behind: a hook that suppresses its cancellation cannot hold the cut
        _leave(task)
        _warn(f"hook {name}", TimeoutError())
        return None
    if task.cancelled():  # the hook's own task ended cancelled (it awaited something cancelled): a failed hook
        _warn(f"hook {name}", asyncio.CancelledError())
        return None
    return _count(name, await _step(f"hook {name}", task))


def _count(name: str, result: object) -> int | None:
    """The valid count under *name* in a hook's *result*, or None. Reading the result runs the hook's own code (a
    ``Mapping``'s ``get``): a raise there is a failed hook too, never the run's end. Nothing here awaits, so a
    ``CancelledError`` raised here is the hook's own, not a cancellation of the run."""
    try:
        value = result.get(name) if isinstance(result, Mapping) else None
    except (Exception, asyncio.CancelledError) as exc:  # noqa: BLE001 - a failed hook; the type only
        _warn(f"hook {name}", exc)
        return None
    return min(value, MAX_COUNT) if type(value) is int and value >= 0 else None


def _leave(task: asyncio.Future[Mapping[str, int]]) -> None:
    """Cancel a hook task and never await it (its late raise is still retrieved)."""
    task.cancel()
    task.add_done_callback(_retrieved)


def _retrieved(task: asyncio.Future[Mapping[str, int]]) -> None:
    if not task.cancelled():
        task.exception()  # a late hook's raise is not an error nobody reads


def _warn(what: str, exc: BaseException) -> None:
    _LOG.warning("glasses revoke: step %s failed (%s); continuing", what, type(exc).__name__)


def _dropped(device_ids: Sequence[str]) -> None:
    """The shutdown's one WARNING line for the overlay writes that never persisted (none: no line)."""
    if device_ids:
        listed = ",".join(device_ids)
        _LOG.warning("glasses revoke: shutdown drops the overlay retry (deviceIds=%s); run revoke again", listed)


async def _step(what: str, work: Awaitable[object]) -> object:
    try:
        return await work
    except asyncio.CancelledError:
        raise
    except Exception as exc:  # noqa: BLE001 - every step is fail-safe; the type only, never the text
        _warn(what, exc)
        return None


def _safe(what: str, call: Callable[..., object], *args: object) -> None:
    try:
        call(*args)
    except Exception as exc:  # noqa: BLE001 - the cut goes on; the type only
        _warn(what, exc)
