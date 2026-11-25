# SPDX-License-Identifier: Apache-2.0
"""The adapter's side of attachments (ATT-4; spec ``attachments.md`` section 4): the store wired into the running
plugin, a ``msg.in``'s files handed to Hermes, and ONE ``send_file`` behind Hermes' four file methods.

- ``register`` (from ``adapter._start_edge``): one ``FileStore`` under the state dir with the ``attachments``
  settings, swept once at the start (and on each upload, ``files_routes``; no timer), the revocation hook
  ``files_purged`` (the device's running transfers stop at their next slice, its uploads in ``files/in`` are
  deleted), Hermes' magic-byte image check, and the server's deps that route ``/files/``.
- ``take_inbound`` (from the router's ``_deliver``, the one delivery path): the ``attachments`` of the ``msg.in``
  that completes the text are taken from the store (all of THIS device, unused, not expired) and moved into the
  launch home's Hermes cache of their kind (``get_<kind>_cache_dir``); the answer is the ``MessageEvent`` fields
  (``file_store_rules.attachments_event``). Any id refused: ``error`` ``attachment_unknown`` with ``corr`` and
  nothing is delivered.
- ``send_file``: Hermes' ``send_document`` / ``send_image_file`` / ``send_video`` / ``send_voice`` (``_Sends``,
  set on the adapter class) all end here: the host path is copied into ``files/out`` (``FileStore.put_outbound``), then
  ONE ``msg.out`` ``answer`` with ``file{...}`` goes through the adapter's ``send`` (the outbox, every device of the
  lane; a device whose ``hello.protocol`` is below 4 gets it without ``file``, ``lane_agents.drops_file``); its text
  is the caption or ``attachments.file_line``. A refusal (off, too big, not a regular file, disk)
  sends ``attachments.failed_text`` as a ``msg.out`` ``notice`` and returns ``success=False``. ``send_image`` is not
  overridden: an ``http(s)`` URL keeps the base behaviour (the URL as text, never fetched).
Hermes is imported by name at call time (``gateway.platforms.base``), as the adapter's unit tests use stand-ins.
"""

from __future__ import annotations

import asyncio
import contextvars
import dataclasses
import importlib
import logging
import os
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field
from functools import partial
from pathlib import Path
from typing import TYPE_CHECKING, Any, cast

from . import outbound
from .file_store import FileStore, StoredFile, StoreRefused
from .file_store_rules import attachments_event, clean_name
from .files_routes import Transfers, _stamp
from .inbound import Refusal, TextIn

if TYPE_CHECKING:
    from .adapter import GlassesAdapter
    from .revoke import Revoker
    from .server import ServerDeps

_LOG = logging.getLogger(__name__)
_UNKNOWN = Refusal("attachment_unknown", "attachment unknown")  # the protocol fixture's code and message
_HOOK = "files_purged"  # the revoker's count name of the hook
_OFF = "off"
# The extra msg.out body fields (``file`` or ``notice``) of the one send() a send_file call makes; read by the router's
# ``answer`` for the last part. A context variable: set and reset inside that task, so no other send sees it.
_BODY: contextvars.ContextVar[Mapping[str, object] | None] = contextvars.ContextVar("glasses_file_body", default=None)
_NOTICE = {"kind": "notice", "notice": {"kind": "system"}}


def _hermes_base() -> Any:
    return importlib.import_module("gateway.platforms.base")


def _cache_dir(kind: str) -> Path:
    """Hermes' cache dir of *kind* (``get_image_cache_dir`` ...; resolved fresh per call, 0700, by Hermes)."""
    return Path(getattr(_hermes_base(), f"get_{kind}_cache_dir")())


@dataclass
class _Files:
    """The running store of one ``connect()``, its transfers and Hermes' cache dirs."""

    store: FileStore
    transfers: Transfers = field(default_factory=Transfers)
    cache_dir_of: Callable[[str], Path] = _cache_dir


async def _revoked(files: _Files, device_id: str) -> Mapping[str, int]:
    files.transfers.stop_device(device_id)
    purged = await asyncio.to_thread(files.store.purge_device, device_id)
    return {_HOOK: purged}


async def register(deps: ServerDeps, state: Path, revoker: Revoker, adapter: GlassesAdapter) -> ServerDeps:
    """The store of this start on the server's *deps*, the revoker and the adapter's router; swept once now."""
    files = _Files(FileStore(state, adapter.settings.attachments))
    swept = await asyncio.to_thread(files.store.sweep)
    _LOG.info("attachments: store ready, %d expired files swept", swept)
    revoker.on_revoke(_HOOK, partial(_revoked, files))
    adapter.router.files = files
    is_image = getattr(_hermes_base(), "_looks_like_image", None)  # None: the server's fail-closed fallback
    return dataclasses.replace(deps, file_store=files.store, is_image=is_image, file_transfers=files.transfers)


async def take_inbound(
    files: _Files | None, file_ids: list[str] | None, text: TextIn, refuse: Callable[[str, Refusal, str], None]
) -> dict[str, object] | None:
    """The ``MessageEvent`` fields of *text*'s files (``{}`` without files), or ``None`` after the
    ``attachment_unknown`` refusal (*refuse*: the router's error frame) when any id is not a live upload of this
    device."""
    if not file_ids:
        return {}
    taken = None
    if files is not None and files.store.settings.enabled:
        try:
            take = files.store.take_inbound
            taken = await asyncio.to_thread(take, text.user_id, file_ids, files.cache_dir_of)
        except (OSError, StoreRefused) as exc:  # the move into Hermes' cache failed: refused, by type only
            _LOG.warning("attachment hand-over failed (%s) device=%s", type(exc).__name__, text.user_id)
    if taken is None:
        _LOG.info("attachment refused reason=%s device=%s count=%d", _UNKNOWN.code, text.user_id, len(file_ids))
        refuse(text.user_id, _UNKNOWN, text.message_id)
        return None
    for record, _path in taken:
        _LOG.info("attachment handed over fileId=%s size=%d kind=%s", record.file_id, record.size, record.kind)
    return attachments_event([(record.kind, record.mime, str(path)) for record, path in taken])


def _file_field(record: StoredFile, ttl_hours: int) -> dict[str, object]:
    expires = _stamp(record.expires_at(ttl_hours))
    fields = {"fileId": record.file_id, "name": record.name, "size": record.size, "mime": record.mime}
    return {"file": {**fields, "kind": record.kind, "expiresAt": expires}}


async def _send_with(
    adapter: GlassesAdapter, chat_id: str, reply: tuple[str, str | None], extra: Mapping[str, object]
) -> Any:
    """The adapter's own ``send()`` (outbox, every device of the lane) with *extra* in the last part's body."""
    token = _BODY.set(extra)  # this task only: Hermes' other sends never see it
    try:
        return await adapter.send(chat_id, *reply)  # (text, reply_to)
    finally:
        _BODY.reset(token)


async def send_file(  # noqa: PLR0913, PLR0917 - Hermes' file-method arguments, passed through
    adapter: GlassesAdapter,
    chat_id: str,
    path: str,
    caption: str | None = None,
    name: str | None = None,
    reply_to: str | None = None,
) -> Any:
    """Copy the agent's file at *path* into ``files/out`` and send its ``msg.out`` to the lane (module docstring)."""
    settings, files = adapter.settings.attachments, adapter.router.files
    lane = outbound.lane_of_chat(chat_id, adapter.settings)
    shown = clean_name(name or os.path.basename(path)) or "file"
    try:
        if lane is None or files is None or not settings.enabled:  # a bad chat, not connected, or attachments off
            raise StoreRefused(_OFF if not settings.enabled else "not_connected")
        record = await asyncio.to_thread(files.store.put_outbound, path, lane, shown)
    except StoreRefused as exc:
        _LOG.info("attachment not sent reason=%s", exc.reason)
        await _send_with(adapter, chat_id, (settings.failed_text.replace("{name}", shown), reply_to), _NOTICE)
        return _hermes_base().SendResult(success=False, error=f"glasses: file not sent ({exc.reason})")
    _LOG.info("attachment sent fileId=%s size=%d kind=%s", record.file_id, record.size, record.kind)
    text = caption or settings.file_line.replace("{name}", record.name)
    return await _send_with(adapter, chat_id, (text, reply_to), _file_field(record, settings.ttl_hours))


class _Sends:
    """Hermes' four file methods of the adapter, each one call of ``send_file`` (set on ``GlassesAdapter``)."""

    async def send_document(  # noqa: PLR0913, PLR0917 - Hermes' signature (base.py send_document)
        self,
        chat_id: str,
        file_path: str,
        caption: str | None = None,
        file_name: str | None = None,
        reply_to: str | None = None,
        metadata: Mapping[str, object] | None = None,
        **_kwargs: object,
    ) -> Any:
        return await send_file(cast("GlassesAdapter", self), chat_id, file_path, caption, file_name, reply_to)

    async def send_image_file(  # noqa: PLR0913, PLR0917 - Hermes' signature (base.py send_image_file)
        self,
        chat_id: str,
        image_path: str,
        caption: str | None = None,
        reply_to: str | None = None,
        metadata: Mapping[str, object] | None = None,
        **_kwargs: object,
    ) -> Any:
        return await send_file(cast("GlassesAdapter", self), chat_id, image_path, caption, None, reply_to)

    async def send_video(  # noqa: PLR0913, PLR0917 - Hermes' signature (base.py send_video)
        self,
        chat_id: str,
        video_path: str,
        caption: str | None = None,
        reply_to: str | None = None,
        metadata: Mapping[str, object] | None = None,
        **_kwargs: object,
    ) -> Any:
        return await send_file(cast("GlassesAdapter", self), chat_id, video_path, caption, None, reply_to)

    async def send_voice(  # noqa: PLR0913, PLR0917 - Hermes' signature (base.py send_voice)
        self,
        chat_id: str,
        audio_path: str,
        caption: str | None = None,
        reply_to: str | None = None,
        metadata: Mapping[str, object] | None = None,
        **_kwargs: object,
    ) -> Any:
        return await send_file(cast("GlassesAdapter", self), chat_id, audio_path, caption, None, reply_to)
