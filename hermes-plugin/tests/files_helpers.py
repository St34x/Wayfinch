# SPDX-License-Identifier: Apache-2.0
"""Shared helpers of the ``/files/`` tests: a store on tmp dirs with a fake clock and a fake free-space probe, the
server app with the store routed, and the upload headers of a device."""

from __future__ import annotations

import hashlib
import os
from collections.abc import AsyncIterator
from dataclasses import dataclass, replace
from pathlib import Path
from typing import Any

from aiohttp import web
from server_auth_helpers import creds
from server_helpers import Wiring

from glasses.config_core import AttachmentsConfig
from glasses.file_store import FileStore
from glasses.files_routes import Transfers
from glasses.server import build_app

png_bytes = b"\x89PNG\r\n\x1a\n" + b"\x00" * 56
zip_bytes = b"PK\x03\x04" + b"\x00" * 60


@dataclass
class FakeClock:
    now: float = 1_800_000_000.0

    def __call__(self) -> float:
        return self.now


@dataclass
class FakeFree:
    """Free bytes of the store's filesystem; ``calls`` counts the probes."""

    free: int = 1 << 50
    calls: int = 0

    def __call__(self, _path: Path) -> int:
        self.calls += 1
        return self.free


def make_store(
    tmp_path: Path, clock: FakeClock | None = None, free: FakeFree | None = None, **settings: Any
) -> FileStore:
    config = replace(AttachmentsConfig(), **settings)
    return FileStore(tmp_path / "state", config, clock or FakeClock(), free or FakeFree())


def make_app(w: Wiring, store: FileStore, transfers: Transfers | None = None, **changes: Any) -> web.Application:
    def _is_image(head: bytes) -> bool:  # Hermes' rule (PNG/JPEG/GIF/BMP/WEBP magic), the PNG case is enough here
        return head.startswith(b"\x89PNG")

    return build_app(w.deps(file_store=store, is_image=_is_image, file_transfers=transfers or Transfers(), **changes))


def upload_headers(token: str, name: str = "report.pdf", mime: str = "application/pdf", **extra: str) -> dict[str, str]:
    upload_id = extra.pop("upload_id", None) or _ulid_like()
    return {**creds(token), "X-File-Name": name, "Content-Type": mime, "X-Upload-Id": upload_id, **extra}


def _ulid_like() -> str:
    alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    return "".join(alphabet[b % 32] for b in os.urandom(26))


async def body_chunks(data: bytes, size: int = 65_536) -> AsyncIterator[bytes]:
    """*data* as a chunked body (no ``Content-Length``)."""
    for start in range(0, len(data), size):
        yield data[start : start + size]


def sha_of(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _store_files(store: FileStore, where: str = "in") -> list[str]:
    return sorted(p.name for p in (store.part_path("X").parent.parent / where).iterdir())
