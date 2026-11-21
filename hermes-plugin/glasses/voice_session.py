# SPDX-License-Identifier: Apache-2.0
"""``voice.session`` -> ``voice.token`` (T1.165b; protocol/README.md "Voice path"), and the audit line of a ``msg.in``
with ``stt``. No I/O of its own: the mint policy (``glasses.stt.minter``), the live send, the close and the frame
stamp are injected (``VoicePorts``); ``glasses.adapter_router`` wires them.

Per ``voice.session`` of an authenticated device: ``Minter.mint`` (revocation, session id, ``not_configured``, daily
cap, then the mint port), then exactly one ``voice.token`` with the same ``sessionId`` and ``corr`` = the request's id:
a ``grant`` (provider, endpoint, the temporary key, the provider's ``expiresAt`` copied unchanged, the server-chosen
``sessionCapS``, the start config) or a ``refused{reason}``. A revoked device gets no frame: it is closed ``4403``. A
check or mint that raises, or a grant the codec refuses (an expiry outside the schema's date-time form), is
``refused{provider_error}``. The frame goes to the device's live connection only (no ``seq``, never outboxed).

The key lives only in the ``Grant`` and the frame built from it, both dropped when ``session`` returns; nothing here
keeps a reference, and logs carry the device id, the ``sessionId``, the outcome and the cap, never the key or a body.
``audit_stt`` logs a ``msg.in``'s ``stt`` block (``sessionId``, ``audioMs``): the phone's claim, logs only; the daily
cap never reads it. The text of the ``msg.in`` takes the normal text path (``glasses.inbound``).
"""

from __future__ import annotations

import logging
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Final

from .config_core import GlassesConfig
from .generated.protocol_types import MsgInFrame, VoiceSessionFrame, VoiceTokenBody, VoiceTokenFrame
from .stt import Refusal
from .stt.minter import Minted, Minter, MintPolicy, Revoked
from .stt.soniox_mint_worker import REGIONS

logger = logging.getLogger(__name__)

PROVIDER: Final = "soniox"
MODEL: Final = "stt-rt-v6"


@dataclass(frozen=True)
class VoicePorts:
    """``send(device_id, frame)`` encodes and queues on the live connection (False: none; raises: unencodable),
    ``close_revoked(device_id)`` closes it ``4403``, ``stamp()`` gives a new frame id and the time."""

    send: Callable[[str, VoiceTokenFrame], bool]
    close_revoked: Callable[[str], Awaitable[object]]
    stamp: Callable[[], tuple[str, str]]


def policy(cfg: GlassesConfig) -> MintPolicy:
    """The mint policy of the ``voice`` settings: TTL, the daily cap in seconds, streaming on or off."""
    return MintPolicy(cfg.voice_token_ttl_s, cfg.voice_stream_minutes_per_day * 60, cfg.voice_stream_stt == PROVIDER)


def stream_endpoint(region: str) -> str:
    """The real-time stream URL of ``region`` (a ``voice.region`` name) from the one table
    ``stt.soniox_mint_worker.REGIONS``, which also holds the mint URL of the SAME region. The phone connects only to a
    host its talking module declares, whatever this says (protocol README)."""
    return REGIONS[region].stream_url


class VoiceSessions:
    def __init__(self, minter: Minter, ports: VoicePorts, endpoint: str) -> None:
        self._minter, self._ports, self._endpoint = minter, ports, endpoint

    async def session(self, device_id: str, frame: VoiceSessionFrame) -> str:
        """Answer one ``voice.session``; the outcome for the audit line (``granted``, a reason, ``revoked``)."""
        sid = frame["body"]["sessionId"]
        try:
            result = await self._minter.mint(device_id, sid, frame["body"].get("followUp") is True)
        except Exception as exc:  # noqa: BLE001 - a failed check or port never yields a key; the type only
            logger.warning("voice.session mint failed (%s)", type(exc).__name__)
            result = Refusal("provider_error")
        if isinstance(result, Revoked):
            _audit(device_id, sid, "revoked")
            await self._ports.close_revoked(device_id)
            return "revoked"
        outcome = self._answer(device_id, frame, result)
        _audit(device_id, sid, outcome, result.session_cap_s if isinstance(result, Minted) else 0)
        return outcome

    def _answer(self, device_id: str, request: VoiceSessionFrame, result: Minted | Refusal) -> str:
        sid = request["body"]["sessionId"]
        if isinstance(result, Minted):
            try:
                return self._send(device_id, request, _grant_body(sid, result, self._endpoint), "granted")
            except Exception as exc:  # noqa: BLE001 - the codec refused the grant (no field value in its text)
                logger.warning("voice.token grant not encodable (%s)", type(exc).__name__)
                result = Refusal("provider_error")
        return self._send(device_id, request, {"sessionId": sid, "refused": {"reason": result.reason}}, result.reason)

    def _send(self, device_id: str, request: VoiceSessionFrame, body: VoiceTokenBody, outcome: str) -> str:
        frame_id, ts = self._ports.stamp()
        frame: VoiceTokenFrame = {"v": 1, "id": frame_id, "type": "voice.token", "ts": ts, "body": body}
        frame["corr"] = request["id"]
        return outcome if self._ports.send(device_id, frame) else f"{outcome} not sent"


def _grant_body(sid: str, minted: Minted, endpoint: str) -> VoiceTokenBody:
    grant = minted.grant
    return {
        "sessionId": sid,
        "grant": {
            "provider": PROVIDER,
            "endpoint": endpoint,
            "token": grant.api_key,
            "expiresAt": grant.expires_at,  # the provider's expiry, copied: never now + TTL (it enforces the lifetime)
            "sessionCapS": minted.session_cap_s,
            "config": {"model": MODEL, "endpointDetection": True},
        },
    }


def _audit(device_id: str, sid: str, outcome: str, cap_s: int = 0) -> None:
    logger.info("voice.token deviceId=%s sessionId=%s outcome=%s capS=%d", device_id, sid, outcome, cap_s)


def audit_stt(device_id: str, frame: MsgInFrame) -> None:
    """One audit line for a ``msg.in`` with ``stt``: device, session id, audio ms (the phone's claim), no text."""
    stt = frame["body"].get("stt")
    if stt is not None:
        logger.info("voice stt deviceId=%s sessionId=%s audioMs=%d", device_id, stt["sessionId"], stt["audioMs"])
