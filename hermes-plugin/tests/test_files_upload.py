# SPDX-License-Identifier: Apache-2.0
"""``POST /files/``: a streamed upload into ``files/in``, its refusals and its log lines (aiohttp test client)."""

from __future__ import annotations

import asyncio
import logging
import os
import stat

import pytest
from aiohttp import ClientConnectionError, web
from aiohttp.test_utils import TestClient, TestServer
from files_helpers import (
    FakeFree,
    _store_files,
    body_chunks,
    make_app,
    make_store,
    png_bytes,
    sha_of,
    upload_headers,
    zip_bytes,
)
from server_auth_helpers import OTHER_FP, creds
from server_helpers import wiring

from glasses.files_routes import Transfers

_MIB = 1 << 20


async def _post(app: web.Application, body: object, headers: dict[str, str]) -> tuple[int, dict | str]:
    async with TestClient(TestServer(app, host="127.0.0.1")) as client:
        reply = await client.post("/files/", data=body, headers=headers)
        is_json = reply.content_type == "application/json"
        return reply.status, (await reply.json()) if is_json else await reply.text()


def test_a_3_mib_upload_is_stored_as_its_file_id_with_mode_0600(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    data = os.urandom(3 * _MIB)
    status, answer = asyncio.run(_post(make_app(w, store), data, upload_headers(w.token)))
    assert status == 201
    assert isinstance(answer, dict)
    assert answer["size"] == 3_145_728 and answer["sha256"] == sha_of(data) and answer["kind"] == "document"
    path = store.part_path(answer["fileId"]).with_name(answer["fileId"])
    assert path.read_bytes() == data
    assert stat.S_IMODE(path.stat().st_mode) == 0o600
    assert stat.S_IMODE(path.parent.stat().st_mode) == 0o700
    assert _store_files(store) == sorted([answer["fileId"], answer["fileId"] + ".json"])


def test_a_repeated_upload_id_answers_the_same_and_stores_nothing_new(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    headers = upload_headers(w.token)

    async def _main() -> tuple[object, object]:
        app = make_app(w, store)
        async with TestClient(TestServer(app, host="127.0.0.1")) as client:
            first = await (await client.post("/files/", data=b"abc", headers=headers)).json()
            second = await (await client.post("/files/", data=b"abc", headers=headers)).json()
            return first, second

    first, second = asyncio.run(_main())
    assert first == second
    assert len(_store_files(store)) == 2


def test_the_handler_never_reads_the_whole_body(tmp_path, monkeypatch):
    w, store = wiring(tmp_path), make_store(tmp_path)

    def _refused(*_args: object, **_kwargs: object) -> object:
        raise AssertionError("whole-body read on /files/")

    for name in ("read", "post", "json", "text"):
        monkeypatch.setattr(web.BaseRequest, name, _refused)
    status, answer = asyncio.run(_post(make_app(w, store), body_chunks(os.urandom(20 * _MIB)), upload_headers(w.token)))
    assert status == 201 and isinstance(answer, dict) and answer["size"] == 20 * _MIB


@pytest.mark.parametrize(
    ("data", "mime", "name", "kind", "agent_mime"),
    [
        (zip_bytes, "image/png", "a.png", "document", "application/octet-stream"),
        (png_bytes, "application/octet-stream", "a.bin", "image", "image/png"),
        (b"plain", "video/mp4", "clip", "video", "video/mp4"),
        (b"plain", "application/octet-stream", "song.mp3", "audio", "application/octet-stream"),
    ],
)
def test_the_kind_comes_from_the_bytes_and_the_mime_matches_the_kind(tmp_path, data, mime, name, kind, agent_mime):
    w, store = wiring(tmp_path), make_store(tmp_path)
    status, answer = asyncio.run(_post(make_app(w, store), data, upload_headers(w.token, name=name, mime=mime)))
    assert status == 201 and isinstance(answer, dict)
    assert (answer["kind"], answer["mime"]) == (kind, agent_mime)


def test_a_declared_size_over_the_cap_is_413_before_any_byte_is_stored(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path, max_upload_bytes=_MIB)
    status, _ = asyncio.run(_post(make_app(w, store), os.urandom(2 * _MIB), upload_headers(w.token)))
    assert status == 413
    assert _store_files(store) == []


def test_a_chunked_body_growing_past_the_cap_is_413_and_no_part_file_remains(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path, max_upload_bytes=_MIB)
    status, _ = asyncio.run(_post(make_app(w, store), body_chunks(os.urandom(2 * _MIB)), upload_headers(w.token)))
    assert status == 413
    assert _store_files(store) == []


def test_a_declared_size_the_free_space_guard_refuses_is_507(tmp_path):
    free = FakeFree(free=_MIB + _MIB // 2)
    w, store = wiring(tmp_path), make_store(tmp_path, free=free, min_free_bytes=_MIB)
    status, _ = asyncio.run(_post(make_app(w, store), os.urandom(2 * _MIB), upload_headers(w.token)))
    assert status == 507
    assert _store_files(store) == []


def test_free_space_falling_below_the_guard_mid_upload_stops_it_with_507(tmp_path):
    free = FakeFree(free=_MIB + _MIB // 2)
    w, store = wiring(tmp_path), make_store(tmp_path, free=free, min_free_bytes=_MIB)

    async def _shrinking() -> object:
        async for chunk in body_chunks(os.urandom(2 * _MIB)):
            free.free -= len(chunk)
            yield chunk

    status, _ = asyncio.run(_post(make_app(w, store), _shrinking(), upload_headers(w.token)))
    assert status == 507
    assert _store_files(store) == []


@pytest.mark.parametrize(
    ("raw", "shown"),
    [
        ("..%2F..%2F.hermes%2Fx", ".....hermesx"),
        ("a%2Fb", "ab"),
        ("a%00b", "ab"),
        ("%2Fetc%2Fpasswd", "etcpasswd"),
        ("x%E2%80%AEfdp.exe", "xfdp.exe"),
        ("%C3%A9" * 150, "\u00e9" * 127),
    ],
)
def test_a_hostile_name_never_reaches_the_path_and_is_stored_sanitised(tmp_path, raw, shown):
    w, store = wiring(tmp_path), make_store(tmp_path)
    status, answer = asyncio.run(_post(make_app(w, store), b"x", upload_headers(w.token, name=raw)))
    assert status == 201 and isinstance(answer, dict)
    assert _store_files(store) == sorted([answer["fileId"], answer["fileId"] + ".json"])
    record = store.take_inbound(w.device.device_id, [answer["fileId"]])
    assert record is not None and record[0][0].name == shown


@pytest.mark.parametrize("raw", ["%00%2F", "", "%FF"])
def test_a_name_with_nothing_printable_left_is_400(tmp_path, raw):
    w, store = wiring(tmp_path), make_store(tmp_path)
    status, _ = asyncio.run(_post(make_app(w, store), b"x", upload_headers(w.token, name=raw)))
    assert status == 400
    assert _store_files(store) == []


def test_a_missing_or_malformed_upload_id_is_400(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    status, _ = asyncio.run(_post(make_app(w, store), b"x", upload_headers(w.token, upload_id="not-a-ulid")))
    assert status == 400


@pytest.mark.parametrize(
    ("change", "status"),
    [("no_token", 401), ("wrong_token", 401), ("other_cert", 401), ("no_cert", 401), ("revoked", 403), ("gate", 503)],
)
def test_an_unauthenticated_upload_is_refused_as_ws_and_nothing_is_stored(tmp_path, change, status):
    w, store = wiring(tmp_path), make_store(tmp_path)
    headers = upload_headers(w.token)
    if change == "no_token":
        headers.pop("Authorization")
    if change == "wrong_token":
        headers["Authorization"] = "Bearer " + "x" * 43
    if change == "other_cert":
        headers.update(creds(w.token, OTHER_FP))
    if change == "no_cert":
        headers = {k: v for k, v in headers.items() if k in ("Authorization", "X-File-Name", "X-Upload-Id")}
    w.revoked = change == "revoked"
    changes = {"gate_ok_async": _closed} if change == "gate" else {}
    got, _ = asyncio.run(_post(make_app(w, store, **changes), b"x" * 1000, headers))
    assert got == status
    assert _store_files(store) == []


async def _closed() -> bool:
    return False


def test_attachments_off_answers_404(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path, enabled=False)
    status, _ = asyncio.run(_post(make_app(w, store), b"x", upload_headers(w.token)))
    assert status == 404


def test_a_revocation_stops_a_running_upload_and_deletes_the_part_file(tmp_path):
    w, store, transfers = wiring(tmp_path), make_store(tmp_path), Transfers()

    async def _revoked_midway() -> object:
        sent = 0
        async for chunk in body_chunks(os.urandom(4 * _MIB)):
            sent += len(chunk)
            if sent == _MIB:
                while transfers.stop_device(w.device.device_id) == 0:  # until the server's reading has started
                    await asyncio.sleep(0.01)
            yield chunk

    async def _main() -> int:
        try:
            return (await _post(make_app(w, store, transfers), _revoked_midway(), upload_headers(w.token)))[0]
        except ClientConnectionError:  # the server ended the connection while the body was still being sent
            return 0

    assert asyncio.run(_main()) in (0, 403)
    assert _store_files(store) == []


def test_the_log_carries_ids_sizes_kinds_and_reasons_only(tmp_path, caplog):
    w, store = wiring(tmp_path), make_store(tmp_path, max_upload_bytes=64)
    canary_name, canary_bytes, canary_mime = "secret-plan-7f3.pdf", b"canary-bytes-91c", "application/x-canary-5d2"
    caplog.set_level(logging.DEBUG)
    headers = upload_headers(w.token, name=canary_name, mime=canary_mime)
    asyncio.run(_post(make_app(w, store), canary_bytes, headers))
    asyncio.run(_post(make_app(w, store), canary_bytes * 10, {**headers, "X-Upload-Id": "01" + "A" * 24}))
    text = caplog.text
    assert "attachment stored fileId=" in text and "attachment refused reason=too_big" in text
    for canary in (canary_name, canary_bytes.decode(), canary_mime, w.token, str(tmp_path)):
        assert canary not in text
