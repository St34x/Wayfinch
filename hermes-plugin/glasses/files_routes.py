# SPDX-License-Identifier: Apache-2.0
"""HTTP ``/files/`` (ATT-4; spec ``attachments.md`` section 4, ``protocol/README.md`` "HTTP `/files/`"): ``POST
/files/`` stores an upload of the device, ``GET /files/<fileId>`` serves a file from the agent to a device of its lane.
Both routes sit on the ONE router of ``server.build_app`` and take the ``/ws`` checks in its order, reused, not copied:
the peer check (refused: ``404`` for every method), ``attachments.enabled`` (off: ``404``), the method (``405``), the
verified client certificate (``401``), then ``server_auth.authenticate`` (``503`` / ``401`` / ``403``) before any body
byte is read.

Upload: ``X-Upload-Id`` (a ULID; a repeat after a success answers the same ``201`` and stores nothing),
``X-File-Name`` (percent-encoded UTF-8, sanitised by ``file_store_rules.clean_name``), ``Content-Type`` (the phone's
MIME, shown only). ``Content-Length`` over ``max_upload_bytes`` is ``413`` and a declared size the free-space guard
refuses is ``507``, both before a byte is read; the body is read from ``request.content`` in ``READ_SLICE`` slices into
``in/<fileId>.part`` (0600; never ``read()``, ``post()`` or ``json()``), each slice checked against the cap, the free
space and a revocation of the device (``Transfers.stop_device``); any stop deletes the part file and ends the
connection. A body that ends early (a short ``Content-Length`` body, a chunked body with no last chunk, a reset: the
edge's cut of a chunked body past its body cap, a stream that ends clean with fewer bytes than ``Content-Length``) is
``400`` ``cut_short``, a failed upload: the part file is deleted and nothing is stored. Download: an id of another
lane and an unknown id are the same ``404``; an expired one ``410``; the body is
streamed in slices with ``Content-Disposition: attachment`` and ``X-Content-Type-Options: nosniff``.
Log lines carry ids, sizes, kinds, lanes, devices and reason codes only, never a name, a MIME of the phone, a token or
a path.
"""

from __future__ import annotations

import asyncio
import contextlib
import hashlib
import logging
import mimetypes
import os
import re
import time
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from datetime import UTC, datetime
from typing import BinaryIO
from urllib.parse import unquote

from aiohttp import web
from aiohttp.http_exceptions import PayloadEncodingError

from .file_store import READ_SLICE, FileStore, StoredFile
from .file_store_rules import agent_mime, clean_name, kind_of
from .registry import Device
from .server_auth import AuthDeps, authenticate, unauthorized
from .server_session import _ulid

FILES_PATH = "/files/"
_LOG = logging.getLogger(__name__)
_ID_RE = re.compile(r"[0-9A-HJKMNP-TV-Z]{26}")
_HEAD = 16  # first bytes handed to the image check (every magic of Hermes' _looks_like_image fits)
_LAST_TIME = "9999-12-31T23:59:59Z"


@dataclass(eq=False)  # identity hash: one ticket per transfer
class _Ticket:
    device_id: str
    stopped: bool = False


@dataclass
class Transfers:
    """The running uploads and downloads per device; ``stop_device`` (the revocation hook) stops each one at its next
    slice."""

    _running: set[_Ticket] = field(default_factory=set)

    @contextlib.contextmanager
    def register(self, device_id: str) -> Iterator[_Ticket]:
        ticket = _Ticket(device_id)
        self._running.add(ticket)
        try:
            yield ticket
        finally:
            self._running.discard(ticket)

    def stop_device(self, device_id: str) -> int:
        hits = [t for t in self._running if t.device_id == device_id]
        for ticket in hits:
            ticket.stopped = True
        return len(hits)


@dataclass(frozen=True)
class FilesDeps:
    """What ``add_files_routes`` needs: the store, the auth of the app, the ``/ws`` peer and certificate checks of
    ``server`` and Hermes' magic-byte image check (``gateway.platforms.base._looks_like_image``)."""

    store: FileStore
    auth: AuthDeps
    peer_ok: Callable[[web.BaseRequest], bool]
    fingerprint: Callable[[web.BaseRequest], str | None]
    is_image: Callable[[bytes], bool]
    transfers: Transfers = field(default_factory=Transfers)


def _stamp(epoch: float) -> str:
    try:
        return datetime.fromtimestamp(epoch, UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
    except (OverflowError, OSError, ValueError):  # a ttl_hours past year 9999
        return _LAST_TIME


def _refused(status: type[web.HTTPException], reason: str, close: bool = False) -> web.HTTPException:
    _LOG.info("attachment refused reason=%s", reason)
    if status is web.HTTPRequestEntityTooLarge:  # its constructor wants the sizes; the body stays the reason code
        refusal: web.HTTPException = web.HTTPRequestEntityTooLarge(0, 0, text=reason)
    else:
        refusal = status(text=reason)
    if close:
        refusal.force_close()
    return refusal


async def _device(request: web.Request, deps: FilesDeps, method: str) -> Device:
    if not deps.peer_ok(request) or not deps.store.settings.enabled:
        raise web.HTTPNotFound
    if request.method != method:
        raise web.HTTPMethodNotAllowed(request.method, [method])
    fingerprint = deps.fingerprint(request)
    if fingerprint is None:
        raise unauthorized()
    return await authenticate(request, deps.auth, fingerprint)


def _answer(store: FileStore, record: StoredFile) -> web.Response:
    expires = _stamp(record.expires_at(store.settings.ttl_hours))
    body = {"fileId": record.file_id, "size": record.size, "sha256": record.sha256, "kind": record.kind}
    return web.json_response({**body, "mime": record.mime, "expiresAt": expires}, status=201)


def _headers(request: web.Request) -> tuple[str, str, str]:
    """``(upload id, clean name, phone MIME)``; ``400`` for a missing or malformed header."""
    upload_id = request.headers.get("X-Upload-Id", "")
    try:
        name = clean_name(unquote(request.headers.get("X-File-Name", ""), errors="strict"))
    except UnicodeDecodeError:
        name = None
    if _ID_RE.fullmatch(upload_id) is None or name is None:
        raise _refused(web.HTTPBadRequest, "bad_header")
    return upload_id, name, request.headers.get("Content-Type", "")


def _precheck(store: FileStore, declared: int | None) -> None:
    cap = store.settings.max_upload_bytes
    if declared is not None and cap and declared > cap:
        raise _refused(web.HTTPRequestEntityTooLarge, "too_big", close=True)
    if not store.free_ok(declared or 0):
        raise _refused(web.HTTPInsufficientStorage, "disk_full", close=True)


async def _pace(started: float, size: int, rate: int) -> None:
    """``upload_bytes_per_s``: sleep until *size* bytes are within the rate (0 = off)."""
    if rate:
        ahead = size / rate - (time.monotonic() - started)
        if ahead > 0:
            await asyncio.sleep(ahead)


async def _slice(request: web.Request) -> bytes:
    """The next slice of the body; ``b""`` only at its proper end. A body that ends early (a ``Content-Length`` body
    stopped short, a chunked body with no last chunk, a reset: the edge cuts a chunked upload past its body cap this
    way) is the refusal ``cut_short``: a failed upload, never a stored one."""
    try:
        return await request.content.read(READ_SLICE)
    except (ConnectionError, PayloadEncodingError):
        raise _refused(web.HTTPBadRequest, "cut_short", close=True) from None


async def _receive(request: web.Request, deps: FilesDeps, part: BinaryIO, ticket: _Ticket) -> tuple[int, str, bytes]:
    """Stream the body into *part*; ``(size, sha256, head)``; raises the refusal of a stop. A stream that ends clean
    with fewer bytes than its ``Content-Length`` (whatever the layer below did at the cut) is ``cut_short`` too."""
    store, digest, size, head = deps.store, hashlib.sha256(), 0, b""
    cap, started = store.settings.max_upload_bytes, time.monotonic()
    while chunk := await _slice(request):
        size += len(chunk)
        if ticket.stopped:
            raise _refused(web.HTTPForbidden, "device_revoked", close=True)
        if cap and size > cap:
            raise _refused(web.HTTPRequestEntityTooLarge, "too_big", close=True)
        if not store.free_ok(len(chunk)):
            raise _refused(web.HTTPInsufficientStorage, "disk_full", close=True)
        digest.update(chunk)
        head = head if len(head) >= _HEAD else (head + chunk)[:_HEAD]
        part.write(chunk)
        await _pace(started, size, store.settings.upload_bytes_per_s)
    if request.content_length is not None and size != request.content_length:  # the length the phone declared
        raise _refused(web.HTTPBadRequest, "cut_short", close=True)
    return size, digest.hexdigest(), head


async def _upload(request: web.Request) -> web.StreamResponse:
    deps = request.app[_FILES]
    device = await _device(request, deps, "POST")
    upload_id, name, phone_mime = _headers(request)
    store = deps.store
    await asyncio.to_thread(store.sweep)  # on each upload (and once at the start): no timer of its own
    earlier = store.by_upload(device.device_id, upload_id)
    if earlier is not None:
        return _answer(store, earlier)
    _precheck(store, request.content_length)
    file_id = _ulid()
    part_path = store.part_path(file_id)
    try:
        with deps.transfers.register(device.device_id) as ticket:
            fd = os.open(part_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600)
            with os.fdopen(fd, "wb") as part:
                size, sha, head = await _receive(request, deps, part, ticket)
        kind = kind_of(deps.is_image(head), phone_mime, mimetypes.guess_type(name)[0])
        record = StoredFile(
            file_id,
            device.device_id,
            name,
            agent_mime(kind, phone_mime, head),
            kind,
            size,
            sha,
            store.clock(),
            upload_id,
        )
        store.commit_upload(record)
    finally:
        with contextlib.suppress(FileNotFoundError):
            os.unlink(part_path)  # only left over when the upload stopped
    _LOG.info("attachment stored fileId=%s size=%d kind=%s device=%s", file_id, size, kind, device.device_id)
    return _answer(store, record)


async def _download(request: web.Request) -> web.StreamResponse:
    deps = request.app[_FILES]
    device = await _device(request, deps, "GET")
    found = deps.store.outbound(request.match_info["file_id"])
    if found is None or found[0].owner not in device.lanes:
        raise _refused(web.HTTPNotFound, "unknown")  # another lane's id is not confirmed
    record, path = found
    if path is None:
        raise _refused(web.HTTPGone, "expired")
    response = web.StreamResponse(
        headers={
            "Content-Type": "application/octet-stream",
            "Content-Disposition": "attachment",
            "X-Content-Type-Options": "nosniff",
        }
    )
    response.content_length = record.size
    with deps.transfers.register(device.device_id) as ticket:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_CLOEXEC)
        with os.fdopen(fd, "rb") as source:
            await response.prepare(request)
            if not await _stream(request, response, source, ticket):
                return response
    await response.write_eof()
    _LOG.info("attachment downloaded fileId=%s lane=%s device=%s", record.file_id, record.owner, device.device_id)
    return response


async def _stream(request: web.Request, response: web.StreamResponse, source: BinaryIO, ticket: _Ticket) -> bool:
    """Write *source* in slices; ``False`` (the connection ended) when the device was revoked meanwhile."""
    while chunk := source.read(READ_SLICE):
        if ticket.stopped:
            _LOG.info("attachment refused reason=device_revoked")
            response.force_close()
            if request.transport is not None:
                request.transport.close()
            return False
        await response.write(chunk)
    return True


_FILES = web.AppKey("files", FilesDeps)


def add_files_routes(app: web.Application, deps: FilesDeps) -> None:
    """``/files/`` (upload) and ``/files/{file_id}`` (download), every method, on the app's one router."""
    app[_FILES] = deps
    app.router.add_route("*", FILES_PATH, _upload)
    app.router.add_route("*", FILES_PATH + "{file_id}", _download)
