# SPDX-License-Identifier: Apache-2.0
"""``GET /files/<fileId>``, the copy of an agent's file into ``files/out``, the TTL sweep and the revocation purge."""

from __future__ import annotations

import asyncio
import os
from dataclasses import replace

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from files_helpers import FakeClock, FakeFree, _store_files, make_app, make_store, upload_headers
from server_auth_helpers import OTHER_FP, creds
from server_helpers import wiring

from glasses.file_store import StoreRefused
from glasses.server import CLIENT_MAX_SIZE

_MIB = 1 << 20


async def _get(app: web.Application, path: str, headers: dict[str, str]) -> tuple[int, bytes, dict[str, str]]:
    async with TestClient(TestServer(app, host="127.0.0.1")) as client:
        reply = await client.get(path, headers=headers)
        return reply.status, await reply.read(), dict(reply.headers)


def _agent_file(tmp_path, data: bytes, name: str = "report.pdf") -> str:
    path = tmp_path / "cache" / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    return str(path)


def test_a_device_of_the_lane_downloads_the_exact_bytes_with_safe_headers(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    data = os.urandom(3 * _MIB)
    record = store.put_outbound(_agent_file(tmp_path, data), "main")
    status, body, headers = asyncio.run(_get(make_app(w, store), f"/files/{record.file_id}", creds(w.token)))
    assert status == 200 and body == data
    assert headers["Content-Type"] == "application/octet-stream"
    assert headers["Content-Disposition"] == "attachment"
    assert headers["X-Content-Type-Options"] == "nosniff"
    assert (record.name, record.mime, record.kind, record.size) == (
        "report.pdf",
        "application/pdf",
        "document",
        len(data),
    )


def test_another_lanes_id_and_an_unknown_id_are_the_same_404(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    record = store.put_outbound(_agent_file(tmp_path, b"work data"), "work")
    unknown = "01" + "B" * 24
    app_a, app_b = make_app(w, store), make_app(w, store)
    other = asyncio.run(_get(app_a, f"/files/{record.file_id}", creds(w.token)))
    missing = asyncio.run(_get(app_b, f"/files/{unknown}", creds(w.token)))
    assert other[0] == missing[0] == 404 and other[1] == missing[1]
    _device, token = w.registry.add("work phone", OTHER_FP, ["work"])
    status, body, _ = asyncio.run(_get(make_app(w, store), f"/files/{record.file_id}", creds(token, OTHER_FP)))
    assert (status, body) == (200, b"work data")


@pytest.mark.parametrize("change", ["no_token", "revoked"])
def test_an_unauthenticated_download_is_refused_as_ws(tmp_path, change):
    w, store = wiring(tmp_path), make_store(tmp_path)
    record = store.put_outbound(_agent_file(tmp_path, b"x"), "main")
    headers = creds(w.token)
    if change == "no_token":
        headers.pop("Authorization")
    w.revoked = change == "revoked"
    status, body, _ = asyncio.run(_get(make_app(w, store), f"/files/{record.file_id}", headers))
    assert status == (401 if change == "no_token" else 403) and body != b"x"


def test_the_sweep_deletes_expired_files_and_a_download_then_answers_410(tmp_path):
    clock = FakeClock()
    w, store = wiring(tmp_path), make_store(tmp_path, clock=clock, ttl_hours=1)
    record = store.put_outbound(_agent_file(tmp_path, b"old"), "main")
    keep = tmp_path / "state" / "files" / "unrelated.txt"
    keep.write_text("not ours")
    clock.now += 3600
    assert store.sweep() == 1
    assert _store_files(store, "out") == [record.file_id + ".json"]
    assert keep.exists() and (tmp_path / "cache" / "report.pdf").exists()
    status, _, _ = asyncio.run(_get(make_app(w, store), f"/files/{record.file_id}", creds(w.token)))
    assert status == 410
    clock.now += 3600
    store.sweep()
    assert _store_files(store, "out") == []


def test_an_expired_upload_is_swept_and_cannot_be_taken(tmp_path):
    clock = FakeClock()
    w, store = wiring(tmp_path), make_store(tmp_path, clock=clock, ttl_hours=1)

    async def _upload() -> dict:
        async with TestClient(TestServer(make_app(w, store), host="127.0.0.1")) as client:
            return await (await client.post("/files/", data=b"x", headers=upload_headers(w.token))).json()

    answer = asyncio.run(_upload())
    clock.now += 3600
    assert store.take_inbound(w.device.device_id, [answer["fileId"]]) is None
    assert store.sweep() == 1


def test_a_symlink_a_directory_or_a_fifo_is_not_copied(tmp_path):
    store = make_store(tmp_path)
    target = _agent_file(tmp_path, b"secret")
    link = tmp_path / "cache" / "link.pdf"
    link.symlink_to(target)
    fifo = tmp_path / "cache" / "pipe"
    os.mkfifo(fifo)
    for path in (str(link), str(tmp_path / "cache"), str(fifo)):
        with pytest.raises(StoreRefused) as refused:
            store.put_outbound(path, "main")
        assert refused.value.reason == "bad_file"
    assert _store_files(store, "out") == []


def test_a_file_above_the_download_cap_or_the_free_space_guard_is_not_copied(tmp_path):
    store = make_store(tmp_path, max_download_bytes=10)
    with pytest.raises(StoreRefused) as too_big:
        store.put_outbound(_agent_file(tmp_path, b"x" * 11), "main")
    full = make_store(tmp_path / "b", free=FakeFree(free=_MIB + _MIB // 2), min_free_bytes=_MIB)
    with pytest.raises(StoreRefused) as no_space:
        full.put_outbound(_agent_file(tmp_path, os.urandom(2 * _MIB), "big.bin"), "main")
    assert (too_big.value.reason, no_space.value.reason) == ("too_big", "disk_full")
    assert _store_files(store, "out") == _store_files(full, "out") == []


def test_purge_device_deletes_only_that_devices_uploads(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    _other, other_token = w.registry.add("second", OTHER_FP, ["main"])

    async def _upload(token: str, fp: str | None = None) -> str:
        headers = {**upload_headers(token), **(creds(token, fp) if fp else {})}
        async with TestClient(TestServer(make_app(w, store), host="127.0.0.1")) as client:
            return (await (await client.post("/files/", data=b"x", headers=headers)).json())["fileId"]

    mine, theirs = asyncio.run(_upload(w.token)), asyncio.run(_upload(other_token, OTHER_FP))
    assert store.purge_device(w.device.device_id) == 1
    assert _store_files(store) == sorted([theirs, theirs + ".json"])
    assert mine not in _store_files(store)


def test_files_sits_on_the_one_router_and_the_other_handlers_keep_the_body_bound(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    app = make_app(w, store)
    paths = [r.resource.canonical for r in app.router.routes() if r.resource is not None]
    assert paths == ["/ws", "/enroll", "/files/", "/files/{file_id}"]
    assert app._client_max_size == CLIENT_MAX_SIZE
    w.allow_peer = False
    status, _, _ = asyncio.run(_get(make_app(w, store), "/files/" + "01" + "C" * 24, creds(w.token)))
    assert status == 404 and w.peers[-1].startswith("/files/")


# The guard the SAST triage of `_download` relies on (`tools/security/triage.toml`, `taint-untrusted-to-path`): a
# request id that is not the protocol ULID is a 404 and opens nothing under the store; if one of these turns red, the
# triage entry is wrong and must go.
_BAD_IDS = [
    "..%2F..%2Fstate%2Ffiles%2Fsecret",
    "%2E%2E%2Fsecret",
    "%2Fetc%2Fpasswd",
    "secret",
    "01" + "b" * 24,
    "01" + "B" * 23,
    "01" + "B" * 25,
    "01" + "B" * 23 + "I",
    "01" + "B" * 24 + ".json",
    "01" + "B" * 24 + "%00",
    "01" + "B" * 24 + "%0A",
]


@pytest.mark.parametrize("bad", _BAD_IDS)
def test_a_file_id_that_is_not_a_ulid_is_404_and_opens_nothing(tmp_path, bad, monkeypatch):
    w, store = wiring(tmp_path), make_store(tmp_path)
    record = store.put_outbound(_agent_file(tmp_path, b"planted"), "main")
    files = tmp_path / "state" / "files"
    (files / "secret").write_bytes(b"planted")
    (files / "secret.json").write_text(replace(record, file_id="secret").to_json(), encoding="utf-8")
    opened: list[str] = []
    real_open = os.open
    monkeypatch.setattr(os, "open", lambda p, *a, **k: (opened.append(str(p)), real_open(p, *a, **k))[1])
    status, body, _ = asyncio.run(_get(make_app(w, store), f"/files/{bad}", creds(w.token)))
    assert status == 404 and b"planted" not in body
    assert not [p for p in opened if p.startswith(str(files))]  # the store; the auth's devices.json read is outside


@pytest.mark.parametrize(
    "bad", ["../../state/files/secret", "../secret", "/etc/passwd", "secret", "01" + "b" * 24, "01" + "B" * 24 + "\n"]
)
def test_the_store_refuses_a_non_ulid_before_any_path_join(tmp_path, bad):
    assert make_store(tmp_path).outbound(bad) is None


def test_an_uploads_file_id_is_not_downloadable(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    file_id = "01" + "C" * 24
    inbox = tmp_path / "state" / "files" / "in"
    (inbox / file_id).write_bytes(b"upload")
    record = store.put_outbound(_agent_file(tmp_path, b"x"), "main")
    (inbox / f"{file_id}.json").write_text(replace(record, file_id=file_id).to_json(), encoding="utf-8")
    status, body, _ = asyncio.run(_get(make_app(w, store), f"/files/{file_id}", creds(w.token)))
    assert status == 404 and body != b"upload"
