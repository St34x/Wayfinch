# SPDX-License-Identifier: Apache-2.0
"""``voice.session`` over the real WS server and the real mint adapter (fake ``connect`` child): a repeat on the wire,
frames the phone must not send or may not shape freely, and what the child is asked to mint."""

from __future__ import annotations

import asyncio
import copy
import dataclasses
import json
from typing import Any

import aiohttp
from fakes.fake_soniox_auth import SENTINEL_KEY
from outbox_session_helpers import device, rig, served, until_pong
from server_helpers import PROTOCOL
from stt_mint_helpers import make_rig, minter_for

import test_adapter

adapter_module = test_adapter.adapter_module  # the fixture of test_adapter, used by name as a test argument
SESSION = json.loads((PROTOCOL / "fixtures" / "valid" / "voice.session.json").read_text(encoding="utf-8"))
TOKEN = json.loads((PROTOCOL / "fixtures" / "valid" / "voice.token.json").read_text(encoding="utf-8"))
SID = SESSION["body"]["sessionId"]


def variant(frame_id: str, **body: Any) -> dict[str, Any]:
    out = copy.deepcopy(SESSION)
    out["id"] = frame_id
    out["body"].update(body)
    return out


async def drain(ws: aiohttp.ClientWebSocketResponse, seconds: float = 1.5) -> list[dict[str, Any]]:
    """Every JSON frame that arrives within *seconds* (pongs and the like included)."""
    frames: list[dict[str, Any]] = []
    loop = asyncio.get_running_loop()
    end = loop.time() + seconds
    while (left := end - loop.time()) > 0:
        try:
            message = await ws.receive(timeout=left)
        except TimeoutError:
            break
        if message.type != aiohttp.WSMsgType.TEXT:
            break
        frames.append(json.loads(message.data))
    return frames


def run_wire(adapter_module, tmp_path, sends: list[Any], scenario: str = "201") -> tuple[list[dict[str, Any]], Any]:
    r = rig(adapter_module, tmp_path)
    (tmp_path / "mint").mkdir()
    mint_rig = make_rig(tmp_path / "mint", scenario)
    r.adapter.settings = dataclasses.replace(r.adapter.settings, voice_stream_stt="soniox")
    r.adapter.router.mint_port = minter_for(mint_rig)

    async def scenario_() -> list[dict[str, Any]]:
        async with served(r) as port, aiohttp.ClientSession() as session, device(port, r, session, 0) as ws:
            await until_pong(ws, r.phone)
            for frame in sends:
                await ws.send_str(frame if isinstance(frame, str) else json.dumps(frame))
                await asyncio.sleep(0.3)
            return await drain(ws, 4.0)

    return asyncio.run(scenario_()), mint_rig


def tokens(frames: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return [f for f in frames if f["type"] == "voice.token"]


def test_the_same_session_id_sent_twice_on_the_wire_gets_one_key_and_session_used(adapter_module, tmp_path):
    frames, mint_rig = run_wire(adapter_module, tmp_path, [SESSION, variant("01JABCDEFGHJKMNPQRSTVWXY99")])
    first, second = tokens(frames)
    assert first["body"]["grant"]["token"] == SENTINEL_KEY and first["corr"] == SESSION["id"]
    assert second["body"] == {"sessionId": SID, "refused": {"reason": "session_used"}}
    assert second["corr"] == "01JABCDEFGHJKMNPQRSTVWXY99" and len(mint_rig.spawns()) == 1


def test_a_replayed_frame_with_the_same_frame_id_never_mints_a_second_key(adapter_module, tmp_path):
    frames, mint_rig = run_wire(adapter_module, tmp_path, [SESSION, SESSION])
    assert len(mint_rig.spawns()) == 1
    assert sum("grant" in f["body"] for f in tokens(frames)) == 1  # a second answer, if any, is a refusal


def test_a_malformed_voice_session_mints_nothing_and_gets_no_token(adapter_module, tmp_path):
    bad = [
        variant("01JABCDEFGHJKMNPQRSTVWXY91", sessionId="not-a-ulid"),
        variant("01JABCDEFGHJKMNPQRSTVWXY92", sessionId=SID.lower()),
        variant("01JABCDEFGHJKMNPQRSTVWXY93", followUp="yes"),
        variant("01JABCDEFGHJKMNPQRSTVWXY94", ttl=3600),  # a field the phone has no say in
        variant("01JABCDEFGHJKMNPQRSTVWXY95", sessionCapS=600),
        '{"v":1,"type":"voice.session","id":"x"',
    ]
    frames, mint_rig = run_wire(adapter_module, tmp_path, bad)
    assert tokens(frames) == [] and mint_rig.spawns() == []


def test_a_voice_token_sent_by_the_phone_is_not_answered_or_relayed(adapter_module, tmp_path):
    frames, mint_rig = run_wire(adapter_module, tmp_path, [TOKEN])
    assert tokens(frames) == [] and mint_rig.spawns() == []


def test_the_mint_asks_for_the_servers_cap_and_the_configured_ttl_not_the_phones(adapter_module, tmp_path):
    forged = variant("01JABCDEFGHJKMNPQRSTVWXY96", followUp=True)  # claims a follow-up, no answer was ever sent
    frames, mint_rig = run_wire(adapter_module, tmp_path, [forged])
    [token] = tokens(frames)
    assert token["body"]["grant"]["sessionCapS"] == 18000
    [sent] = mint_rig.requests(0)
    assert sent["body"]["max_session_duration_seconds"] == 18000 and sent["body"]["expires_in_seconds"] == 60
    assert sent["body"]["client_reference_id"] == SID and len(mint_rig.spawns()) == 1


def test_a_provider_failure_on_the_wire_is_refused_provider_error_and_the_id_stays_burnt(adapter_module, tmp_path):
    frames, mint_rig = run_wire(adapter_module, tmp_path, [SESSION, variant("01JABCDEFGHJKMNPQRSTVWXY97")], "500")
    first, second = tokens(frames)
    assert first["body"] == {"sessionId": SID, "refused": {"reason": "provider_error"}}
    assert second["body"] == {"sessionId": SID, "refused": {"reason": "session_used"}}
    assert SENTINEL_KEY not in json.dumps(frames)
