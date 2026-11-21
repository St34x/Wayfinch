# SPDX-License-Identifier: Apache-2.0
"""Scripted stand-in for the Soniox temporary-key endpoint: an ``opener`` for ``soniox_mint_worker.run`` (no network).

Each call takes the next step of the script (the last step repeats): ``201`` (a grant with ``SENTINEL_KEY``, expiry
now + ``ttl_s``), ``201-past`` (expiry in the past), ``201-space`` (a key with a space), ``201-big`` (a 5000-character
key), ``201-garbage`` (a body that is not JSON), ``401``, ``500``, ``neterr`` (a network error) and ``hang`` (sleeps).
Every request is recorded (method, URL, headers, decoded JSON body).
"""

from __future__ import annotations

import io
import json
import time
import urllib.error
import urllib.request
from datetime import UTC, datetime, timedelta
from typing import Any

# Built at run time so no key-like literal sits in the tree; a canary, not a secret.
SENTINEL_KEY = "canary" + "-temp-key-" + "7f3a9c1e5b2d4086" * 2
PLACEHOLDER = "placeholder" + "-soniox-" + "0000"


class FakeResponse(io.BytesIO):
    def __init__(self, status: int, body: bytes) -> None:
        super().__init__(body)
        self.status = status

    def __enter__(self) -> FakeResponse:
        return self


def _expiry(seconds: float) -> str:
    return (datetime.now(UTC) + timedelta(seconds=seconds)).isoformat().replace("+00:00", "Z")


def grant_body(step: str, ttl_s: int = 60) -> bytes:
    key = {"201-space": "canary key with spaces 1234567", "201-big": "k" * 5000}.get(step, SENTINEL_KEY)
    if step == "201-garbage":
        return b"<html>not json " + SENTINEL_KEY.encode() + b"</html>"
    expires = _expiry(-30 if step == "201-past" else ttl_s)
    return json.dumps({"api_key": key, "expires_at": expires, "extra": "dropped"}).encode()


class FakeSonioxAuth:
    def __init__(self, script: list[str], ttl_s: int = 60) -> None:
        self.script = list(script)
        self.ttl_s = ttl_s
        self.requests: list[dict[str, Any]] = []

    def _next(self) -> str:
        return self.script.pop(0) if len(self.script) > 1 else self.script[0]

    def __call__(self, request: urllib.request.Request, timeout: float) -> FakeResponse:
        body = request.data if isinstance(request.data, bytes) else b""
        self.requests.append({
            "method": request.get_method(),
            "url": request.full_url,
            "headers": {k.lower(): v for k, v in request.header_items()},
            "body": json.loads(body) if body else None,
            "timeout": timeout,
        })
        step = self._next()
        if step == "hang":
            time.sleep(120)
        if step == "neterr":
            raise urllib.error.URLError("connection refused")
        if step in ("401", "500"):
            raise urllib.error.HTTPError(request.full_url, int(step), "err", {}, io.BytesIO(SENTINEL_KEY.encode()))  # type: ignore[arg-type]
        return FakeResponse(201, grant_body(step, self.ttl_s))
