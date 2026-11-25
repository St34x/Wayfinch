# SPDX-License-Identifier: Apache-2.0
"""The frame loop's revocation check (T1.248; also the signer-file backstop of the live cut: a device the file newly
lists as revoked goes through ``revoke.Revoker.revoke_now``, T1.63a).

``RevokedIds.is_revoked`` is the ``is_revoked`` the adapter injects (``server_auth.revoked_now`` asks it at the
upgrade and before every frame is dispatched). It answers ``True`` for a device the deny overlay denies, one the outbox
has purged in this process, or one the signer's ``devices.json`` lists as revoked. The last set is taken from the
registry reader (``registry.list``, the T1.179 reader: never a second parser) and answers only for the version of the
file it was read from, keyed by the file's ``(st_mtime_ns, st_ctime_ns, st_size, st_ino)`` and its directory's
``(st_mode, st_uid, st_ctime_ns)`` (an ``lstat``): the signer replaces the file by an atomic rename (a new inode even
when the mtime does not move), and ``chmod`` / ``chown`` move the ctime. So any change of the directory's mode, owner
or ctime with the file untouched is a new version too and triggers one extra read; the key only asks for that read,
the reader decides: a directory that turned group- or other-writable, was handed to the plugin user, or no longer
lets the plugin user read or search it (the ``os.open`` of it fails closed) is refused (a bad-file episode, below:
sessions cut, one ``registry_bad`` alert), while any other change (an owner of root or of another uid, a narrower mode
that still lets the plugin user read and search it, an entry added or removed) reads fine and cuts nothing. Not in
the key: the directory's parents (the operator's job, see
``registry_signer_file``). The key is taken before the read, so a version renamed in during a read is read again.

Who reads: a ``stat`` per check (cheap, on the loop) and a stat poll every ``POLL_S`` (0.5 s) from ``bind()`` to
``close()``; either one starts the re-read of a changed file at once, so no frame or upgrade waits for the poll and an
idle open session of a signer-revoked device is cut within about a second. The read runs on this module's own single
worker thread (never the loop, the outbox worker or the loop's default executor, which the gateway shares), at most
one at a time, never one per frame, bounded by ``READ_TIMEOUT_S`` (2 s); a timed-out read that still hangs in the
worker makes every later attempt fail at once instead of queueing behind it.

While a re-read is in flight, a device not already known as revoked gets ``ReadPending`` carrying the read: the
caller waits for it (the frame or upgrade is held, not dropped) and asks again; when the file changed once more during
that read, the second ask meets the next read and the frame is dropped (an upgrade ``503``, a DEBUG line). A read that
fails or times out, or one of a file whose stat failed, keeps the last set but is never taken as the file's version:
until a read of the current version succeeds, such a device
gets ``RegistryUnread`` (fail closed: a frame is dropped, an upgrade answered ``503``), and the same version is read
again at most once per ``RETRY_S`` (1 s), a new version at once. One WARNING per failure episode, by type.

When a read finds a device newly revoked, the bound cut purges its outbox rows and closes its connection with ``4403``
(one INFO line with the device id when a session was closed); a cut that raises is logged by type and the other
devices are still cut. A poll step that raises is logged (one WARNING per episode, by type) and the poll goes on: only
``close()`` ends it. The adapter binds ``Revoker.backstop_close`` as the cut (T1.63a), so a device the signer's file
newly revokes goes through ``revoke_now``; a device revoked over the admin socket is cut by ``revoke_now`` itself.

A bad-file episode (T1.63c) starts with a failed read (or one of a file that cannot be stat'ed: missing, unreadable,
malformed, wrongly owned, loose mode; also a read that times out) and ends only with the next read that succeeds: while
an episode holds, the poll reads the file again (at most once per ``RETRY_S``) even when its stat is back at the
version read last, so a directory that turned unsafe meanwhile keeps the episode; failed reads of other versions
inside it do not start another. The
bound episode hook (``Revoker.registry_state``) is called once as an episode starts (every live session is cut
``1001``) and once as it ends, after the new set is in force.

The same good read also keeps the granted lanes of every listed device that is not revoked (``Device.lanes`` of the
reader, already expanded by ``registry_parse.granted_lanes``): ``granted`` answers them for the file's current version
(the admit-time check of ``server``), and with the live lanes refresh bound (``watch_lanes``, setting
``lanes_live_refresh``) each good read hands them to the bound cut, ``ConnectionTable.close_regranted``, after the
revocation cuts, so an open session whose lanes changed is closed ``4410`` within about a second and the phone
reconnects with a fresh ``welcome``. A failed read changes neither; a revoked or unlisted device is never in them.
"""

from __future__ import annotations

import asyncio
import concurrent.futures
import logging
import os
import time
from collections.abc import Callable, Coroutine, Iterable
from pathlib import Path
from typing import Any

from .connections import CLOSE_REVOKED as CLOSE_REVOKED  # one constant: the phone wipes on this code
from .outbound import DeviceView
from .server_auth import ReadPending as ReadPending

_LOG = logging.getLogger(__name__)
POLL_S = 0.5  # the stat poll's interval (bind() .. close())
READ_TIMEOUT_S = 2.0  # one registry read; longer is a failed read (fail closed)
RETRY_S = 1.0  # a failed read of an unchanged file is tried again no sooner than this
Key = tuple[int, ...] | None  # the file's mtime, ctime, size, inode + its dir's mode, uid, ctime; None: no stat
Close = Callable[[str, int], Coroutine[Any, Any, bool]]  # ``ConnectionTable.close_device``
Granted = dict[str, frozenset[str]]  # device id -> its granted lanes, for every listed device that is not revoked
Regrant = Callable[[Granted], Coroutine[Any, Any, int]]  # ``ConnectionTable.close_regranted``
_UNREAD = (-1,) * 7  # before the first read: every stat differs from it


class RegistryUnread(Exception):
    """The registry's current version could not be read: the check refuses until a read of it succeeds."""


def _key(path: Path) -> Key:
    try:
        st = os.stat(path, follow_symlinks=False)
        sd = os.lstat(path.parent)  # a dir mode/owner/ctime change alone is a new version; the reader decides (SEC F5)
    except OSError:
        return None
    return st.st_mtime_ns, st.st_ctime_ns, st.st_size, st.st_ino, sd.st_mode, sd.st_uid, sd.st_ctime_ns


def _split(devices: Iterable[DeviceView]) -> tuple[set[str], Granted]:
    """The revoked ids of one read, and the granted lanes of every other device it lists."""
    listed = list(devices)
    revoked = {d.device_id for d in listed if d.revoked_at is not None}
    return revoked, {d.device_id: frozenset(d.lanes) for d in listed if d.device_id not in revoked}


class RevokedIds:
    """The stat-keyed revoked-id set over *path* read by *read*, plus the in-memory checks *also* (see the module)."""

    def __init__(self, path: Path, read: Callable[[], Iterable[DeviceView]], *also: Callable[[str], bool]) -> None:
        self._path, self._read, self._also = path, read, also
        self._ids: frozenset[str] = frozenset()
        self._granted: Granted = {}  # of the version ``_seen`` (see ``granted``)
        self._regrant: Regrant | None = None  # the live lanes refresh (``watch_lanes``); None: off
        self._seen: Key = _UNREAD  # the version ``_ids`` was read from
        self._failed: tuple[Key, float] | None = None  # the version whose last read failed, and when
        self._pending: asyncio.Task[None] | None = None
        self._pool = concurrent.futures.ThreadPoolExecutor(max_workers=1, thread_name_prefix="glasses-revoked-ids")
        self._busy: concurrent.futures.Future[tuple[set[str], Granted]] | None = None  # the worker's read (may run on)
        self._cuts: set[asyncio.Task[None]] = set()  # held until they end (the loop keeps weak references only)
        self._poll: asyncio.Task[None] | None = None
        self._close: Close | None = None
        self._purge: Callable[[str], object] | None = None
        self._episode: Callable[[bool], object] | None = None
        self._bad = False  # the bound episode hook was told a bad-file episode started and not yet that it ended

    def bind(
        self, close: Close, purge: Callable[[str], object], episode: Callable[[bool], object] | None = None
    ) -> None:
        """The cut for a device a read finds newly revoked (*purge*, sync, then *close* ``4403``) and the bad-file
        *episode* hook (``True`` once as an episode starts, ``False`` once as it ends; told at once of an episode the
        load started); starts the poll."""
        self._close, self._purge, self._episode = close, purge, episode
        self._state(self._failed is not None)
        if self._poll is None:
            self._poll = asyncio.get_running_loop().create_task(self._polling(), name="glasses-revoked-ids-poll")

    def watch_lanes(self, regrant: Regrant) -> None:
        """Turn the live lanes refresh on (setting ``lanes_live_refresh``): after each good read, once its revocation
        cuts are started, *regrant* (``ConnectionTable.close_regranted``) gets the read's granted lanes."""
        self._regrant = regrant

    def granted(self, device_id: str) -> frozenset[str] | None:
        """The lanes the last good read grants *device_id*, only while that read is of the file's current version and
        no read is pending or failed; None otherwise, and for a device it does not list or lists as revoked."""
        if self._pending is not None or self._failed is not None or _key(self._path) != self._seen:
            return None
        return self._granted.get(device_id)

    def close(self) -> None:
        """Stop the poll, a read in flight and the cuts; shut the worker down (not joined). Never raises."""
        for task in (self._poll, self._pending, *self._cuts):
            if task is not None:
                task.cancel()
        self._pool.shutdown(wait=False, cancel_futures=True)

    def is_revoked(self, device_id: str) -> bool:
        """``True`` revoked, ``False`` active; ``ReadPending`` in a re-read, ``RegistryUnread`` after a failed one."""
        if device_id in self._ids or any(check(device_id) is True for check in self._also):
            return True
        key = _key(self._path)
        if key == self._seen:
            return False
        self._refresh(key)
        if self._pending is not None:
            raise ReadPending(self._pending)
        raise RegistryUnread("glasses: the device registry changed and could not be read; refusing")

    async def load(self) -> None:
        """Read the file now (``connect()``, before the server serves): the first check then needs no re-read."""
        await self._reload(_key(self._path))

    def _refresh(self, key: Key) -> None:
        """Start the read of version *key*, unless a read is in flight or one of *key* failed under ``RETRY_S`` ago."""
        failed = self._failed
        if self._pending is not None or (failed is not None and failed[0] == key and _since(failed[1]) < RETRY_S):
            return
        self._pending = asyncio.get_running_loop().create_task(self._reload(key), name="glasses-revoked-ids")

    async def _polling(self) -> None:
        failing = False  # one WARNING per episode of failing poll steps; the poll never ends but by close()
        while True:
            await asyncio.sleep(POLL_S)
            try:
                await self._poll_step()
            except Exception as exc:  # noqa: BLE001 - an idle revoked session must still be cut later; type only
                if not failing:
                    _LOG.warning("glasses revoked ids: poll step failed (%s); polling on", type(exc).__name__)
                failing = True
            else:
                failing = False

    async def _poll_step(self) -> None:
        key = _key(self._path)
        if key != self._seen or self._failed is not None:  # an episode ends only on a read that succeeds
            self._refresh(key)
        if self._pending is not None:
            await asyncio.wait((self._pending,))

    async def _read_set(self) -> tuple[set[str], Granted]:
        if self._busy is not None and not self._busy.done():
            raise TimeoutError  # the last read still hangs in the worker: never queue another one behind it
        self._busy = busy = self._pool.submit(lambda: _split(self._read()))
        return await asyncio.wait_for(asyncio.wrap_future(busy), READ_TIMEOUT_S)

    async def _reload(self, key: Key) -> None:
        try:
            found, granted = await self._read_set()
            if key is None:  # the file could not be stat'ed: a read without a version is never taken as read
                raise RegistryUnread("glasses: the device registry could not be stat'ed")
        except asyncio.CancelledError:
            self._pending = None  # nothing recorded: the next check reads again
            raise
        except Exception as exc:  # noqa: BLE001 - keep the last set, never take this version as read; type only
            if self._failed is None:
                _LOG.warning("glasses revoked ids: registry read failed (%s); refusing", type(exc).__name__)
            self._failed, self._pending = (key, time.monotonic()), None
            self._state(True)
            return
        self._seen, self._failed, self._pending, fresh = key, None, None, found - self._ids
        self._ids = self._ids | found  # a revocation is never undone (a re-enrolled phone gets a new id)
        self._granted = {device_id: lanes for device_id, lanes in granted.items() if device_id not in self._ids}
        for device_id in sorted(fresh):
            try:
                self._cut(device_id)
            except Exception as exc:  # noqa: BLE001 - the next device is still cut; this one stays revoked
                _LOG.warning("glasses revoked ids: cutting a revoked device failed (%s)", type(exc).__name__)
        if self._regrant is not None:  # after the revocation cuts: a device revoked in this read is not in the map
            self._spawn(self._regranted(self._regrant, dict(self._granted)))
        self._state(False)  # after the new ids are in the set: no lifted session meets the old set

    def _state(self, bad: bool) -> None:
        """Tell the bound episode hook of a change of state only (one call per bad-file episode each way)."""
        if bad == self._bad or self._episode is None:
            return
        self._bad = bad
        try:
            self._episode(bad)
        except Exception as exc:  # noqa: BLE001 - the checks still refuse while the file is bad; type only
            _LOG.warning("glasses revoked ids: the bad-file hook failed (%s)", type(exc).__name__)

    def _cut(self, device_id: str) -> None:
        if self._purge is None:
            return  # not serving yet (the load at start): no connection to close
        self._purge(device_id)
        self._spawn(self._closed(device_id))

    def _spawn(self, cut: Coroutine[Any, Any, None]) -> None:
        """Run *cut* as a task held until it ends (the loop keeps weak references only; ``close`` cancels it)."""
        task = asyncio.get_running_loop().create_task(cut)
        self._cuts.add(task)
        task.add_done_callback(self._cuts.discard)

    async def _regranted(self, regrant: Regrant, granted: Granted) -> None:
        try:
            await regrant(granted)
        except Exception as exc:  # noqa: BLE001 - those sessions stay until a later good read; type only
            _LOG.warning("glasses revoked ids: the lanes refresh failed (%s)", type(exc).__name__)

    async def _closed(self, device_id: str) -> None:
        try:
            if self._close is not None and await self._close(device_id, CLOSE_REVOKED) is True:
                _LOG.info("glasses revoked ids: open session of a revoked device closed 4403 (deviceId=%s)", device_id)
        except Exception as exc:  # noqa: BLE001 - the device stays revoked for every later check; type only
            _LOG.warning("glasses revoked ids: closing a revoked device failed (%s)", type(exc).__name__)


def _since(at: float) -> float:
    return time.monotonic() - at
