# SPDX-License-Identifier: Apache-2.0
"""The adapter's side of attachments (``glasses.file_store_send``) against stand-in Hermes modules: a ``msg.in`` with
files becomes ONE ``MessageEvent`` through the router's ``_deliver``, a bad id is ``attachment_unknown``, Hermes' four
file methods end in one ``send_file`` (the ``msg.out`` with ``file``, or the ``failed_text`` notice), ``send_image``
keeps the base behaviour, and ``register`` wires the store, the start sweep and the revocation purge."""

from __future__ import annotations

import asyncio
import dataclasses
import enum
import json
import os
import sys
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import pytest
from aiohttp.test_utils import TestClient, TestServer
from files_helpers import FakeClock, make_app, make_store, png_bytes, upload_headers, zip_bytes
from server_auth_helpers import OTHER_FP
from server_helpers import MSG_IN, SCHEMA, wiring

from test_adapter import ROUTER_MODULE, adapter_module, new_adapter  # noqa: F401 - the fixture is used by name

_EXTRA = {"lanes": ["assistant"], "home_lane": "assistant"}
_Types = enum.Enum("_Types", {"TEXT": "text", "PHOTO": "photo", "VIDEO": "video", "DOCUMENT": "document"})
_DIRS = {"image": "images", "video": "videos", "audio": "audio", "document": "documents"}


def _cache(tmp_path: Path):
    for name in _DIRS.values():
        (tmp_path / "home" / "cache" / name).mkdir(parents=True, exist_ok=True)
    return lambda kind: tmp_path / "home" / "cache" / _DIRS[kind]


def _uploads(w, store, files: list[tuple[bytes, str, str]]) -> list[str]:
    async def _send() -> list[str]:
        ids = []
        async with TestClient(TestServer(make_app(w, store), host="127.0.0.1")) as client:
            for data, name, mime in files:
                headers = upload_headers(w.token, name=name, mime=mime)
                ids.append((await (await client.post("/files/", data=data, headers=headers)).json())["fileId"])
        return ids

    return asyncio.run(_send())


def _routed(adapter_module, tmp_path, store):  # noqa: F811 - the imported fixture
    """An adapter whose router is bound (error frames into ``sent``) with the store and fake Hermes cache dirs."""
    files_module = adapter_module.file_store_send
    router_module = sys.modules[ROUTER_MODULE]
    router_module.MessageType = _Types
    router_module.MessageEvent = lambda **fields: SimpleNamespace(_gateway_accepted=None, **fields)
    adapter = new_adapter(adapter_module, _EXTRA)
    sent: list[tuple[str, dict[str, Any]]] = []
    adapter.router.bind(SimpleNamespace(send=lambda d, text: sent.append((d, json.loads(text))) or True), SCHEMA)
    adapter.router.files = files_module._Files(store, cache_dir_of=_cache(tmp_path))
    return adapter, sent


def _msg_in(text: str, file_ids: list[str]) -> dict[str, Any]:
    body = {**MSG_IN["body"], "text": text, "attachments": [{"fileId": f} for f in file_ids]}
    return {**MSG_IN, "lane": "assistant", "body": body}


def test_a_msg_in_with_an_image_and_a_zip_is_one_event_with_both_files_in_hermes_cache(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w, store = wiring(tmp_path, ("assistant",)), make_store(tmp_path)
    ids = _uploads(w, store, [(png_bytes, "look.jpg", "image/jpeg"), (zip_bytes, "x.zip", "application/zip")])
    adapter, sent = _routed(adapter_module, tmp_path, store)
    asyncio.run(adapter.router.on_frame(w.device, _msg_in("look", ids)))
    assert sent == [] and len(adapter.handed_on) == 1
    event = adapter.handed_on[0]
    assert event.text == "look" and event.message_type is _Types.DOCUMENT
    assert event.media_urls[0].startswith(str(tmp_path / "home" / "cache" / "images" / "img_"))
    assert event.media_urls[1].startswith(str(tmp_path / "home" / "cache" / "documents" / "doc_"))
    assert event.media_types == ["image/jpeg", "application/zip"] and event.media_text_inlined == [False, False]
    assert [p.suffix for p in (tmp_path / "state" / "files" / "in").iterdir()] == [".json", ".json"]
    assert adapter.router.files_of == {}


def test_only_images_with_empty_text_are_one_photo_event(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w, store = wiring(tmp_path, ("assistant",)), make_store(tmp_path)
    ids = _uploads(w, store, [(png_bytes, "a.png", "image/png"), (png_bytes, "b.png", "image/png")])
    adapter, _sent = _routed(adapter_module, tmp_path, store)
    asyncio.run(adapter.router.on_frame(w.device, _msg_in("", ids)))
    (event,) = adapter.handed_on
    assert event.message_type is _Types.PHOTO and event.text == "" and len(event.media_urls) == 2


def test_a_text_without_files_stays_a_text_event(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w, store = wiring(tmp_path, ("assistant",)), make_store(tmp_path)
    adapter, _sent = _routed(adapter_module, tmp_path, store)
    asyncio.run(adapter.router.on_frame(w.device, {**MSG_IN, "lane": "assistant"}))
    (event,) = adapter.handed_on
    assert event.message_type is _Types.TEXT and not hasattr(event, "media_urls")


@pytest.mark.parametrize("which", ["other device", "unknown", "used", "expired"])
def test_a_bad_file_id_is_attachment_unknown_with_corr_and_nothing_is_delivered(adapter_module, tmp_path, which):  # noqa: F811 - the imported fixture, used by name
    w, clock = wiring(tmp_path, ("assistant",)), FakeClock()
    store = make_store(tmp_path, clock)
    other, _token = w.registry.add("second", OTHER_FP, ["assistant"])
    sender = SimpleNamespace(device_id=other.device_id, lanes=("assistant",)) if which == "other device" else w.device
    (file_id,) = _uploads(w, store, [(b"t", "n.txt", "text/plain")])
    file_id = "01" + "D" * 24 if which == "unknown" else file_id
    adapter, sent = _routed(adapter_module, tmp_path, store)
    if which == "used":
        asyncio.run(adapter.router.on_frame(w.device, _msg_in("first", [file_id])))
        adapter.handed_on.clear()
    if which == "expired":
        clock.now += store.settings.ttl_hours * 3600
    frame = {**_msg_in("look", [file_id]), "id": "01JABCDEFGHJKMNPQRSTVWXYZ9"}
    asyncio.run(adapter.router.on_frame(sender, frame))
    assert adapter.handed_on == []
    assert [(d, f["type"], f["corr"], f["body"]["code"]) for d, f in sent] == [
        (sender.device_id, "error", frame["id"], "attachment_unknown")
    ]


def _sending(adapter_module, tmp_path, **settings):  # noqa: F811 - the imported fixture
    """An adapter with a bound router, the store and a stand-in edge whose outbox records each encoded frame."""
    store = make_store(tmp_path, **settings)
    adapter, _sent = _routed(adapter_module, tmp_path, store)
    frames: list[dict[str, Any]] = []

    async def _send(_devices, lane, build) -> bool:
        frames.append(json.loads(build("0123456789abcdef", len(frames) + 1)))  # encoded against the schema
        return True

    adapter._edge = SimpleNamespace(outbox=SimpleNamespace(send=_send), registry=SimpleNamespace(list=list))
    return adapter, store, frames


def _agent_file(tmp_path: Path, name: str, data: bytes = b"%PDF-1.7 report") -> str:
    path = tmp_path / "agent" / name
    path.parent.mkdir(exist_ok=True)
    path.write_bytes(data)
    return str(path)


def test_send_document_copies_the_file_and_sends_one_answer_with_its_file_field(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    adapter, _store, frames = _sending(adapter_module, tmp_path)
    result = asyncio.run(adapter.send_document("glasses:assistant", _agent_file(tmp_path, "report.pdf")))
    assert result.success is True
    (frame,) = frames
    body = frame["body"]
    assert frame["type"] == "msg.out" and body["kind"] == "answer" and body["text"] == "File: report.pdf"
    file = body["file"]
    assert (file["name"], file["size"], file["mime"], file["kind"]) == ("report.pdf", 15, "application/pdf", "document")
    copy = tmp_path / "state" / "files" / "out" / file["fileId"]
    assert copy.read_bytes() == b"%PDF-1.7 report" and oct(copy.stat().st_mode & 0o777) == "0o600"
    assert file["expiresAt"].endswith("Z")


@pytest.mark.parametrize(
    ("method", "name", "kind"),
    [("send_image_file", "pic.png", "image"), ("send_video", "clip.mp4", "video"), ("send_voice", "note.ogg", "audio")],
)
def test_the_image_video_and_voice_methods_take_the_same_path(adapter_module, tmp_path, method, name, kind):  # noqa: F811 - the imported fixture, used by name
    adapter, _store, frames = _sending(adapter_module, tmp_path)
    result = asyncio.run(getattr(adapter, method)("glasses:assistant", _agent_file(tmp_path, name), "a caption"))
    assert result.success is True
    (frame,) = frames
    assert frame["body"]["file"]["kind"] == kind and frame["body"]["text"] == "a caption"


def test_a_symlink_is_not_sent_and_the_failed_text_notice_goes_out(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    adapter, _store, frames = _sending(adapter_module, tmp_path)
    link = tmp_path / "agent" / "link.pdf"
    os.symlink(_agent_file(tmp_path, "real.pdf"), link)
    result = asyncio.run(adapter.send_document("glasses:assistant", str(link)))
    assert result.success is False
    (frame,) = frames
    assert frame["body"]["kind"] == "notice" and frame["body"]["notice"] == {"kind": "system"}
    assert frame["body"]["text"] == "Could not send the file link.pdf." and "file" not in frame["body"]
    assert list((tmp_path / "state" / "files" / "out").iterdir()) == []


def test_attachments_off_sends_the_notice_and_copies_nothing(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    adapter, store, frames = _sending(adapter_module, tmp_path, enabled=False)
    adapter.settings = dataclasses.replace(adapter.settings, attachments=store.settings)
    result = asyncio.run(adapter.send_document("glasses:assistant", _agent_file(tmp_path, "r.pdf")))
    assert result.success is False and [f["body"]["kind"] for f in frames] == ["notice"]


def test_send_image_with_a_url_is_not_overridden_so_the_base_text_behaviour_stays(adapter_module):  # noqa: F811 - the imported fixture, used by name
    cls = adapter_module.GlassesAdapter
    owners = [k for k in cls.__mro__ if "send_image" in vars(k)]
    assert all(k.__module__.startswith("gateway") for k in owners)  # only Hermes' base (absent in the stand-in)
    assert {"send_document", "send_image_file", "send_video", "send_voice"} <= set(dir(cls))


def test_register_routes_files_sweeps_once_and_purges_a_revoked_devices_uploads(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w, store = wiring(tmp_path, ("assistant",)), make_store(tmp_path)
    (file_id,) = _uploads(w, store, [(b"t", "n.txt", "text/plain")])
    adapter = new_adapter(adapter_module, _EXTRA)
    hooks: list[tuple[str, Any]] = []
    revoker = SimpleNamespace(on_revoke=lambda name, hook: hooks.append((name, hook)))
    deps = asyncio.run(adapter_module.file_store_send.register(w.deps(), tmp_path / "state", revoker, adapter))
    assert deps.file_store is adapter.router.files.store and deps.file_transfers is adapter.router.files.transfers
    ((name, hook),) = hooks
    assert name == "files_purged" and asyncio.run(hook(w.device.device_id)) == {"files_purged": 1}
    assert not (tmp_path / "state" / "files" / "in" / file_id).exists()
