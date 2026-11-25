# SPDX-License-Identifier: Apache-2.0
"""Fake phone for the lab clean install: protocol sessions over the TLS edge stand-in on loopback.

Connects to ``wss://127.0.0.1:PORT/ws`` with the device certificate and the device token (read from a file, never
argv), sends ``hello`` and checks the ``welcome`` (the registered device id, the lane). Prints one ``PASS <step>``
line per step; the first failure prints ``FAIL <step>: <reason>`` and exits 1. Run with the pinned Hermes venv
(aiohttp). Modes (``--mode``):

- ``basic`` (default): one ``msg.in`` on LANE, the ``msg.out`` on ``glasses:<LANE>`` whose text starts with EXPECT
  and holds the sent text, then ``ack``.
- ``populate`` (the live tree of an upgrade run): the same round trip WITHOUT the ``ack``, so the outbox keeps it.
- ``smoke``: ``hello`` at ``--protocol`` (default 5); with ``--replay`` first the unacked answer of the populate
  session (the outbox survived the swap); the round trip; ``POST /files/`` of ``--file`` (the ``201`` names its size
  and sha256), a ``msg.in`` with that ``fileId``; a ``msg.in`` ``MEDIA:<file>`` (the mock LLM echoes it, so Hermes
  sends that file) whose ``msg.out.file`` is fetched with ``GET /files/<fileId>`` (same sha256); a ``msg.in`` with
  ``replyTo`` quoting ``lab quote <tag>``; ``reply.channel.set`` of ``--channel`` (the pushed ``reply.channel`` names
  it; ``--channel-file`` is a regular file, mode 0600, exactly one key ``platform``); then ``ack`` of the last seq.

Usage: ``lab_phone.py PORT PHONE_DIR DEVICE_ID LANE EXPECT TIMEOUT_S [--mode M] [--tag T] [--protocol N]
[--replay] [--file PATH] [--channel NAME] [--channel-file PATH]``.
"""

from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import os
import secrets
import ssl
import stat
import sys
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from urllib.parse import quote

import aiohttp

CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
_WS = aiohttp.ClientWebSocketResponse


class StepFailed(Exception):
    pass


def say(line: str) -> None:
    sys.stdout.write(line + "\n")
    sys.stdout.flush()


def _ulid() -> str:
    return secrets.choice("01234567") + "".join(secrets.choice(CROCKFORD) for _ in range(25))


def frame(kind: str, body: dict[str, Any], **extra: Any) -> str:
    ts = datetime.now(UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
    return json.dumps({"v": 1, "id": _ulid(), "type": kind, "ts": ts, "body": body, **extra})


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


def _hello(protocol: int = 1) -> str:
    body = {"appVersion": "0.0.0-lab", "protocol": protocol, "lastAckedSeq": 0, "manifestHash": "sha256:" + "0" * 64}
    return frame("hello", {**body, "glasses": {"model": "G2", "fw": "0.0.0"}})


_Match = Callable[[dict[str, Any]], bool]


async def _answer(ws: _WS, lane: str, match: _Match, timeout: float) -> dict[str, Any]:
    """The ``msg.out`` on ``glasses:<lane>`` whose body *match* takes; every other ``msg.out`` before it (a Hermes
    notice such as the home-channel hint) is printed as a NOTE line and skipped."""
    async with asyncio.timeout(timeout):
        while True:
            out = await until(ws, "msg.out", timeout)
            body = out["body"]
            if body.get("chatId") == f"glasses:{lane}" and match(body):
                return out
            text = str(body.get("text", ""))
            say(f"NOTE msg.out seq={out.get('seq')} kind={body.get('kind')} chatId={body.get('chatId')} {text[:50]!r}")


def _text_match(expect: str, *parts: str) -> _Match:
    """A ``msg.out`` text that starts with *expect* and holds every one of *parts*."""
    return lambda body: str(body.get("text", "")).startswith(expect) and all(p in str(body["text"]) for p in parts)


@dataclass
class _Phone:
    """One session's settings and its HTTP side (the same mTLS edge and bearer token as the WebSocket)."""

    args: argparse.Namespace
    ctx: ssl.SSLContext
    headers: dict[str, str]
    last_seq: int = 0


def _seen(phone: _Phone, out: dict[str, Any]) -> dict[str, Any]:
    phone.last_seq = max(phone.last_seq, int(out.get("seq") or 0))
    return out


async def _http(phone: _Phone, method: str, path: str, data: bytes | None = None, **extra: str) -> tuple[int, bytes]:
    # one request per connection: the edge stand-in rewrites one request head per connection
    connector = aiohttp.TCPConnector(ssl=phone.ctx, force_close=True)
    url = f"https://127.0.0.1:{phone.args.port}{path}"
    async with (
        aiohttp.ClientSession(connector=connector) as http,
        http.request(method, url, data=data, headers={**phone.headers, **extra}) as resp,
    ):
        return resp.status, await resp.read()


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


async def _round_trip(ws: _WS, phone: _Phone, word: str, ack: bool) -> None:
    a = phone.args
    text = f"lab {word} ping {a.tag}".strip()
    await ws.send_str(frame("msg.in", {"text": text, "origin": "typed"}, lane=a.lane))
    out = _seen(phone, await _answer(ws, a.lane, _text_match(a.expect, text), a.timeout))
    say(f"PASS round-trip (msg.out seq={out.get('seq')} text={str(out['body'].get('text'))[:60]!r})")
    if ack:
        await ws.send_str(frame("ack", {"upToSeq": out["seq"]}))
        say("PASS phone-ack")


async def _upload(ws: _WS, phone: _Phone, data: bytes) -> None:
    a = phone.args
    head = {
        "X-Upload-Id": _ulid(),
        "X-File-Name": quote(Path(a.file).name, safe=""),
        "Content-Type": "application/octet-stream",
    }
    status, raw = await _http(phone, "POST", "/files/", data, **head)
    if status != 201:
        raise StepFailed(f"POST /files/ http={status} body={raw[:80]!r}")
    doc = json.loads(raw)
    if doc.get("sha256") != _sha(data) or doc.get("size") != len(data):
        raise StepFailed(f"POST /files/ stored size={doc.get('size')} sha256={doc.get('sha256')}")
    say(f"PASS upload (POST /files/ 201, {len(data)} bytes, sha256 ok, kind={doc.get('kind')})")
    body = {"text": f"lab file {a.tag}", "origin": "typed", "attachments": [{"fileId": doc["fileId"]}]}
    await ws.send_str(frame("msg.in", body, lane=a.lane))
    out = _seen(phone, await _answer(ws, a.lane, _text_match(a.expect), a.timeout))
    say(f"PASS upload-handed-on (msg.in attachments taken, msg.out seq={out.get('seq')})")


async def _download(ws: _WS, phone: _Phone, data: bytes) -> None:
    a = phone.args
    await ws.send_str(frame("msg.in", {"text": f"MEDIA:{a.file}", "origin": "typed"}, lane=a.lane))
    out = _seen(phone, await _answer(ws, a.lane, lambda body: "file" in body, a.timeout))
    file = out["body"]["file"]
    status, raw = await _http(phone, "GET", f"/files/{file['fileId']}")
    if status != 200 or _sha(raw) != _sha(data):
        raise StepFailed(f"GET /files/<fileId> http={status}, {len(raw)} bytes, not the uploaded bytes")
    say(f"PASS download (msg.out.file size={file.get('size')} kind={file.get('kind')}, GET 200, sha256 = upload)")


async def _reply_to(ws: _WS, phone: _Phone) -> None:
    a = phone.args
    quoted = f"lab quote {a.tag}"
    reply = {"id": _ulid(), "author": "agent", "kind": "text", "text": quoted}
    body: dict[str, Any] = {"text": f"lab reply {a.tag}", "origin": "typed", "replyTo": reply}
    await ws.send_str(frame("msg.in", body, lane=a.lane))
    out = _seen(phone, await _answer(ws, a.lane, _text_match(a.expect, quoted), a.timeout))
    say(f"PASS reply-to (msg.out seq={out.get('seq')} echoes the quote)")


def _check_choice_file(path: Path, channel: str) -> None:
    st = os.stat(path, follow_symlinks=False)
    if not stat.S_ISREG(st.st_mode) or stat.S_IMODE(st.st_mode) != 0o600:
        raise StepFailed(f"{path.name} is not a regular 0600 file (mode {stat.S_IMODE(st.st_mode):o})")
    doc = json.loads(path.read_text("utf-8"))
    if doc != {"platform": channel}:
        raise StepFailed(f"{path.name} holds keys {sorted(doc)}, not exactly platform={channel}")


async def _reply_channel(ws: _WS, phone: _Phone) -> None:
    a = phone.args
    await ws.send_str(frame("reply.channel.set", {"platform": a.channel}))
    async with asyncio.timeout(a.timeout):
        while (await until(ws, "reply.channel", a.timeout))["body"].get("current") != a.channel:
            continue
    _check_choice_file(Path(a.channel_file), a.channel)
    say(f"PASS reply-channel (set {a.channel}, pushed back, {Path(a.channel_file).name} 0600 with one key)")


async def _smoke(ws: _WS, phone: _Phone) -> None:
    a = phone.args
    if a.replay:
        out = _seen(phone, await _answer(ws, a.lane, _text_match(a.expect, f"lab populate ping {a.tag}"), a.timeout))
        say(f"PASS outbox-replay (the live tree's unacked answer, seq={out.get('seq')})")
    await _round_trip(ws, phone, "smoke", False)
    data = Path(a.file).read_bytes()
    await _upload(ws, phone, data)
    await _download(ws, phone, data)
    await _reply_to(ws, phone)
    await _reply_channel(ws, phone)
    await ws.send_str(frame("ack", {"upToSeq": phone.last_seq}))
    say(f"PASS phone-ack (upToSeq={phone.last_seq})")


async def _session(a: argparse.Namespace) -> None:
    ctx = ssl.create_default_context(cafile=str(Path(a.phone) / "edge-ca.pem"))
    ctx.load_cert_chain(str(Path(a.phone) / "device.pem"), str(Path(a.phone) / "device.key"))
    token = (Path(a.phone) / "token").read_text("ascii").strip()
    phone = _Phone(a, ctx, {"Authorization": f"Bearer {token}"})
    async with aiohttp.ClientSession() as http:
        try:
            ws = await http.ws_connect(f"wss://127.0.0.1:{a.port}/ws", ssl=ctx, headers=phone.headers, heartbeat=None)
        except aiohttp.WSServerHandshakeError as exc:
            raise StepFailed(f"upgrade refused http={exc.status}") from None
        say("PASS phone-upgrade (mTLS edge, bearer token, /ws)")
        async with ws:
            await ws.send_str(_hello(a.protocol))
            welcome = (await until(ws, "welcome", 15))["body"]
            if welcome.get("deviceId") != a.device_id or a.lane not in welcome.get("lanes", []):
                raise StepFailed("welcome names another device or lacks the lane")
            limits = sorted(welcome.get("limits", {}))
            say(f"PASS phone-handshake (protocol {a.protocol}, lanes={welcome.get('lanes')}, limits={limits})")
            if a.mode == "smoke":
                await _smoke(ws, phone)
            else:
                await _round_trip(ws, phone, "populate" if a.mode == "populate" else "smoke", a.mode == "basic")


def _args(argv: list[str]) -> argparse.Namespace:
    p = argparse.ArgumentParser(prog="lab_phone.py")
    for name in ("port", "phone", "device_id", "lane", "expect"):
        p.add_argument(name)
    p.add_argument("timeout", type=float)
    p.add_argument("--mode", choices=("basic", "populate", "smoke"), default="basic")
    p.add_argument("--tag", default="")
    p.add_argument("--protocol", type=int, default=None)
    p.add_argument("--replay", action="store_true")
    p.add_argument("--file", default="")
    p.add_argument("--channel", default="")
    p.add_argument("--channel-file", default="")
    a = p.parse_args(argv)
    if a.protocol is None:
        a.protocol = 5 if a.mode == "smoke" else 1
    if a.mode == "smoke" and not (a.file and a.channel and a.channel_file):
        p.error("--mode smoke needs --file, --channel and --channel-file")
    return a


def main() -> int:
    a = _args(sys.argv[1:])
    try:
        asyncio.run(_session(a))
    except (StepFailed, TimeoutError, OSError, ValueError, KeyError, aiohttp.ClientError) as exc:
        say(f"FAIL phone: {type(exc).__name__}: {exc}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
