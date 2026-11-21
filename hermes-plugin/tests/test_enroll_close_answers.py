# SPDX-License-Identifier: Apache-2.0
"""What ``EnrollRelay`` answers for a call that never starts (T1.194): a call ``close()`` cancels in the queue gets the
fixed 503; a submit the executor refuses (shut down, or a worker thread that cannot start after the call was queued)
releases its slot exactly once and, unless a busy worker already took the queued call, makes no signer call (that
residual race is pinned below); a caller's cancel stays a cancel; a ``CancelledError`` the
signer client raises is the fixed 503; and the README's shutdown paragraph matches the server's runner."""

from __future__ import annotations

import asyncio
import concurrent.futures
import contextlib
import json
import logging
import threading
import time
from pathlib import Path

import enroll_helpers
import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from enroll_helpers import BODY, PREFIX, app_with, is_loopback_peer, mocked, relay_for, send, status_of, wait_for_calls
from fake_signer import Script

from glasses.enroll import MAX_IN_FLIGHT, EnrollRelay, RateLimiter
from glasses.server_runner import build_runner

fake = enroll_helpers.fake  # the shared fixture, bound here so pytest finds it
no_enroll_thread_left_behind = enroll_helpers.no_enroll_thread_left_behind  # autouse in this module
GOOD = json.dumps(BODY).encode()
README = (Path(__file__).resolve().parents[2] / "protocol" / "README.md").read_text(encoding="utf-8")


def test_a_request_queued_when_close_is_called_is_answered_503_not_dropped(fake):
    """The client of a queued request gets the same 503 (same fixed body) as every later one, not a dropped
    connection, and no signer call is made."""

    async def main() -> tuple[object, bytes, int, bytes]:
        gate = threading.Event()
        relay = relay_for(fake)
        busy = [relay._executor.submit(gate.wait, 5) for _ in range(MAX_IN_FLIGHT)]
        async with TestClient(TestServer(app_with(relay), host="127.0.0.1")) as client:
            queued = asyncio.create_task(send(client))
            await asyncio.sleep(0.2)
            relay.close()
            try:
                reply = await asyncio.wait_for(queued, 3)
                outcome: object = reply.status
            except Exception as error:  # noqa: BLE001 - the client's view of the dropped request
                outcome, reply = type(error).__name__, None
            later = await send(client)
            gate.set()
            concurrent.futures.wait(busy)
        return outcome, reply.body if reply else b"", later.status, later.body

    outcome, body, later_status, later_body = asyncio.run(main())
    assert (outcome, later_status) == (503, 503)
    assert body == later_body == b"503: Service Unavailable"
    assert fake.requests == []


def test_a_submit_refused_because_the_executor_is_shut_down_frees_the_slot(fake):
    """close() on another thread between the closed check and the submit: the slot is freed, the answer is the 503."""
    relay = relay_for(fake)

    def refused(*_args: object, **_kwargs: object) -> None:
        raise RuntimeError("cannot schedule new futures after shutdown")

    relay._executor.submit = refused  # type: ignore[method-assign]

    async def main() -> tuple[int, int]:
        return await status_of(relay, mocked(body=GOOD)), relay._in_flight

    assert asyncio.run(main()) == (503, 0)
    assert fake.requests == []
    relay.close()


def test_the_real_executor_refusing_a_submit_after_shutdown_frees_the_slot_and_answers_503(fake):
    """The real ``ThreadPoolExecutor`` refusal (no stub): shut down as ``close()`` on another thread would, after the
    closed check (``_closed`` is still False)."""
    relay = relay_for(fake)
    relay._executor.shutdown(wait=False, cancel_futures=True)

    async def main() -> tuple[int, int]:
        return await status_of(relay, mocked(body=GOOD)), relay._in_flight

    assert (relay._closed, *asyncio.run(main())) == (False, 503, 0)
    assert fake.requests == []


def test_a_submit_whose_worker_thread_cannot_start_releases_once_and_its_queued_call_is_never_made(fake, monkeypatch):
    """ST32/ST35: ``submit`` queues the call, then fails to start a worker thread (``RuntimeError``), here while the
    only worker is busy for longer than the 503 takes. The 503 must take the claim, so the queued call is a no-op when
    the busy worker reaches it: no signer call after the 503, and the slot is released once (released twice, the
    counter would go to -1 and the cap would admit a third call). The case where the worker takes the call first is
    ``test_a_worker_that_takes_the_queued_call_before_the_thread_start_fails_still_makes_the_call``."""
    fake.scripts["enrol"] = Script(delay_s=0.4)
    real_start, failing = threading.Thread.start, threading.Event()

    def start(thread: threading.Thread) -> None:
        if failing.is_set() and thread.name.startswith(PREFIX):
            raise RuntimeError("can't start new thread")
        real_start(thread)

    monkeypatch.setattr(threading.Thread, "start", start)
    relay = relay_for(fake)
    counts: list[int] = []
    release = relay._release

    def counted() -> None:
        release()
        counts.append(relay._in_flight)

    relay._release = counted  # type: ignore[method-assign]

    async def main() -> tuple[int, int, int, int]:
        first = asyncio.create_task(status_of(relay, mocked(body=GOOD)))
        await wait_for_calls(fake, 1)  # the only started worker is busy with it
        failing.set()
        second = await status_of(relay, mocked(body=GOOD))
        failing.clear()
        held = relay._in_flight
        done = await first
        await asyncio.sleep(0.2)  # the worker reaches the orphaned call
        return done, second, held, await status_of(relay, mocked(body=GOOD))

    assert asyncio.run(main()) == (200, 503, 1, 200)
    assert len(fake.requests) == 2  # the first and the third: the 503 made no signer call
    assert (len(counts), min(counts), relay._in_flight) == (3, 0, 0)
    relay.close()


def test_a_worker_that_takes_the_queued_call_before_the_thread_start_fails_still_makes_the_call(fake, monkeypatch):
    """Pins the accepted residual: the busy worker frees up and takes the queued call between the queue put and the
    failing thread start, so the claim is gone. The phone gets the 503 while the call still runs at the signer (its
    answer is lost, as for a cancel after the call started). The slot is released once and the cap stays intact. A
    code fix that answers the real outcome instead has to flip this test."""
    fake.scripts["enrol"] = Script(delay_s=0.3)
    real_start, failing = threading.Thread.start, threading.Event()

    def start(thread: threading.Thread) -> None:
        if failing.is_set() and thread.name.startswith(PREFIX):
            deadline = time.monotonic() + 5
            while len(fake.requests) < 2 and time.monotonic() < deadline:  # the worker took the queued call
                time.sleep(0.01)
            raise RuntimeError("can't start new thread")
        real_start(thread)

    monkeypatch.setattr(threading.Thread, "start", start)
    relay = relay_for(fake)
    counts: list[int] = []
    release = relay._release

    def counted() -> None:
        release()
        counts.append(relay._in_flight)

    relay._release = counted  # type: ignore[method-assign]

    async def main() -> tuple[int, int]:
        first = asyncio.create_task(status_of(relay, mocked(body=GOOD)))
        await wait_for_calls(fake, 1)
        failing.set()
        second = await status_of(relay, mocked(body=GOOD))
        failing.clear()
        done = await first
        for _ in range(300):  # the orphaned call ends and frees its slot
            if relay._in_flight == 0:
                break
            await asyncio.sleep(0.01)
        return done, second

    assert asyncio.run(main()) == (200, 503)
    assert len(fake.requests) == 2  # the first and the call the 503 did not stop
    assert (len(counts), min(counts), relay._in_flight) == (2, 0, 0)
    relay.close()


def test_a_submit_raising_something_other_than_runtime_error_frees_its_slot_and_is_not_swallowed(fake, monkeypatch):
    """``MemoryError`` before anything was queued: the slot would leak (after two the relay would answer 429 for
    good), so it is freed; the exception itself is not mapped to the 503."""
    relay = relay_for(fake)

    def refuse(*args: object, **kwargs: object) -> None:
        raise MemoryError

    monkeypatch.setattr(relay._executor, "submit", refuse)

    async def main() -> int:
        for _ in range(MAX_IN_FLIGHT + 1):
            with pytest.raises(MemoryError):
                await relay.handle(mocked(body=GOOD))
        return relay._in_flight

    assert asyncio.run(main()) == 0
    assert fake.requests == []
    relay.close()


@pytest.mark.parametrize("close_too", [False, True])
def test_a_queued_request_cancelled_by_its_caller_stays_cancelled_whether_or_not_close_runs_at_once(fake, close_too):
    """A request that itself went away (a hang-up under handler cancellation) is not turned into close()'s 503."""

    async def main() -> tuple[bool, int]:
        gate = threading.Event()
        relay = relay_for(fake)
        busy = [relay._executor.submit(gate.wait, 5) for _ in range(MAX_IN_FLIGHT)]
        task = asyncio.create_task(status_of(relay, mocked(body=GOOD)))
        await asyncio.sleep(0.1)
        task.cancel()
        if close_too:
            relay.close()
        await asyncio.gather(task, return_exceptions=True)
        gate.set()
        concurrent.futures.wait(busy)
        relay.close()
        return task.cancelled(), relay._in_flight

    assert asyncio.run(main()) == (True, 0)
    assert fake.requests == []


def test_a_close_cancel_after_a_cancel_swallowed_in_the_same_task_stays_a_cancel_on_the_safe_side(fake):
    """A cancel swallowed earlier without ``uncancel()`` keeps ``cancelling()`` up: the later ``close()`` cancel is
    re-raised (a dropped connection, not the 503), with the slot freed and no signer call."""

    async def request(relay: EnrollRelay) -> int:
        task = asyncio.current_task()
        assert task is not None
        task.cancel()
        with contextlib.suppress(asyncio.CancelledError):
            await asyncio.sleep(0)  # swallowed, no uncancel(): cancelling() stays 1
        return await status_of(relay, mocked(body=GOOD))

    async def main() -> tuple[bool, int]:
        gate = threading.Event()
        relay = relay_for(fake)
        busy = [relay._executor.submit(gate.wait, 5) for _ in range(MAX_IN_FLIGHT)]
        task = asyncio.create_task(request(relay))
        await asyncio.sleep(0.1)
        relay.close()
        await asyncio.gather(task, return_exceptions=True)
        gate.set()
        concurrent.futures.wait(busy)
        return task.cancelled(), relay._in_flight

    assert asyncio.run(main()) == (True, 0)
    assert fake.requests == []


def test_a_cancelled_error_raised_by_the_signer_client_is_the_fixed_503_and_frees_the_slot(caplog):
    """Nobody cancelled the request: the client's ``CancelledError`` is a failure (503, its type name logged)."""

    class Cancelling:
        def enrol(self, spki: str, code: str, *, sig: str) -> None:
            raise asyncio.CancelledError

    relay = EnrollRelay(Cancelling, peer_allowed=is_loopback_peer, limiter=RateLimiter(per_minute=1000))  # type: ignore[arg-type]

    async def main() -> tuple[int, int]:
        return await status_of(relay, mocked(body=GOOD)), relay._in_flight

    with caplog.at_level(logging.WARNING, logger="glasses.enroll"):
        assert asyncio.run(main()) == (503, 0)
    assert [r.getMessage() for r in caplog.records if r.name == "glasses.enroll"] == [
        "enrol relay: signer call failed (CancelledError)"
    ]
    relay.close()


def test_the_readme_promises_no_503_at_shutdown_and_its_wait_is_the_runners_shutdown_timeout():
    """In the server ``close()`` runs in ``on_cleanup``, after aiohttp waited for and then cancelled the open
    handlers: the phone sees a closed connection, never a shutdown 503."""
    section = README.split("## HTTP `/enroll`", 1)[1].split("\n## ", 1)[0]
    row = next(line for line in section.splitlines() if line.startswith("| `503` |"))
    assert "shutting down" not in row
    squashed = " ".join(section.split())  # the README wraps lines
    assert "gives an open `/enroll` request at least 60 s (at most 120 s) to finish" in squashed
    assert "closed without an answer" in squashed
    assert build_runner(web.Application())._shutdown_timeout == 60.0
