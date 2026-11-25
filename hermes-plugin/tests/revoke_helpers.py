# SPDX-License-Identifier: Apache-2.0
"""Shared helpers of the revocation tests (T1.63a): a served app whose ``is_revoked`` is a ``Revoker`` bound to the
app's connection table, a connected fake device, and a reader of every frame type up to the close; and the signer-file
rig of the bad-file cut (T1.63c): a scratch signer dir read by the real read-only reader, wired as the adapter wires it.
"""

from __future__ import annotations

import json
import os
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import aiohttp
from aiohttp import WSMsgType, web
from server_auth_helpers import EDGE_CERT, always, creds, new_fingerprints, upgrade_headers
from server_helpers import HELLO, SCHEMA, Wiring, serving, wiring
from signer_registry_helpers import SIGNER_UID, make_public_dir

from glasses.registry import Device, Registry
from glasses.registry_parse import FILE_NAME
from glasses.registry_signer_file import DenyOverlay, SignerFileRegistry
from glasses.revoke import Revoker
from glasses.revoked_ids import RevokedIds
from glasses.server import CONNECTIONS, ServerDeps, build_app


@dataclass
class Rig:
    """A wiring, its revoker and the spies: ``denied`` the overlay writes, ``audits`` the audit entries."""

    w: Wiring
    revoker: Revoker
    denied: list[str] = field(default_factory=list)
    audits: list[tuple[str, str, dict[str, int]]] = field(default_factory=list)
    app: web.Application | None = None


def rig(tmp_path: Path, **kwargs: Any) -> Rig:
    w = wiring(tmp_path)
    denied: list[str] = []
    audits: list[tuple[str, str, dict[str, int]]] = []
    kwargs.setdefault("deny", denied.append)
    kwargs.setdefault("audit", lambda d, why, counts: audits.append((d, why, dict(counts))))
    kwargs.setdefault("known", lambda d: d == w.device.device_id)
    return Rig(w, Revoker(**kwargs), denied, audits)


@asynccontextmanager
async def served(r: Rig, **changes: Any) -> AsyncIterator[int]:
    """The app with ``is_revoked`` from the revoker; the revoker cuts through the app's connection table."""
    changes.setdefault("is_revoked", r.revoker.is_revoked)
    r.app = app = build_app(r.w.deps(**changes))
    r.revoker.bind(app[CONNECTIONS])
    async with serving(app) as port:
        yield port


async def connect(r: Rig, port: int, session: aiohttp.ClientSession) -> aiohttp.ClientWebSocketResponse:
    """A device that upgraded and got its ``welcome``."""
    ws = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=r.w.headers())
    await ws.send_str(json.dumps(HELLO))
    assert (await ws.receive_json(timeout=5))["type"] == "welcome"
    return ws


async def until_close(ws: aiohttp.ClientWebSocketResponse, limit: float = 3.0) -> tuple[list[str], int | None]:
    """Every frame type up to the close, and the close code (None: no close within *limit* seconds)."""
    types: list[str] = []
    deadline = time.monotonic() + limit
    while (left := deadline - time.monotonic()) > 0:
        try:
            message = await ws.receive(timeout=left)
        except TimeoutError:
            break
        if message.type is WSMsgType.TEXT:
            types.append(json.loads(message.data)["type"])
        elif message.type in (WSMsgType.CLOSE, WSMsgType.CLOSING, WSMsgType.CLOSED):
            return types, ws.close_code
    return types, None


async def upgrade_status(r: Rig, port: int, headers: dict[str, str] | None = None) -> tuple[int, str, str]:
    """Status, content type and body of a plain upgrade request (no WebSocket client)."""
    async with aiohttp.ClientSession() as session:
        url = f"http://127.0.0.1:{port}/ws"
        async with session.get(url, headers=headers or r.w.headers()) as resp:
            return resp.status, resp.headers.get("Content-Type", ""), await resp.text()


# --- the signer-file rig (T1.63c): the real read-only reader behind the deny overlay, wired as adapter._make ------


@dataclass
class SignerRig:
    """A scratch signer dir with enrolled devices ``(id, token, fingerprint)``, published 0640; the read-only reader
    behind the deny overlay, the revoker (``alerts``: the kinds it raised), the frame check (``reads``: its reads)."""

    target: Path
    good: bytes
    devices: list[tuple[str, str, str]]
    registry: SignerFileRegistry
    overlay: DenyOverlay
    revoker: Revoker
    ids: RevokedIds
    alerts: list[str]
    reads: list[int]

    def put(self, data: bytes, mode: int = 0o640) -> None:
        """Replace ``devices.json`` by an atomic rename, as the signer does (a new inode)."""
        tmp = self.target.with_suffix(".tmp")
        tmp.write_bytes(data)
        os.chmod(tmp, mode)
        os.replace(tmp, self.target)

    def put_lanes(self, i: int, lanes: list[str], revoked_at: str | None = None) -> None:
        """Store *lanes* for device *i* (and *revoked_at*, when given) as the signer's lane change writes the file:
        ``good`` becomes that content, replaced by an atomic rename."""
        doc = json.loads(self.good)
        tombstone = {} if revoked_at is None else {"revokedAt": revoked_at, "tokenSha256": None}  # the signer's revoke
        for entry in doc["devices"]:
            if entry["deviceId"] == self.devices[i][0]:
                entry.update(lanes=lanes, **tombstone)
        self.good = json.dumps(doc, indent=2, sort_keys=True).encode()
        self.put(self.good)

    def headers(self, i: int) -> dict[str, str]:
        _id, token, fp = self.devices[i]
        return {**upgrade_headers(), **creds(token, fp)}


def signer_rig(tmp_path: Path, n: int, grant: tuple[str, ...] | None = None) -> SignerRig:
    """*n* enrolled devices on the lane ``main``; *grant*: the config lanes the reader grants against (as
    ``signer_file_registry``), None = the lanes as stored."""
    source = Registry(tmp_path / "source")
    devices = []
    for i, fp in enumerate(new_fingerprints(n)):
        device, token = source.add(f"glasses{i}", fp, ["main"])
        devices.append((device.device_id, token, fp))
    make_public_dir(tmp_path)
    overlay = DenyOverlay(tmp_path / "state")
    registry = SignerFileRegistry(tmp_path / "public", SIGNER_UID, overlay, grant)
    alerts: list[str] = []
    revoker = Revoker(overlay.deny, lambda d: any(v.device_id == d for v in registry.list()), alert=alerts.append)
    reads = [0]

    def read() -> list[Device]:
        reads[0] += 1
        return registry.list()

    target = tmp_path / "public" / FILE_NAME
    ids = RevokedIds(target, read, revoker.is_revoked, overlay.is_denied)
    good = (tmp_path / "source" / FILE_NAME).read_bytes()
    rig = SignerRig(target, good, devices, registry, overlay, revoker, ids, alerts, reads)
    rig.put(rig.good)
    return rig


def make_bad(s: SignerRig, state: str) -> None:
    """One of the five bad states of the published file. No root in the tests, so a wrong owner is the reader's
    expected owner moved (the file and its directory then belong to someone other than the signer user)."""
    if state == "missing":
        s.target.unlink()
    elif state == "unreadable":
        s.put(s.good, 0o000)
    elif state == "malformed":
        s.put(b"{not json")
    elif state == "wrong_owner":
        s.registry._signer_uid = SIGNER_UID + 1
        s.put(s.good)
    else:
        assert state == "loose_mode"
        os.chmod(s.target, 0o644)  # only the ctime moves


def make_good(s: SignerRig) -> None:
    s.registry._signer_uid = SIGNER_UID
    s.put(s.good)


async def _ignore_frame(_device: Device, _frame: Any) -> None:
    return None


@asynccontextmanager
async def signer_served(s: SignerRig, **changes: Any) -> AsyncIterator[int]:
    """As ``adapter._start_edge``: the first read, the app over the reader, the revoker and the frame check bound;
    ``lanes_live_refresh=True`` also wires the live lanes refresh as the setting does; *changes* go to the deps."""
    await s.ids.load()
    refresh = changes.pop("lanes_live_refresh", False)
    changes.setdefault("granted_now", s.ids.granted if refresh else None)
    deps = ServerDeps(
        gate_ok_async=always(True),
        registry=s.registry,
        is_revoked=s.ids.is_revoked,
        peer_allowed=lambda _request: True,
        client_fingerprint=EDGE_CERT.fingerprint,
        on_frame=_ignore_frame,
        schema=SCHEMA,
        max_audio_sec=30,
        **changes,
    )
    app = build_app(deps)
    async with serving(app) as port:
        s.revoker.bind(app[CONNECTIONS])
        s.ids.bind(s.revoker.backstop_close, lambda _id: None, s.revoker.registry_state)
        if refresh:
            s.ids.watch_lanes(app[CONNECTIONS].close_regranted)
        try:
            yield port
        finally:
            s.ids.close()
            s.revoker.close()


async def signer_connect(s: SignerRig, port: int, session: aiohttp.ClientSession, i: int) -> Any:
    """Device *i* upgraded and welcomed."""
    ws = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=s.headers(i))
    await ws.send_str(json.dumps(HELLO))
    assert (await ws.receive_json(timeout=5))["type"] == "welcome"
    return ws


async def signer_status(s: SignerRig, port: int, session: aiohttp.ClientSession, i: int) -> int:
    """The status of device *i*'s upgrade request (``101`` only when it was served)."""
    async with session.get(f"http://127.0.0.1:{port}/ws", headers=s.headers(i)) as resp:
        return resp.status


async def signer_answer(s: SignerRig, port: int, session: aiohttp.ClientSession, i: int) -> tuple[int, str | None]:
    """The status and the ``Retry-After`` header of device *i*'s upgrade request."""
    async with session.get(f"http://127.0.0.1:{port}/ws", headers=s.headers(i)) as resp:
        return resp.status, resp.headers.get("Retry-After")
