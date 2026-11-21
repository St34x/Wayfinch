# SPDX-License-Identifier: Apache-2.0
"""Soniox temporary-key mint through a secrets-broker wrapper child (T1.165a): the adapter behind ``MintPort``.

Per mint the plugin spawns ``voice.mint.command + [<python>, -I, soniox_mint_worker.py]``: the wrapper command gives
the worker only the key PLACEHOLDER (with an HTTPS proxy and a CA bundle) and the broker swaps the real key on the
wire, so the long-lived provider key never enters a Hermes process. Limits enforced here (root letter 2026-11-02;
Review and Security confirm them):

* the child env is built from scratch: ``PATH``, ``HOME`` = ``home_dir``, ``child_env`` and, read at spawn time from
  the credentials directory, ``secret_env_files`` (never cached, logged or put in argv); argv holds no secret and no
  request field: the request goes on stdin as one JSON line;
* own process group (``start_new_session``); deadline ``timeout_s`` per attempt, then SIGTERM to the group and
  SIGKILL 1 s later;
* stdout capped at 4 KiB and parsed as ``{api_key, expires_at}``; stderr capped at 1 KiB, only its ``http=<code>``
  token is used; neither is ever echoed;
* the in-process limiter (optional ``voice.mint.per_minute`` / ``per_hour``, 0 = off, the default) before every
  spawn; a TTL over 60 s or a stream cap over the provider's maximum (``MAX_SESSION_S``) spawns nothing; a child
  that ends with ``http=401`` is retried ONCE after ``RETRY_DELAY_S`` (3 s); nothing else is retried. The retry was
  written for a retired broker that answered 401 when it was itself rate-limited (it then forwarded the
  placeholder); whether the broker in use today can give such a transient 401 is not known (not tested); the retry
  is kept unchanged;
* exactly one log line per mint: ``minted ok http=201 expires_in_s=<n>`` or
  ``minted failed http=<code|none> reason=<...>``; never the key, a body, the env, argv or stderr text.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
import logging
import os
import re
import signal
import stat
import sys
import time
from collections.abc import Awaitable, Callable, Mapping
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path

from ..config_core import VOICE_REGION_DEFAULT, VoiceMintConfig
from . import Grant, MintRequest, Refusal
from .mint_limiter import MintLimiter
from .soniox_mint_worker import MAX_SESSION_S, MAX_TTL_S, REGIONS

logger = logging.getLogger(__name__)

WORKER_PATH = Path(__file__).with_name("soniox_mint_worker.py")
CHILD_PATH = "/usr/bin:/bin"
RETRY_DELAY_S = 3.0
KILL_GRACE_S = 1.0
STDOUT_CAP = 4096
STDERR_CAP = 1024
SECRET_FILE_MAX = 4096
EXPIRY_SLACK_S = 5
API_KEY_RE = re.compile(r"[!-~]{16,512}")
HTTP_RE = re.compile(rb"http=(\d{3}|none)")


@dataclass(frozen=True)
class MintDeps:
    """What a test replaces: limiter, sleep (the 401 pause), wall clock, interpreter, worker, the gateway env (read
    only for ``credentials_dir_env``)."""

    limiter: MintLimiter = field(default_factory=MintLimiter)
    sleep: Callable[[float], Awaitable[None]] = asyncio.sleep
    wall_clock: Callable[[], float] = time.time
    python: str = sys.executable
    worker: str = str(WORKER_PATH)
    environ: Mapping[str, str] = field(default_factory=lambda: os.environ)


@dataclass(frozen=True)
class _Attempt:
    http: str
    reason: str | None = None
    grant: Grant | None = field(default=None, repr=False)


class SonioxTokenMinter:
    """``MintPort`` over the wrapper child; one instance per process (it owns the limiter)."""

    def __init__(
        self, settings: VoiceMintConfig, deps: MintDeps | None = None, region: str = VOICE_REGION_DEFAULT
    ) -> None:
        if region not in REGIONS:
            raise ValueError("unknown voice.region")  # the schema admits only the table's names
        self._settings = settings
        self._region = region
        # voice.mint.key_env when set, else the region's own default name: a key works only in its own region.
        self._key_env = settings.key_env or REGIONS[region].key_env
        self._deps = deps or MintDeps(limiter=MintLimiter(per_minute=settings.per_minute, per_hour=settings.per_hour))

    async def mint(self, request: MintRequest) -> Grant | Refusal:
        attempt = await self._attempt(request)
        if attempt.http == "401" and attempt.reason == "exit":
            await self._deps.sleep(RETRY_DELAY_S)
            attempt = await self._attempt(request)
        if attempt.grant is not None:
            logger.info("minted ok http=201 expires_in_s=%d", attempt.grant.expires_in_s)
            return attempt.grant
        logger.warning("minted failed http=%s reason=%s", attempt.http, attempt.reason)
        if attempt.reason in ("rate_limited", "not_configured"):
            return Refusal("rate_limited" if attempt.reason == "rate_limited" else "not_configured")
        return Refusal("provider_error")

    async def _attempt(self, request: MintRequest) -> _Attempt:
        s = self._settings
        if not s.command or not s.home_dir:
            return _Attempt("none", "not_configured")
        if not (1 <= request.ttl_s <= MAX_TTL_S and 1 <= request.session_cap_s <= MAX_SESSION_S):
            return _Attempt("none", "exit")  # the worker would refuse it too; no slot spent
        if not self._deps.limiter.try_acquire():
            return _Attempt("none", "rate_limited")
        env = await asyncio.to_thread(self._child_env)
        if env is None:
            return _Attempt("none", "credentials")
        try:
            rc, out, err = await self._run(env, _stdin_line(request, self._key_env, self._region))
        except TimeoutError:
            return _Attempt("none", "timeout")
        except OSError:  # the command could not be started
            return _Attempt("none", "exit")
        found = HTTP_RE.search(err)
        http = found.group(1).decode("ascii") if found else "none"
        if rc != 0:
            return _Attempt(http, "parse" if http == "201" else "exit")
        grant = parse_grant(out, request.ttl_s, self._deps.wall_clock())
        return _Attempt("201", None, grant) if grant else _Attempt("201", "parse")

    def _child_env(self) -> dict[str, str] | None:
        """The child env from scratch, or None when a credentials file is missing, unsafe or empty."""
        s = self._settings
        env = {**dict(s.child_env), "PATH": CHILD_PATH, "HOME": s.home_dir}
        creds = s.credentials_dir or self._deps.environ.get(s.credentials_dir_env, "")
        if s.secret_env_files and not creds.startswith("/"):
            return None
        for name, file_name in s.secret_env_files:
            value = _read_secret(Path(creds, file_name))
            if not value:
                return None
            env[name] = value
        return env

    async def _run(self, env: dict[str, str], line: bytes) -> tuple[int, bytes, bytes]:
        s = self._settings
        argv = [*s.command, self._deps.python, "-I", self._deps.worker]
        proc = await asyncio.create_subprocess_exec(
            *argv,
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            env=env,
            cwd=s.home_dir,
            start_new_session=True,
        )
        try:
            return await asyncio.wait_for(_exchange(proc, line), s.timeout_s)
        except TimeoutError:
            await _terminate_group(proc)
            raise
        except BaseException:
            _signal_group(proc, signal.SIGKILL)
            raise


def _stdin_line(request: MintRequest, key_env: str, region: str) -> bytes:
    fields = {
        "expires_in_seconds": request.ttl_s,
        "max_session_duration_seconds": request.session_cap_s,
        "client_reference_id": request.session_id,
        "key_env": key_env,
        "region": region,
    }
    return (json.dumps(fields) + "\n").encode("utf-8")


def _read_secret(path: Path) -> str:
    """A small regular file's text (stripped), or "" when it is missing, a symlink, not regular or too big."""
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC)
    except OSError:
        return ""
    with os.fdopen(fd, "rb") as handle:
        info = os.fstat(handle.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size > SECRET_FILE_MAX:
            return ""
        raw = handle.read(SECRET_FILE_MAX + 1)
    try:
        return raw.decode("utf-8").strip() if len(raw) <= SECRET_FILE_MAX else ""
    except UnicodeDecodeError:
        return ""


async def _read_capped(stream: asyncio.StreamReader, cap: int) -> bytes:
    """Read to EOF (so the child never blocks on a full pipe); keep at most ``cap + 1`` bytes."""
    kept = bytearray()
    while chunk := await stream.read(65536):
        if len(kept) <= cap:
            kept += chunk[: cap + 1 - len(kept)]
    return bytes(kept)


async def _exchange(proc: asyncio.subprocess.Process, line: bytes) -> tuple[int, bytes, bytes]:
    if proc.stdin is None or proc.stdout is None or proc.stderr is None:
        raise OSError("mint child without pipes")
    try:
        proc.stdin.write(line)
        await proc.stdin.drain()
    except (BrokenPipeError, ConnectionResetError):
        pass  # the child exited early; its exit code tells why
    proc.stdin.close()
    out, err = await asyncio.gather(_read_capped(proc.stdout, STDOUT_CAP), _read_capped(proc.stderr, STDERR_CAP))
    return await proc.wait(), out, err


def _signal_group(proc: asyncio.subprocess.Process, sig: signal.Signals) -> None:
    with contextlib.suppress(ProcessLookupError, PermissionError):
        os.killpg(proc.pid, sig)


async def _terminate_group(proc: asyncio.subprocess.Process) -> None:
    """SIGTERM to the child's group, SIGKILL to the group after ``KILL_GRACE_S`` (grandchildren included)."""
    _signal_group(proc, signal.SIGTERM)
    with contextlib.suppress(TimeoutError):
        await asyncio.wait_for(proc.wait(), KILL_GRACE_S)
    _signal_group(proc, signal.SIGKILL)
    await proc.wait()


def parse_grant(out: bytes, ttl_s: int, now: float) -> Grant | None:
    """``{api_key, expires_at}`` from the child's stdout, or None (the value is never put in an exception or log)."""
    if len(out) > STDOUT_CAP:
        return None
    try:
        data = json.loads(out)
    except ValueError:
        return None
    if not isinstance(data, dict) or set(data) != {"api_key", "expires_at"}:
        return None
    key, expires = data["api_key"], data["expires_at"]
    if not (isinstance(key, str) and API_KEY_RE.fullmatch(key) and isinstance(expires, str)):
        return None
    try:
        at = datetime.fromisoformat(expires)
    except ValueError:
        return None
    left = at.timestamp() - now if at.tzinfo is not None else -1.0
    if not 0 < left <= ttl_s + EXPIRY_SLACK_S:
        return None
    return Grant(api_key=key, expires_at=expires, expires_in_s=int(left))
