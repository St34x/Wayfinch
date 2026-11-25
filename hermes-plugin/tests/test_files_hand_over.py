# SPDX-License-Identifier: Apache-2.0
"""The hand-over of uploads into Hermes' cache (fake cache dirs) and the ``MessageEvent`` fields of a message with
files; the delivery through the adapter's router: ``test_files_adapter.py``."""

from __future__ import annotations

import asyncio
import stat

import pytest
from aiohttp.test_utils import TestClient, TestServer
from files_helpers import make_app, make_store, png_bytes, upload_headers, zip_bytes
from server_auth_helpers import OTHER_FP
from server_helpers import wiring

from glasses.file_store_rules import attachments_event, message_type_of


def _uploads(w, store, files: list[tuple[bytes, str, str]]) -> list[str]:
    async def _send() -> list[str]:
        ids = []
        async with TestClient(TestServer(make_app(w, store), host="127.0.0.1")) as client:
            for data, name, mime in files:
                headers = upload_headers(w.token, name=name, mime=mime)
                ids.append((await (await client.post("/files/", data=data, headers=headers)).json())["fileId"])
        return ids

    return asyncio.run(_send())


def _cache(tmp_path):
    dirs = {"image": "images", "video": "videos", "audio": "audio", "document": "documents"}
    for name in dirs.values():
        (tmp_path / "home" / "cache" / name).mkdir(parents=True, exist_ok=True)
    return lambda kind: tmp_path / "home" / "cache" / dirs[kind]


def test_an_image_and_a_zip_move_into_the_cache_dirs_of_their_kind_as_one_event(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    ids = _uploads(w, store, [(png_bytes, "look.jpg", "image/jpeg"), (zip_bytes, "../../x.zip", "application/zip")])
    taken = store.take_inbound(w.device.device_id, ids, _cache(tmp_path))
    assert taken is not None
    fields = attachments_event([(r.kind, r.mime, str(path)) for r, path in taken])
    urls = fields["media_urls"]
    assert isinstance(urls, list) and len(urls) == 2
    assert urls[0].startswith(str(tmp_path / "home" / "cache" / "images" / "img_"))
    assert urls[1].startswith(str(tmp_path / "home" / "cache" / "documents" / "doc_"))
    assert all(stat.S_IMODE((tmp_path / u).stat().st_mode) == 0o600 for u in urls)
    assert fields["media_types"] == ["image/jpeg", "application/zip"]
    assert fields["media_text_inlined"] == [False, False]
    assert fields["message_type"] == "DOCUMENT"
    assert sorted(p.suffix for p in (tmp_path / "state" / "files" / "in").iterdir()) == [".json", ".json"]


def test_another_devices_an_unknown_and_a_used_file_id_are_refused_and_nothing_moves(tmp_path):
    w, store = wiring(tmp_path), make_store(tmp_path)
    _other, _token = w.registry.add("second", OTHER_FP, ["main"])
    (mine,) = _uploads(w, store, [(b"text", "notes.txt", "text/plain")])
    cache = _cache(tmp_path)
    assert store.take_inbound("someone-else", [mine], cache) is None
    assert store.take_inbound(w.device.device_id, [mine, "01" + "D" * 24], cache) is None
    assert list((tmp_path / "home" / "cache" / "documents").iterdir()) == []
    assert store.take_inbound(w.device.device_id, [mine], cache) is not None
    assert store.take_inbound(w.device.device_id, [mine], cache) is None


@pytest.mark.parametrize(
    ("kinds", "expected"),
    [(["image", "image"], "PHOTO"), (["video"], "VIDEO"), (["audio"], "DOCUMENT"), (["image", "video"], "DOCUMENT")],
)
def test_the_message_type_is_photo_or_video_only_when_every_file_is_one_and_never_voice(kinds, expected):
    assert message_type_of(kinds) == expected
