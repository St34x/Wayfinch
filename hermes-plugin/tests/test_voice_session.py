# SPDX-License-Identifier: Apache-2.0
"""``voice.session`` -> ``voice.token`` over a fake mint port: the grant frame, every refusal, the repeated session id,
revocation (a 4403 close, no frame), the minted-time cap against ``stt.audioMs``, audit lines and the key canary."""

from __future__ import annotations

import asyncio
import copy
import json
import logging
from typing import Any

import pytest
from server_helpers import MSG_IN, PROTOCOL, SCHEMA

from glasses import voice_session
from glasses.config import load
from glasses.envelope_encode import encode
from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt.minter import Minter
from glasses.voice_session import MODEL, VoicePorts, VoiceSessions, stream_endpoint

DEV = "0123456789abcdef"
KEY = "canary" + "-temp-key-" + "a4c2e6f8b1d3" * 2  # built at run time: a canary, not a secret
EXPIRES = "2026-11-04T03:00:57.250Z"  # the provider's instant (now + 57 s in the fake's world)
NOW = 1_793_761_200.0  # 2026-11-04T03:00:00Z
SESSION = json.loads((PROTOCOL / "fixtures" / "valid" / "voice.session.json").read_text(encoding="utf-8"))
FOLLOW_UP = json.loads((PROTOCOL / "fixtures" / "valid" / "voice.session-follow-up.json").read_text(encoding="utf-8"))
SID = SESSION["body"]["sessionId"]


class Port:
    def __init__(self, answer: Grant | Refusal | None = None) -> None:
        self.answer = answer or Grant(KEY, EXPIRES, 57)
        self.requests: list[MintRequest] = []

    async def mint(self, request: MintRequest) -> Grant | Refusal:
        self.requests.append(request)
        return self.answer


class Rig:
    def __init__(self, voice: dict[str, Any] | None = None, port: Port | None = None) -> None:
        self.cfg = load({"voice": {"stream_stt": "soniox", **(voice or {})}})
        self.port, self.revoked, self.sent, self.closed = port or Port(), set[str](), list[str](), list[str]()
        self.n = 0
        minter = Minter(self.port, self.is_revoked, voice_session.policy(self.cfg), lambda: NOW)
        endpoint = stream_endpoint(self.cfg.voice_region)
        self.voice = VoiceSessions(minter, VoicePorts(self.send, self.close, self.stamp), endpoint)

    def is_revoked(self, device_id: str) -> bool:
        return device_id in self.revoked

    def send(self, device_id: str, frame: Any) -> bool:
        self.sent.append(encode(frame, SCHEMA))  # the adapter's port encodes the same way
        return True

    async def close(self, device_id: str) -> None:
        self.closed.append(device_id)

    def stamp(self) -> tuple[str, str]:
        self.n += 1
        return f"01JAAAAAAAAAAAAAAAAAAAA{self.n:03d}", "2026-11-04T03:00:00Z"

    def run(self, frame: Any = SESSION, device: str = DEV) -> str:
        return asyncio.run(self.voice.session(device, frame))

    def frames(self) -> list[dict[str, Any]]:
        return [json.loads(text) for text in self.sent]


def again(frame: Any, frame_id: str = "01JABCDEFGHJKMNPQRSTVWXY99", session_id: str | None = None) -> Any:
    out = copy.deepcopy(frame)
    out["id"] = frame_id
    if session_id:
        out["body"]["sessionId"] = session_id
    return out


def test_a_grant_is_one_voice_token_with_the_providers_expiry_unchanged_and_the_servers_cap():
    rig = Rig()
    assert rig.run() == "granted"
    [frame] = rig.frames()
    assert frame["type"] == "voice.token" and "seq" not in frame and frame["corr"] == SESSION["id"]
    assert frame["body"] == {
        "sessionId": SID,
        "grant": {
            "provider": "soniox",
            "endpoint": stream_endpoint("us"),  # the default region
            "token": KEY,
            "expiresAt": EXPIRES,  # copied, never now + token_ttl_s
            "sessionCapS": 18000,
            "config": {"model": MODEL, "endpointDetection": True},
        },
    }
    assert [(r.session_id, r.ttl_s, r.session_cap_s) for r in rig.port.requests] == [(SID, 60, 18000)]


def test_the_grant_names_the_v6_real_time_model_and_nothing_else_is_sent():
    rig = Rig()
    rig.run()
    [frame] = rig.frames()
    assert MODEL == "stt-rt-v6"
    assert frame["body"]["grant"]["config"] == {"model": "stt-rt-v6", "endpointDetection": True}


def test_the_configured_ttl_goes_to_the_mint():
    rig = Rig({"token_ttl_s": 30})
    rig.run()
    assert [r.ttl_s for r in rig.port.requests] == [30]


def test_a_follow_up_and_a_first_capture_get_the_same_provider_maximum():
    rig = Rig()
    rig.run(FOLLOW_UP)
    assert rig.frames()[-1]["body"]["grant"]["sessionCapS"] == 18000  # the phone's flag changes nothing
    rig.run(again(SESSION, session_id="01JXYZ0123456789ABCDEFGHJM"))
    assert rig.frames()[-1]["body"]["grant"]["sessionCapS"] == 18000


@pytest.mark.parametrize(
    ("voice", "answer", "reason"),
    [
        ({"stream_stt": ""}, None, "not_configured"),
        ({}, Refusal("provider_error"), "provider_error"),
        ({}, Refusal("rate_limited"), "rate_limited"),
        ({}, Refusal("not_configured"), "not_configured"),
    ],
)
def test_each_refusal_is_one_voice_token_with_its_reason_and_charges_nothing(voice, answer, reason):
    rig = Rig(voice, Port(answer))
    assert rig.run() == reason
    assert [f["body"] for f in rig.frames()] == [{"sessionId": SID, "refused": {"reason": reason}}]
    assert rig.voice._minter.used_seconds(DEV) == 0
    assert len(rig.port.requests) == (0 if voice else 1)  # not_configured is decided before any mint


def test_a_repeated_session_id_under_a_new_frame_id_is_session_used_and_mints_nothing():
    rig = Rig()
    rig.run()
    assert rig.run(again(SESSION)) == "session_used"
    second = rig.frames()[1]
    assert second["corr"] == "01JABCDEFGHJKMNPQRSTVWXY99"
    assert second["body"] == {"sessionId": SID, "refused": {"reason": "session_used"}}
    assert len(rig.port.requests) == 1 and rig.voice._minter.used_seconds(DEV) == 18000


def test_the_daily_cap_counts_minted_seconds_and_audio_ms_zero_refunds_nothing(caplog):
    caplog.set_level(logging.INFO)
    rig = Rig({"stream_minutes_per_day": 1})
    assert rig.run() == "granted"
    voice_session.audit_stt(DEV, {**MSG_IN, "body": {**MSG_IN["body"], "stt": stt(SID, 0)}})
    assert rig.run(again(SESSION, session_id="01JXYZ0123456789ABCDEFGHJM")) == "cap_reached"
    assert rig.frames()[-1]["body"]["refused"] == {"reason": "cap_reached"}
    assert "audioMs=0" in caplog.text


def test_a_long_audio_claim_does_not_raise_the_charge():
    rig = Rig({"stream_minutes_per_day": 2})
    rig.run()
    voice_session.audit_stt(DEV, {**MSG_IN, "body": {**MSG_IN["body"], "stt": stt(SID, 60000)}})
    assert rig.voice._minter.used_seconds(DEV) == 60  # one metered key, whatever audio the phone claims


def test_a_revoked_device_gets_no_frame_no_mint_and_a_4403_close(caplog):
    caplog.set_level(logging.INFO)
    rig = Rig()
    rig.run()
    rig.revoked.add(DEV)
    assert rig.run(again(SESSION, session_id="01JXYZ0123456789ABCDEFGHJM")) == "revoked"
    assert len(rig.sent) == 1 and len(rig.port.requests) == 1 and rig.closed == [DEV]
    assert f"voice.token deviceId={DEV} sessionId=01JXYZ0123456789ABCDEFGHJM outcome=revoked" in caplog.text


def test_a_failing_revocation_check_refuses_provider_error_without_a_mint():
    rig = Rig()

    def unreadable(_device: str) -> bool:
        raise OSError("registry changed and could not be read")

    rig.voice._minter._is_revoked = unreadable  # type: ignore[method-assign]
    assert rig.run() == "provider_error"
    assert rig.port.requests == [] and rig.frames()[0]["body"]["refused"] == {"reason": "provider_error"}


def test_a_grant_the_schema_refuses_becomes_provider_error_and_the_key_is_not_logged(caplog):
    caplog.set_level(logging.DEBUG)
    rig = Rig(port=Port(Grant(KEY, "2026-11-04 03:00:57+00:00", 57)))  # fromisoformat takes it, the schema not
    assert rig.run() == "provider_error"
    assert [f["body"] for f in rig.frames()] == [{"sessionId": SID, "refused": {"reason": "provider_error"}}]
    assert KEY not in caplog.text


def stt(session_id: str, audio_ms: int) -> dict[str, Any]:
    return {"sessionId": session_id, "provider": "soniox", "audioMs": audio_ms}
