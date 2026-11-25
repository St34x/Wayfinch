# SPDX-License-Identifier: Apache-2.0
"""The file store of attachments (ATT-4; spec ``attachments.md`` section 4): ``<state dir>/files/in`` (uploads of a
device, until a ``msg.in`` hands them to the agent) and ``<state dir>/files/out`` (files from the agent, until the
lane's devices fetched them). Directories 0700, files 0600, every file named only by its ``fileId`` (a ULID made
here); the shown name, MIME, kind, size, SHA-256, owner (the device for ``in``, the lane for ``out``) and times live in
the record ``<fileId>.json`` beside it, written with the registry's atomic write
(``registry_signer_file._replace_file``).

- ``ttl_hours``: ``sweep`` deletes the bytes of every file older than it; the record stays one more ``ttl_hours`` as a
  tombstone, so a download of an expired id answers ``410`` (not ``404``), then it goes too. Nothing outside
  ``files/in`` and ``files/out`` is ever deleted (only names of the ``fileId`` pattern).
- ``min_free_bytes``: ``free_ok(n)`` is False when writing *n* more bytes would leave less free space on the store's
  filesystem (``disk_free``, injectable for tests); 0 = no guard.
- ``take_inbound``: all or none: every id must be an upload of THIS device, not used and not expired; the files are
  then marked used and their paths handed over (the caller moves them into Hermes' cache).
- ``put_outbound``: the host path Hermes validated is opened without following a link (``O_NOFOLLOW``), must be a
  regular file of at most ``max_download_bytes`` and fit the free-space guard, and is copied in ``READ_SLICE`` slices.
No file is ever parsed here beyond its first bytes for the kind (the caller's ``is_image``).
"""

from __future__ import annotations

import contextlib
import hashlib
import json
import mimetypes
import os
import re
import stat
import time
import uuid
from collections.abc import Callable
from dataclasses import asdict, dataclass, replace
from pathlib import Path
from typing import BinaryIO

from .config_core import AttachmentsConfig
from .file_store_rules import OCTET_STREAM, clean_name, kind_of
from .registry_signer_file import _replace_file
from .server_session import _ulid

READ_SLICE = 64 * 1024  # bytes per read and write of a stored file (the most any buffer here holds)
IN_DIR = "in"
OUT_DIR = "out"
_DIR_MODE = 0o700
_FILE_MODE = 0o600
_ID_RE = re.compile(r"[0-9A-HJKMNP-TV-Z]{26}")  # the protocol's ULID
_HOUR_S = 3600


class StoreRefused(Exception):
    """A store operation refused; ``reason`` is the log and status code (``too_big``, ``disk_full``, ``bad_file``)."""

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class StoredFile:
    """The record of one stored file (never holds its bytes)."""

    file_id: str
    owner: str  # the device id (in) or the lane (out)
    name: str
    mime: str
    kind: str
    size: int
    sha256: str
    created: float  # epoch seconds of the store's clock
    upload_id: str = ""
    used: bool = False
    gone: bool = False  # the bytes were swept (a tombstone: a download answers 410)

    def to_json(self) -> str:
        return json.dumps(asdict(self), sort_keys=True) + "\n"

    @classmethod
    def from_json(cls, text: str) -> StoredFile:
        return cls(**json.loads(text))

    def expires_at(self, ttl_hours: int) -> float:
        return self.created + ttl_hours * _HOUR_S


def _disk_free(path: Path) -> int:
    st = os.statvfs(path)
    return st.f_bavail * st.f_frsize


def _private_dir(path: Path) -> Path:
    path.mkdir(mode=_DIR_MODE, parents=True, exist_ok=True)
    os.chmod(path, _DIR_MODE)
    return path


class FileStore:
    """``files/in`` and ``files/out`` under *state_dir*; *clock* gives epoch seconds, *free* a path's free bytes."""

    def __init__(
        self,
        state_dir: Path,
        settings: AttachmentsConfig,
        clock: Callable[[], float] = time.time,
        free: Callable[[Path], int] = _disk_free,
    ) -> None:
        self.settings = settings
        self.clock = clock
        self._free = free
        self._root = _private_dir(state_dir / "files")
        self._dirs = {IN_DIR: _private_dir(self._root / IN_DIR), OUT_DIR: _private_dir(self._root / OUT_DIR)}

    def part_path(self, file_id: str) -> Path:
        return self._dirs[IN_DIR] / f"{file_id}.part"

    def disk_free(self) -> int:
        return self._free(self._root)

    def free_ok(self, extra: int) -> bool:
        guard = self.settings.min_free_bytes
        return guard == 0 or self.disk_free() - extra >= guard

    def _expired(self, record: StoredFile) -> bool:
        return record.gone or self.clock() >= record.expires_at(self.settings.ttl_hours)

    def _record(self, where: str, file_id: str) -> StoredFile | None:
        if _ID_RE.fullmatch(file_id) is None:
            return None
        try:
            return StoredFile.from_json((self._dirs[where] / f"{file_id}.json").read_text(encoding="utf-8"))
        except (OSError, ValueError, TypeError):
            return None

    def _save(self, where: str, record: StoredFile) -> None:
        _replace_file(self._dirs[where], f"{record.file_id}.json", record.to_json())

    def _records(self, where: str) -> list[StoredFile]:
        names = sorted(p.stem for p in self._dirs[where].glob("*.json"))
        return [r for r in (self._record(where, n) for n in names) if r is not None]

    def by_upload(self, device_id: str, upload_id: str) -> StoredFile | None:
        """The earlier upload of *device_id* with this ``X-Upload-Id`` (a repeat stores nothing new)."""
        found = (r for r in self._records(IN_DIR) if r.owner == device_id and r.upload_id == upload_id)
        return next((r for r in found if not r.gone), None)

    def commit_upload(self, record: StoredFile) -> None:
        """The part file becomes ``in/<fileId>`` and its record is written."""
        self._save(IN_DIR, record)
        os.replace(self.part_path(record.file_id), self._dirs[IN_DIR] / record.file_id)

    def take_inbound(
        self, device_id: str, file_ids: list[str], cache_dir_of: Callable[[str], Path] | None = None
    ) -> list[tuple[StoredFile, Path]] | None:
        """All of *file_ids* as ``(record, path)``, marked used, or ``None`` when one is not a live upload of this
        device (another device's, unknown, expired, used): then nothing is marked. With *cache_dir_of* (Hermes'
        ``get_<kind>_cache_dir`` per kind) each file is moved there as ``<prefix>_<uuid12>_<name>`` (0600, Hermes'
        own naming) and the path returned is the new one."""
        records = [self._record(IN_DIR, file_id) for file_id in file_ids]
        if len(set(file_ids)) != len(file_ids):
            return None
        if any(r is None or r.owner != device_id or r.used or self._expired(r) for r in records):
            return None
        taken = [replace(r, used=True) for r in records if r is not None]
        for record in taken:
            self._save(IN_DIR, record)
        paths = [self._dirs[IN_DIR] / r.file_id for r in taken]
        if cache_dir_of is not None:
            paths = [_hand_over(path, r, cache_dir_of(r.kind)) for path, r in zip(paths, taken, strict=True)]
        return list(zip(taken, paths, strict=True))

    def outbound(self, file_id: str) -> tuple[StoredFile, Path | None] | None:
        """The record and path of a file from the agent; the path is ``None`` once it expired (``410``), the whole
        answer ``None`` when the id is unknown (``404``)."""
        record = self._record(OUT_DIR, file_id)
        if record is None:
            return None
        return record, None if self._expired(record) else self._dirs[OUT_DIR] / record.file_id

    def put_outbound(self, path: str, lane: str, name: str | None = None) -> StoredFile:
        """Copy the agent's file at *path* into ``out/`` for *lane*; ``StoreRefused`` and nothing kept otherwise."""
        shown = clean_name(name or os.path.basename(path)) or "file"
        try:
            fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_CLOEXEC | os.O_NONBLOCK)
        except OSError:
            raise StoreRefused("bad_file") from None
        try:
            st = os.fstat(fd)
            cap = self.settings.max_download_bytes
            if not stat.S_ISREG(st.st_mode):
                raise StoreRefused("bad_file")
            if cap and st.st_size > cap:
                raise StoreRefused("too_big")
            if not self.free_ok(st.st_size):
                raise StoreRefused("disk_full")
        except BaseException:
            os.close(fd)
            raise
        with os.fdopen(fd, "rb") as source:
            return self._copy_out(source, lane, shown)

    def _copy_out(self, source: BinaryIO, lane: str, name: str) -> StoredFile:
        file_id = _ulid()
        target = self._dirs[OUT_DIR] / file_id
        digest, size = hashlib.sha256(), 0
        try:
            fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, _FILE_MODE)
            with os.fdopen(fd, "wb") as out:
                while chunk := source.read(READ_SLICE):
                    digest.update(chunk)
                    size += len(chunk)
                    out.write(chunk)
            mime = mimetypes.guess_type(name)[0] or OCTET_STREAM
            kind = kind_of(mime.startswith("image/"), mime, None)
            record = StoredFile(file_id, lane, name, mime, kind, size, digest.hexdigest(), self.clock())
            self._save(OUT_DIR, record)
        except OSError:
            with contextlib.suppress(FileNotFoundError):
                os.unlink(target)
            raise StoreRefused("disk_full") from None
        return record

    def sweep(self) -> int:
        """Delete the bytes of every expired file (the record stays as a tombstone for one more ``ttl_hours``), then
        the old tombstones; the number of files whose bytes were deleted."""
        swept, ttl_s = 0, self.settings.ttl_hours * _HOUR_S
        for where, folder in self._dirs.items():
            for record in self._records(where):
                if self.clock() >= record.created + 2 * ttl_s:
                    _unlink(folder / f"{record.file_id}.json")
                if not record.gone and self._expired(record):
                    _unlink(folder / record.file_id)
                    self._save(where, replace(record, gone=True))
                    swept += 1
            for part in folder.glob("*.part"):
                if _ID_RE.fullmatch(part.stem) and self.clock() - part.stat().st_mtime >= ttl_s:
                    _unlink(part)
        return swept

    def purge_device(self, device_id: str) -> int:
        """Delete every upload of a revoked device (bytes and record); the number deleted."""
        purged = 0
        for record in self._records(IN_DIR):
            if record.owner == device_id:
                _unlink(self._dirs[IN_DIR] / record.file_id)
                _unlink(self._dirs[IN_DIR] / f"{record.file_id}.json")
                purged += 1
        return purged


def _unlink(path: Path) -> None:
    with contextlib.suppress(FileNotFoundError):
        os.unlink(path)


_CACHE_PREFIX = {"image": "img", "audio": "audio", "video": "video", "document": "doc"}  # Hermes' (base.py)


def _hand_over(path: Path, record: StoredFile, cache_dir: Path) -> Path:
    """Move *path* into Hermes' *cache_dir* (same filesystem: a rename; else a streamed copy), mode 0600; the target
    name is built from the clean name only and must resolve inside *cache_dir*."""
    target = cache_dir / f"{_CACHE_PREFIX[record.kind]}_{uuid.uuid4().hex[:12]}_{record.name}"
    if target.resolve().parent != cache_dir.resolve():
        raise StoreRefused("bad_file")
    try:
        os.replace(path, target)
    except OSError:  # another filesystem
        fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, _FILE_MODE)
        with open(path, "rb") as source, os.fdopen(fd, "wb") as out:
            while chunk := source.read(READ_SLICE):
                out.write(chunk)
        _unlink(path)
    os.chmod(target, _FILE_MODE)
    return target
