# SPDX-License-Identifier: Apache-2.0
"""The bad-file answers (T1.63c): what a phone meets while the signer's ``devices.json`` is bad and after it is
valid again. Every reconnect during an episode is ``503`` with ``Retry-After`` in each of the five bad states and the
phone gets in again by itself once the file is valid; only a registry *read* error is ``503`` (any other lookup failure
stays the fixed ``401``: the status must not turn a refusal of a credential into a server error); an episode that
cannot read the file again retries about once a second, not once a poll, and ends on the first read that succeeds; a
revoke after ``close()`` starts no retry and is named in the shutdown WARNING.
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Callable
from typing import Any

import aiohttp
import pytest
from revoke_helpers import (
    make_bad,
    make_good,
    signer_answer,
    signer_connect,
    signer_rig,
    signer_served,
    until_close,
)
from revoked_ids_helpers import FakeFile
from server_auth_helpers import SpyRegistry, creds, deps_for, get, make_app

from glasses import revoked_ids
from glasses.registry_parse import InvalidDeviceError, RegistryCorruptError, RegistryError
from glasses.revoke import OVERLAY_WRITE_FAILED, REGISTRY_BAD, REGISTRY_RESTORED, Revoker
from glasses.revoked_ids import RevokedIds

A = "a" * 16
TOKEN = "t" * 43


async def until(done: Callable[[], bool], limit: float = 2.0) -> bool:
    deadline = time.monotonic() + limit
    while not done() and time.monotonic() < deadline:
        await asyncio.sleep(0.005)
    return done()


# --- the phone's view of an episode -----------------------------------------------------------------------------


@pytest.mark.parametrize("state", ["missing", "unreadable", "malformed", "wrong_owner", "loose_mode"])
def test_every_reconnect_in_an_episode_is_503_with_retry_after_and_the_phone_is_served_again_when_the_file_is_valid(
    tmp_path, state
):
    s = signer_rig(tmp_path, 1)

    async def main() -> tuple[int | None, list[tuple[int, str | None]], list[str]]:
        async with signer_served(s) as port, aiohttp.ClientSession() as session:
            ws = await signer_connect(s, port, session, 0)
            make_bad(s, state)
            _types, code = await until_close(ws, limit=1.5)
            answers = []
            for _ in range(3):  # the phone's backoff reconnects, spread over the episode
                answers.append(await signer_answer(s, port, session, 0))
                await asyncio.sleep(0.3)
            make_good(s)
            assert await until(lambda: REGISTRY_RESTORED in s.alerts, limit=3.0)
            again = await signer_connect(s, port, session, 0)  # no tap, no re-enrol: the next reconnect is served
            await again.close()
            return code, answers, list(s.alerts)

    code, answers, alerts = asyncio.run(asyncio.wait_for(main(), 30))
    assert code == 1001
    assert answers == [(503, "5")] * 3  # never a 401 (the phone would wait for a tap), never a 101
    assert alerts == [REGISTRY_BAD, REGISTRY_RESTORED]


# --- only a registry read error is 503 --------------------------------------------------------------------------


class Odd:
    """A registry whose ``lookup`` answers *answer* (a wrong type: a registry failure, not a read error)."""

    def __init__(self, answer: Any) -> None:
        self.answer = answer

    def lookup(self, _token: Any, _fingerprint: Any) -> Any:
        return self.answer


def _chained() -> RuntimeError:
    try:
        raise OSError("disk")
    except OSError as cause:
        error = RuntimeError("wrapped")
        error.__cause__ = cause  # a read error underneath, but the exception raised is not one
        return error


@pytest.mark.parametrize(
    "error",
    [
        RuntimeError("x"),
        TypeError("x"),
        AssertionError("x"),
        LookupError("x"),
        ArithmeticError("x"),
        Exception("x"),
        _chained(),
    ],
    ids=lambda e: type(e).__name__ + ("-chained" if e.__cause__ else ""),
)
def test_a_lookup_failure_that_is_not_a_read_error_stays_401_without_retry_after(tmp_path, error):
    reply = get(make_app(deps_for(SpyRegistry(error=error)), []), creds(TOKEN))
    assert (reply.status, reply.body) == (401, b'{"error":"unauthorized"}')
    assert "Retry-After" not in reply.headers


@pytest.mark.parametrize("answer", [("x", False), (None, "yes"), None, (None,), (None, False, 1)])
def test_a_lookup_answer_of_the_wrong_type_stays_401_without_retry_after(tmp_path, answer):
    reply = get(make_app(deps_for(Odd(answer)), []), creds(TOKEN))
    assert (reply.status, reply.body) == (401, b'{"error":"unauthorized"}')
    assert "Retry-After" not in reply.headers


@pytest.mark.parametrize(
    "error", [RegistryError("x"), RegistryCorruptError("x"), InvalidDeviceError("x"), TimeoutError()]
)
def test_the_typed_read_errors_and_oserror_subclasses_are_503_with_retry_after(tmp_path, error):
    """Pinned: ``RegistryError`` (and so its subclasses, ``InvalidDeviceError`` included) and every ``OSError``
    (``TimeoutError`` too) are the server's condition."""
    handled: list[str] = []
    reply = get(make_app(deps_for(SpyRegistry(error=error)), handled), creds(TOKEN))
    assert (reply.status, reply.body) == (503, b'{"error":"unavailable"}') and reply.headers["Retry-After"] == "5"
    assert handled == []


def test_a_wrong_token_with_a_readable_file_is_still_401(tmp_path):
    reply = get(make_app(deps_for(SpyRegistry()), []), creds(TOKEN))  # the file reads fine: nobody holds this token
    assert (reply.status, reply.body) == (401, b'{"error":"unauthorized"}')


# --- the episode's end ------------------------------------------------------------------------------------------


def test_an_episode_that_cannot_read_again_retries_about_once_a_second_and_ends_on_the_first_read_that_succeeds(
    tmp_path, monkeypatch
):
    monkeypatch.setattr(revoked_ids, "POLL_S", 0.02)
    f = FakeFile(tmp_path / "devices.json")
    ids = RevokedIds(f.path, f.read)
    stat = {"fails": False}
    real_key = revoked_ids._key
    monkeypatch.setattr(revoked_ids, "_key", lambda path: None if stat["fails"] else real_key(path))
    told: list[bool] = []

    async def no_cut(_device_id: str, _code: int) -> bool:
        return False

    async def main() -> tuple[list[bool], int, list[bool]]:
        await ids.load()
        ids.bind(no_cut, lambda _id: None, told.append)
        stat["fails"] = True
        assert await until(lambda: told == [True])
        stat["fails"] = False
        f.error = True  # the stat is back at the version read last, but the reader still refuses
        before = f.reads
        await asyncio.sleep(2.3)  # about 115 polls
        refused_reads, held = f.reads - before, list(told)
        f.error = False
        assert await until(lambda: told == [True, False], limit=2.5)  # the first read that succeeds ends it
        ids.close()
        return held, refused_reads, list(told)

    held, refused_reads, told_after = asyncio.run(asyncio.wait_for(main(), 30))
    assert held == [True]  # no end, no second start, while the reads fail
    assert 2 <= refused_reads <= 5  # about one a second, not one a poll
    assert told_after == [True, False]


# --- close() --------------------------------------------------------------------------------------------------


def test_a_revoke_after_close_starts_no_retry_raises_no_write_alert_and_is_named_in_the_warning(caplog):
    def deny(_device_id: str) -> None:
        raise RegistryError("revoked-local.json: cannot write it (OSError)")

    alerts: list[str] = []
    revoker = Revoker(deny, lambda _d: True, lambda *_e: None, alert=alerts.append)

    async def main() -> tuple[dict[str, int], int]:
        revoker.close()
        counts = await revoker.revoke_now(A, "admin")
        await asyncio.sleep(0)
        return counts, len(revoker._retries)

    with caplog.at_level(logging.WARNING, logger="glasses.revoke"):
        counts, retries = asyncio.run(asyncio.wait_for(main(), 20))
    assert retries == 0 and OVERLAY_WRITE_FAILED not in alerts and counts.get("overlay_failed") == 1
    shutdown = [r.getMessage() for r in caplog.records if "shutdown" in r.getMessage()]
    assert shutdown == [f"glasses revoke: shutdown drops the overlay retry (deviceIds={A}); run revoke again"]
