# SPDX-License-Identifier: Apache-2.0
"""The ``voice.session`` wiring in the adapter's frame router: its own task, the live ``voice.token``, the ``4403``
close, the follow-up after an answer, ``msg.in`` with ``stt`` as a plain text turn, and the key canary end to end
through the real server and T1.165a's mint adapter over the fake ``connect`` (no network)."""

from __future__ import annotations

import asyncio
import collections
import copy
import dataclasses
import json
import logging
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import aiohttp
from fakes.fake_soniox_auth import SENTINEL_KEY
from outbox_session_helpers import device, rig, served, until_pong
from server_helpers import MSG_IN, PROTOCOL, SCHEMA
from stt_mint_helpers import make_rig, mint_lines, minter_for

from glasses.stt import Grant, MintRequest

import test_adapter

adapter_module = test_adapter.adapter_module  # the fixture of test_adapter, used by name as a test argument
DEV = "0123456789abcdef"
KEY = "canary" + "-temp-key-" + "93b7d5f1e2c4" * 2
SESSION = json.loads((PROTOCOL / "fixtures" / "valid" / "voice.session.json").read_text(encoding="utf-8"))
EXTRA = {"lanes": ["assistant", "work"], "home_lane": "assistant", "voice": {"stream_stt": "soniox"}}


class GatedPort:
    def __init__(self) -> None:
        self.open = asyncio.Event()
        self.requests: list[MintRequest] = []

    async def mint(self, request: MintRequest) -> Grant:
        self.requests.append(request)
        await self.open.wait()
        return Grant(KEY, "2026-11-04T03:00:57Z", 57)


class Table:
    def __init__(self) -> None:
        self.sent: list[tuple[str, str]] = []
        self.closed: list[tuple[str, int]] = []

    def send(self, device_id: str, text: str) -> bool:
        self.sent.append((device_id, text))
        return True

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        return True


def holds(obj: Any, needle: str, seen: set[int] | None = None, depth: int = 0) -> bool:
    """True when *needle* is in a string or bytes reachable from *obj* through attributes and containers."""
    seen = set() if seen is None else seen
    if isinstance(obj, str):
        return needle in obj
    if isinstance(obj, bytes):
        return needle.encode() in obj
    if depth > 8 or id(obj) in seen or isinstance(obj, type) or callable(obj) and not hasattr(obj, "__dict__"):
        return False
    seen.add(id(obj))
    if isinstance(obj, dict):
        items: list[Any] = [*obj.keys(), *obj.values()]
    elif isinstance(obj, (list, tuple, set, frozenset, collections.deque, collections.OrderedDict)):
        items = list(obj)
    elif dataclasses.is_dataclass(obj):
        items = [getattr(obj, f.name) for f in dataclasses.fields(obj)]
    else:
        items = list(getattr(obj, "__dict__", {}).values())
    return any(holds(item, needle, seen, depth + 1) for item in items)


def routed(module: Any, revoked: set[str] | None = None, minutes: int = 0) -> tuple[Any, Table, GatedPort]:
    extra = {**EXTRA, "voice": {"stream_stt": "soniox", "stream_minutes_per_day": minutes}}
    adapter = test_adapter.new_adapter(module, extra)
    table, port = Table(), GatedPort()
    adapter.router.mint_port = port
    gone = set() if revoked is None else revoked
    adapter.router.bind(table, SCHEMA, None, gone.__contains__)  # type: ignore[arg-type]
    return adapter, table, port


async def answered(adapter: Any, port: GatedPort, frame: Any = SESSION) -> bool:
    """Route one voice.session; True when ``on_frame`` returned while the mint still waited."""
    on_frame = adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), frame)
    await asyncio.wait_for(on_frame, 2)  # a frame loop held by the mint would wait for the gate forever
    waiting = bool(adapter.router._tasks) and not port.open.is_set()
    port.open.set()
    await asyncio.gather(*adapter.router._tasks)
    return waiting


def test_a_voice_session_is_answered_in_its_own_task_with_one_live_voice_token(adapter_module, caplog):
    caplog.set_level(logging.DEBUG)
    adapter, table, port = routed(adapter_module)
    assert asyncio.run(answered(adapter, port)) is True  # the frame loop was not held by the mint
    [(to, text)] = table.sent
    frame = json.loads(text)
    assert to == DEV and frame["type"] == "voice.token" and frame["body"]["grant"]["token"] == KEY
    assert adapter.router._tasks == set() and not holds(adapter.router, KEY)  # nothing keeps the key
    assert KEY not in caplog.text


def test_the_grant_object_kept_anywhere_is_found_by_the_scan():
    kept = SimpleNamespace(voice=SimpleNamespace(last=Grant(KEY, "2026-11-04T03:00:57Z", 57)))
    assert holds(kept, KEY)  # the scan above can see a cached grant (its repr hides the key, the walk does not)


def test_a_revoked_device_is_closed_4403_and_gets_no_voice_token(adapter_module):
    adapter, table, port = routed(adapter_module, revoked={DEV})
    asyncio.run(answered(adapter, port))
    assert table.sent == [] and table.closed == [(DEV, 4403)] and port.requests == []


def test_without_the_revocation_check_a_voice_session_is_dropped_by_type(adapter_module, caplog):
    caplog.set_level(logging.DEBUG)
    adapter = test_adapter.new_adapter(adapter_module, EXTRA)
    table = Table()
    adapter.router.bind(table, SCHEMA)  # type: ignore[arg-type]
    asyncio.run(adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), SESSION))
    assert table.sent == [] and "voice.session frame not dispatched" in caplog.text


def test_an_answer_to_the_device_does_not_change_the_cap_of_the_next_key(adapter_module):
    adapter, table, port = routed(adapter_module)
    adapter.router.answer("glasses:assistant", "the answer", None)[-1](DEV, 1)
    follow = copy.deepcopy(SESSION)
    follow["body"]["followUp"] = True
    asyncio.run(answered(adapter, port, follow))
    assert [r.session_cap_s for r in port.requests] == [18000]


def test_a_msg_in_with_stt_is_a_plain_text_turn_and_audio_ms_goes_to_the_audit_line_only(adapter_module, caplog):
    caplog.set_level(logging.DEBUG)
    adapter, _table, _port = routed(adapter_module)
    seen: list[Any] = []

    async def spy(device_id: str, lanes: Any, frame: Any) -> str:
        seen.append((device_id, frame["body"]["text"]))
        return "spy"

    adapter.router.text.msg_in = spy
    sid = SESSION["body"]["sessionId"]
    frame = {**MSG_IN, "body": {**MSG_IN["body"], "stt": {"sessionId": sid, "provider": "soniox", "audioMs": 4200}}}
    asyncio.run(adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), frame))
    assert seen == [(DEV, MSG_IN["body"]["text"])]
    assert f"voice stt deviceId={DEV} sessionId={sid} audioMs=4200" in caplog.text
    assert MSG_IN["body"]["text"] not in caplog.text


def test_through_the_router_audio_ms_zero_refunds_no_minted_second(adapter_module):
    adapter, table, port = routed(adapter_module, minutes=1)

    async def text(device_id: str, lanes: Any, frame: Any) -> str:
        return "spy"

    adapter.router.text.msg_in = text
    sid = SESSION["body"]["sessionId"]
    msg_in = {**MSG_IN, "body": {**MSG_IN["body"], "stt": {"sessionId": sid, "provider": "soniox", "audioMs": 0}}}
    second = copy.deepcopy(SESSION)
    second["id"], second["body"]["sessionId"] = "01JABCDEFGHJKMNPQRSTVWXY98", "01JXYZ0123456789ABCDEFGHJM"

    async def scenario() -> None:
        await answered(adapter, port)
        await adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), msg_in)
        await answered(adapter, port, second)

    asyncio.run(scenario())
    bodies = [json.loads(text)["body"] for _to, text in table.sent]
    assert "grant" in bodies[0]
    assert bodies[1] == {"sessionId": second["body"]["sessionId"], "refused": {"reason": "cap_reached"}}
    assert len(port.requests) == 1


def files_holding(root: Path, needle: bytes, skip: Path) -> list[Path]:
    return [p for p in root.rglob("*") if p.is_file() and skip not in p.parents and needle in p.read_bytes()]


def test_end_to_end_the_key_reaches_the_phone_in_voice_token_only(adapter_module, tmp_path, caplog):
    caplog.set_level(logging.DEBUG)
    r = rig(adapter_module, tmp_path)
    (tmp_path / "mint").mkdir()
    mint_rig = make_rig(tmp_path / "mint", "201")
    r.adapter.settings = dataclasses.replace(r.adapter.settings, voice_stream_stt="soniox")
    r.adapter.router.mint_port = minter_for(mint_rig)

    async def scenario() -> dict[str, Any]:
        async with served(r) as port, aiohttp.ClientSession() as session, device(port, r, session, 0) as ws:
            await until_pong(ws, r.phone)
            await ws.send_str(json.dumps(SESSION))
            frame = await ws.receive_json(timeout=20)
            while frame["type"] != "voice.token":
                frame = await ws.receive_json(timeout=20)
            return frame

    frame = asyncio.run(scenario())
    grant = frame["body"]["grant"]
    assert grant["token"] == SENTINEL_KEY and grant["sessionCapS"] == 18000 and "seq" not in frame
    assert len(mint_rig.spawns()) == 1 and mint_lines(caplog)[0].startswith("minted ok http=201")
    assert SENTINEL_KEY not in caplog.text and not holds(r.adapter.router, SENTINEL_KEY)
    assert files_holding(tmp_path, SENTINEL_KEY.encode(), tmp_path / "mint") == []  # outbox, state dir, registry
