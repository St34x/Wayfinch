# SPDX-License-Identifier: Apache-2.0
"""Soniox temporary-key mint worker (T1.165a): runs as the child of the ``voice.mint.command`` wrapper.

Stdlib only, no plugin import; started as ``<python> -I <this file>``. It reads ONE JSON line on stdin with exactly
the keys ``expires_in_seconds`` (1-60), ``max_session_duration_seconds`` (1-18000, the provider's maximum),
``client_reference_id`` (a ULID)
and ``key_env`` (the name of the env var that holds the key PLACEHOLDER the proxy swaps on the wire) and ``region``
(a name of ``REGIONS``), and makes one
``POST`` to that region's fixed ``mint_url`` with a body built from an allowlist (``usage_type`` and ``single_use`` are
constants). Anything else on stdin, or a value out of range, exits 2 without a request.

Exit codes: 0 = HTTP 201, ``{"api_key", "expires_at"}`` on stdout; 2 = bad input; 3 = HTTP error, ``http=<code>``
on stderr; 4 = network error or timeout, ``http=none`` on stderr. It never prints its environment, the placeholder,
a response body other than the two fields above, or an error body. ``urllib`` uses the ``HTTPS_PROXY`` and CA
variables that the wrapper sets.
"""

from __future__ import annotations

import json
import os
import re
import sys
import urllib.error
import urllib.request
from collections.abc import Callable, Mapping
from typing import IO, Any, NamedTuple


class Region(NamedTuple):
    """One data-residency region of the provider: the mint API URL, the real-time stream URL and the default name of
    the env var with the key placeholder, all of the SAME region. A project's keys work only in its own region (a key
    of one region is refused 401 by another region's stream host), so the three never come apart."""

    mint_url: str
    stream_url: str
    key_env: str


# THE one table of the provider hosts in the plugin (R19): the worker posts to ``mint_url``, ``glasses.voice_session``
# grants ``stream_url``, ``glasses.stt.soniox_token`` falls back to ``key_env``; ``voice.region`` picks the row
# (from the provider's data-residency docs, read 2026-11-16; the paths on the eu, jp and in hosts are inferred).
REGIONS: dict[str, Region] = {
    "us": Region(
        "https://api.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.soniox.com/transcribe-websocket",
        "SONIOX_API_KEY",
    ),
    "eu": Region(
        "https://api.eu.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.eu.soniox.com/transcribe-websocket",
        "SONIOX_EU_API_KEY",
    ),
    "jp": Region(
        "https://api.jp.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.jp.soniox.com/transcribe-websocket",
        "SONIOX_JP_API_KEY",
    ),
    "in": Region(
        "https://api.in.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.in.soniox.com/transcribe-websocket",
        "SONIOX_IN_API_KEY",
    ),
}
USAGE_TYPE = "transcribe_websocket"
MAX_TTL_S = 60
# Soniox's own maximum of max_session_duration_seconds for a temporary key (1-18000 s in its API reference,
# https://soniox.com/docs/api-reference/auth/create_temporary_api_key, read 2026-11-02); T1.452: the key's stream cap
# follows the provider's maximum, not a cap of ours (the former 45 was our choice).
MAX_SESSION_S = 18_000
HTTP_TIMEOUT_S = 10.0
MAX_STDIN_BYTES = 1024
MAX_RESPONSE_BYTES = 8192
EXIT_OK, EXIT_INPUT, EXIT_HTTP, EXIT_NETWORK = 0, 2, 3, 4
STDIN_KEYS = frozenset({
    "expires_in_seconds",
    "max_session_duration_seconds",
    "client_reference_id",
    "key_env",
    "region",
})
KEY_ENV_RE = re.compile(r"[A-Z][A-Z0-9_]{0,63}")
ULID_RE = re.compile(r"[0-7][0-9A-HJKMNP-TV-Z]{25}")  # = the protocol's $defs/ulid

Opener = Callable[..., Any]


def _bounded_int(value: object, high: int) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and 1 <= value <= high


def build_body(fields: object) -> tuple[bytes, str, str] | None:
    """``(JSON body, key_env, mint URL)`` from the stdin object; None unless it is exactly the allowlist in range."""
    if not isinstance(fields, dict) or set(fields) != STDIN_KEYS:
        return None
    ttl, cap = fields["expires_in_seconds"], fields["max_session_duration_seconds"]
    ref, key_env, region = fields["client_reference_id"], fields["key_env"], fields["region"]
    if not (_bounded_int(ttl, MAX_TTL_S) and _bounded_int(cap, MAX_SESSION_S)):
        return None
    if not (isinstance(ref, str) and ULID_RE.fullmatch(ref) and isinstance(key_env, str)):
        return None
    if not KEY_ENV_RE.fullmatch(key_env) or not (isinstance(region, str) and region in REGIONS):
        return None
    body = {
        "usage_type": USAGE_TYPE,
        "expires_in_seconds": ttl,
        "single_use": True,
        "max_session_duration_seconds": cap,
        "client_reference_id": ref,
    }
    return json.dumps(body, separators=(",", ":")).encode("ascii"), key_env, REGIONS[region].mint_url


def _grant_line(raw: bytes) -> str | None:
    """The two fields of a 201 body as one JSON line (nothing else of the body passes), or None."""
    try:
        data = json.loads(raw)
    except ValueError:
        return None
    if not isinstance(data, dict):
        return None
    key, expires = data.get("api_key"), data.get("expires_at")
    if not (isinstance(key, str) and isinstance(expires, str)):
        return None
    return json.dumps({"api_key": key, "expires_at": expires})


def _post(url: str, body: bytes, placeholder: str, opener: Opener) -> tuple[int | None, bytes]:
    headers = {"Authorization": "Bearer " + placeholder, "Content-Type": "application/json"}
    request = urllib.request.Request(url, data=body, method="POST", headers=headers)  # noqa: S310 - a REGIONS https URL
    try:
        with opener(request, timeout=HTTP_TIMEOUT_S) as response:
            return int(response.status), response.read(MAX_RESPONSE_BYTES)
    except urllib.error.HTTPError as exc:
        exc.close()  # the error body is never read
        return int(exc.code), b""
    except (OSError, ValueError):  # URLError, TLS, proxy refusal, timeout
        return None, b""


Streams = tuple[IO[str], IO[str], IO[str]]  # stdin, stdout, stderr


def run(streams: Streams, environ: Mapping[str, str], opener: Opener) -> int:
    """One mint; see the module docstring for the contract."""
    stdin, stdout, stderr = streams
    try:
        parsed = build_body(json.loads(stdin.readline(MAX_STDIN_BYTES)))
    except ValueError:
        parsed = None
    placeholder = environ.get(parsed[1], "") if parsed else ""
    if parsed is None or not placeholder:
        return EXIT_INPUT
    status, raw = _post(parsed[2], parsed[0], placeholder, opener)
    if status is None:
        stderr.write("http=none\n")
        return EXIT_NETWORK
    line = _grant_line(raw) if status == 201 else None
    if line is None:
        stderr.write(f"http={status}\n")
        return EXIT_HTTP
    stdout.write(line + "\n")
    return EXIT_OK


def main() -> int:
    streams = (sys.stdin, sys.stdout, sys.stderr)
    return run(streams, os.environ, urllib.request.urlopen)  # noqa: S310 - opens only _post's fixed https URL


if __name__ == "__main__":
    sys.exit(main())
