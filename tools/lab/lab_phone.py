# SPDX-License-Identifier: Apache-2.0
"""Fake phone for the lab clean install: one protocol session over the TLS edge stand-in on loopback.

Connects to ``wss://127.0.0.1:PORT/ws`` with the device certificate and the device token (read from a file, never
argv), sends ``hello`` and checks the ``welcome`` (the registered device id, the lane), sends one ``msg.in`` on LANE and
waits for the ``msg.out`` on ``glasses:<LANE>`` whose text starts with EXPECT, then acks it. Prints one
``PASS <step>`` line per step; the first failure prints ``FAIL <step>: <reason>`` and exits 1. Run with the pinned
Hermes venv (aiohttp).

Usage: ``lab_phone.py PORT PHONE_DIR DEVICE_ID LANE EXPECT TIMEOUT_S``.
"""

from __future__ import annotations

import asyncio
import json
import secrets
import ssl
import sys
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import aiohttp

CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"


class StepFailed(Exception):
    pass


def say(line: str) -> None:
    sys.stdout.write(line + "\n")
    sys.stdout.flush()


def frame(kind: str, body: dict[str, Any], **extra: Any) -> str:
    ulid = secrets.choice("01234567") + "".join(secrets.choice(CROCKFORD) for _ in range(25))
    ts = datetime.now(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
    return json.dumps({"v": 1, "id": ulid, "type": kind, "ts": ts, "body": body, **extra})


async def until(ws: aiohttp.ClientWebSocketResponse, kind: str, timeout: float) -> dict[str, Any]:
    """The next frame of type *kind*; other frames (agent.status, card.state, ...) are skipped."""
    async with asyncio.timeout(timeout):
        while True:
            msg = await ws.receive()
            if msg.type != aiohttp.WSMsgType.TEXT:
                raise StepFailed(f"socket {msg.type.name} code={ws.close_code} while waiting for {kind}")
            doc: dict[str, Any] = json.loads(msg.data)
            if doc.get("type") == "error":
                raise StepFailed(f"error frame code={doc.get('body', {}).get('code')}")
            if doc.get("type") == kind:
                return doc


def hello() -> str:
    body = {"appVersion": "0.0.0-lab", "protocol": 1, "lastAckedSeq": 0, "manifestHash": "sha256:" + "0" * 64}
    return frame("hello", {**body, "glasses": {"model": "G2", "fw": "0.0.0"}})


async def answer(ws: aiohttp.ClientWebSocketResponse, lane: str, expect: str, timeout: float) -> dict[str, Any]:
    """The ``msg.out`` on ``glasses:<lane>`` whose text starts with *expect*; every other ``msg.out`` before it (a
    Hermes notice such as the home-channel hint) is printed as a NOTE line and skipped."""
    async with asyncio.timeout(timeout):
        while True:
            out = await until(ws, "msg.out", timeout)
            body = out["body"]
            text = str(body.get("text", ""))
            if body.get("chatId") == f"glasses:{lane}" and text.startswith(expect):
                return out
            say(f"NOTE msg.out kind={body.get('kind')} chatId={body.get('chatId')} text={text[:50]!r}")


async def session(args: list[str]) -> None:
    port, phone, device_id, lane, expect, timeout = args
    ctx = ssl.create_default_context(cafile=str(Path(phone) / "edge-ca.pem"))
    ctx.load_cert_chain(str(Path(phone) / "device.pem"), str(Path(phone) / "device.key"))
    token = (Path(phone) / "token").read_text("ascii").strip()
    headers = {"Authorization": f"Bearer {token}"}
    async with aiohttp.ClientSession() as http:
        try:
            ws = await http.ws_connect(f"wss://127.0.0.1:{port}/ws", ssl=ctx, headers=headers, heartbeat=None)
        except aiohttp.WSServerHandshakeError as exc:
            raise StepFailed(f"upgrade refused http={exc.status}") from None
        say("PASS phone-upgrade (mTLS edge, bearer token, /ws)")
        async with ws:
            await ws.send_str(hello())
            welcome = (await until(ws, "welcome", 15))["body"]
            if welcome.get("deviceId") != device_id or lane not in welcome.get("lanes", []):
                raise StepFailed("welcome names another device or lacks the lane")
            say(f"PASS phone-handshake (welcome deviceId ok, lanes={welcome.get('lanes')})")
            await ws.send_str(frame("msg.in", {"text": "lab smoke ping", "origin": "typed"}, lane=lane))
            out = await answer(ws, lane, expect, float(timeout))
            body = out["body"]
            say(f"PASS round-trip (msg.out seq={out.get('seq')} text={str(body.get('text'))[:60]!r})")
            await ws.send_str(frame("ack", {"upToSeq": out["seq"]}))
            say("PASS phone-ack")


def main() -> int:
    if len(sys.argv) != 7:
        sys.exit("usage: lab_phone.py PORT PHONE_DIR DEVICE_ID LANE EXPECT TIMEOUT_S")
    try:
        asyncio.run(session(sys.argv[1:]))
    except (StepFailed, TimeoutError, OSError, aiohttp.ClientError) as exc:
        say(f"FAIL phone: {type(exc).__name__}: {exc}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
