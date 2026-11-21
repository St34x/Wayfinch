# SPDX-License-Identifier: Apache-2.0
"""The ``on_revoke`` hook registry and the fail-safe steps of ``revoke_now`` (T1.63a), without a server: hooks start in
registration order and run at once under one shared timeout, their counts merged; a raising or hanging hook does not
stop the other hooks or the audit entry; an unknown id writes nothing; a double revoke is one run and one audit entry.

Security acceptance (numbered for the Security gate): T1.63a-SEC-03 unknown fingerprint/id, T1.63a-SEC-05 double revoke.
"""

from __future__ import annotations

import asyncio
import time
from typing import Any

import pytest

from glasses import revoke
from glasses.revoke import CLOSE_REVOKED, Revoker

DEVICE = "0123456789abcdef"
OTHER = "fedcba9876543210"


class Table:
    """A fake connection table: ``closed`` records ``close_device`` calls; *live* the devices with a session."""

    def __init__(self, *live: str) -> None:
        self.live, self.closed, self.halted = set(live), [], []

    def halt(self, device_id: str) -> None:
        self.halted.append(device_id)

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        had = device_id in self.live
        self.live.discard(device_id)
        return had


def _revoker(table: Table | None = None, **kwargs: Any) -> tuple[Revoker, dict[str, list[Any]]]:
    seen: dict[str, list[Any]] = {"denied": [], "audits": []}
    kwargs.setdefault("deny", seen["denied"].append)
    kwargs.setdefault("known", lambda d: d == DEVICE)
    kwargs.setdefault("audit", lambda d, why, counts: seen["audits"].append((d, why, dict(counts))))
    revoker = Revoker(**kwargs)
    revoker.bind(table or Table(DEVICE))
    return revoker, seen


def test_hooks_run_in_registration_order_with_the_device_id_and_their_counts_are_merged():
    calls: list[str] = []
    revoker, seen = _revoker()

    async def first(device_id: str) -> dict[str, int]:
        calls.append(f"first:{device_id}")
        return {"outbox_rows": 3}

    async def second(device_id: str) -> dict[str, int]:
        calls.append(f"second:{device_id}")
        return {"voice_clips": 1}

    revoker.on_revoke("outbox_rows", first)
    revoker.on_revoke("voice_clips", second)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert calls == [f"first:{DEVICE}", f"second:{DEVICE}"]
    assert counts == {"sessions_closed": 1, "outbox_rows": 3, "voice_clips": 1}
    assert seen["audits"] == [(DEVICE, "admin", counts)]


def test_a_raising_hook_and_a_hanging_hook_do_not_stop_the_later_hooks_or_the_audit(monkeypatch, caplog):
    monkeypatch.setattr(revoke, "HOOK_TIMEOUT_S", 0.05)
    revoker, seen = _revoker()

    async def raises(_device_id: str) -> dict[str, int]:
        raise RuntimeError("planted-hook-text-4471")

    async def hangs(_device_id: str) -> dict[str, int]:
        await asyncio.sleep(10)
        return {"hangs": 1}

    async def last(_device_id: str) -> dict[str, int]:
        return {"approvals_denied": 2}

    for name, hook in (("raises", raises), ("hangs", hangs), ("approvals_denied", last)):
        revoker.on_revoke(name, hook)
    counts = asyncio.run(asyncio.wait_for(revoker.revoke_now(DEVICE, "admin"), 5))
    assert counts == {"sessions_closed": 1, "approvals_denied": 2}
    assert len(seen["audits"]) == 1
    assert "planted-hook-text-4471" not in caplog.text and "RuntimeError" in caplog.text


def test_hanging_hooks_share_one_timeout_window_and_a_quick_one_still_counts(monkeypatch):
    """The hooks run at once: three hooks that hang cost one ``HOOK_TIMEOUT_S``, not three (run one after another
    they would take 0.9 s here); the quick hook registered after them still adds its count."""
    monkeypatch.setattr(revoke, "HOOK_TIMEOUT_S", 0.3)
    revoker, seen = _revoker()

    async def hangs(_device_id: str) -> dict[str, int]:
        await asyncio.sleep(10)
        return {}

    async def quick(_device_id: str) -> dict[str, int]:
        return {"quick": 1}

    for name in ("hang_a", "hang_b", "hang_c"):
        revoker.on_revoke(name, hangs)
    revoker.on_revoke("quick", quick)

    async def main() -> tuple[dict[str, int], float]:
        started = time.monotonic()
        counts = await revoker.revoke_now(DEVICE, "admin")
        return counts, time.monotonic() - started

    counts, took = asyncio.run(asyncio.wait_for(main(), 5))
    assert counts == {"quick": 1, "sessions_closed": 1} and len(seen["audits"]) == 1
    assert 0.3 <= took < 0.75


def test_a_failing_overlay_write_and_a_failing_close_still_cut_and_audit():
    def deny_fails(_device_id: str) -> None:
        raise OSError("disk")

    class Broken(Table):
        async def close_device(self, device_id: str, code: int) -> bool:
            raise ConnectionError

    revoker, seen = _revoker(Broken(DEVICE), deny=deny_fails)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert counts == {"sessions_closed": 0, "overlay_failed": 1} and len(seen["audits"]) == 1
    assert revoker.is_revoked(DEVICE) is True


def test_close_device_gets_the_constant_4403_and_the_queue_is_halted_first():
    table = Table(DEVICE)
    revoker, _seen = _revoker(table)
    asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert table.closed == [(DEVICE, CLOSE_REVOKED)] and CLOSE_REVOKED == 4403
    assert table.halted == [DEVICE]


def test_hook_names_are_count_names_and_unique():
    revoker, _seen = _revoker()

    async def hook(_device_id: str) -> dict[str, int]:
        return {}

    revoker.on_revoke("outbox_rows", hook)
    for bad in ("outbox_rows", "Bad-Name", "", "sessions_closed"):
        with pytest.raises(ValueError):
            revoker.on_revoke(bad, hook)


def test_sec03_revoke_of_an_unknown_id_writes_nothing_and_reports_zero():
    """T1.63a-SEC-03: an id the plugin does not hold: no overlay write, zero counts, one audit entry, and nothing
    kept in memory afterwards (it cannot authenticate; the memory never grows with ids nobody enrolled)."""
    table = Table()
    revoker, seen = _revoker(table)
    counts = asyncio.run(revoker.revoke_now(OTHER, "admin"))
    assert counts == {"sessions_closed": 0} and seen["denied"] == [] and len(seen["audits"]) == 1
    assert revoker.is_revoked(OTHER) is False and revoker.count == 0


def test_sec05_a_double_revoke_is_one_run_one_audit_entry_and_answers_the_first_counts():
    """T1.63a-SEC-05: the signer's backstop and the admin socket both reach ``revoke_now`` for one revocation: the
    second call cuts nothing again, writes no second audit entry and answers the first run's counts."""
    revoker, seen = _revoker(Table(DEVICE))

    async def twice() -> list[dict[str, int]]:
        return [await revoker.revoke_now(DEVICE, "registry"), await revoker.revoke_now(DEVICE, "admin")]

    first, second = asyncio.run(twice())
    assert first == second == {"sessions_closed": 1}
    assert seen["audits"] == [(DEVICE, "registry", {"sessions_closed": 1})] and seen["denied"] == [DEVICE]


def test_a_hook_whose_own_task_ends_cancelled_is_a_failed_hook_and_the_run_still_audits_and_answers_once(caplog):
    """The hook awaits a future that other code cancels: its task ends cancelled although the caller was not. That is
    a failed hook (logged by type): the run writes its audit entry and answers, and a second call joins that run
    (no second cut, no second hook call)."""
    table = Table(DEVICE)
    revoker, seen = _revoker(table)
    calls: list[str] = []

    async def awaits_a_cancelled_future(device_id: str) -> dict[str, int]:
        calls.append(device_id)
        inner: asyncio.Future[dict[str, int]] = asyncio.get_running_loop().create_future()
        inner.cancel()
        return await inner

    async def good(_device_id: str) -> dict[str, int]:
        return {"good": 3}

    revoker.on_revoke("cancelled_inner", awaits_a_cancelled_future)
    revoker.on_revoke("good", good)

    async def twice() -> list[dict[str, int]]:
        return [await revoker.revoke_now(DEVICE, "admin"), await revoker.revoke_now(DEVICE, "registry")]

    first, second = asyncio.run(asyncio.wait_for(twice(), 5))
    assert first == second == {"good": 3, "sessions_closed": 1}
    assert seen["audits"] == [(DEVICE, "admin", {"good": 3, "sessions_closed": 1})]
    assert calls == [DEVICE] and table.closed == [(DEVICE, CLOSE_REVOKED)]
    assert "hook cancelled_inner failed (CancelledError)" in caplog.text


def test_a_run_cancelled_in_its_hook_window_cancels_its_hooks_and_a_waiting_joiner_runs_the_cut_again(monkeypatch):
    """The first caller is cancelled (the gateway stops) while its hook runs: that hook is cancelled with it, not
    left running, and no audit entry is written; a caller that waited on the run was not cancelled itself, so it
    runs the whole cut again and gets an answer."""
    monkeypatch.setattr(revoke, "HOOK_TIMEOUT_S", 5.0)
    table = Table(DEVICE)
    revoker, seen = _revoker(table)
    hook_tasks: list[asyncio.Task[Any] | None] = []

    async def hangs_first_time(_device_id: str) -> dict[str, int]:
        hook_tasks.append(asyncio.current_task())
        if len(hook_tasks) == 1:
            await asyncio.Event().wait()
        return {"slow": 1}

    revoker.on_revoke("slow", hangs_first_time)

    async def main() -> tuple[bool, dict[str, int], bool]:
        first = asyncio.ensure_future(revoker.revoke_now(DEVICE, "registry"))
        while not hook_tasks:
            await asyncio.sleep(0)
        joiner = asyncio.ensure_future(revoker.revoke_now(DEVICE, "admin"))
        await asyncio.sleep(0)  # one loop step: the joiner now waits on the first run
        first.cancel()
        answer = await joiner
        first_hook = hook_tasks[0]
        assert first_hook is not None
        await asyncio.wait((first_hook,))
        return first.cancelled(), answer, first_hook.cancelled()

    first_cancelled, answer, first_hook_cancelled = asyncio.run(asyncio.wait_for(main(), 5))
    assert first_cancelled is True and first_hook_cancelled is True
    assert answer == {"slow": 1, "sessions_closed": 0}  # the first run's close already took the session
    assert len(hook_tasks) == 2 and table.closed == [(DEVICE, CLOSE_REVOKED)] * 2
    assert seen["audits"] == [(DEVICE, "admin", {"slow": 1, "sessions_closed": 0})]


def test_the_default_audit_is_one_info_line_with_id_reason_and_counts_only(caplog):
    caplog.set_level("INFO", logger="glasses.revoke")
    revoker = Revoker(deny=lambda _d: None, known=lambda _d: True)
    revoker.bind(Table(DEVICE))
    asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    lines = [r.getMessage() for r in caplog.records if r.name == "glasses.revoke" and r.levelname == "INFO"]
    assert len(lines) == 1 and DEVICE in lines[0] and "admin" in lines[0] and "sessions_closed=1" in lines[0]


class _BadMapping(dict[str, int]):
    """A hook's answer whose own ``get`` raises (in-process hook code, as T1.63b hooks will be)."""

    def __init__(self, error: BaseException) -> None:
        super().__init__()
        self._error = error

    def get(self, *_args: Any) -> Any:
        raise self._error


@pytest.mark.parametrize("error", [RuntimeError("planted-get-text-5113"), asyncio.CancelledError()])
def test_a_hook_answer_whose_get_raises_is_a_failed_hook_and_the_run_still_audits_and_answers_once(error, caplog):
    revoker, seen = _revoker()

    async def bad(_device_id: str) -> dict[str, int]:
        return _BadMapping(error)

    async def good(_device_id: str) -> dict[str, int]:
        return {"good": 2}

    revoker.on_revoke("bad_answer", bad)
    revoker.on_revoke("good", good)

    async def twice() -> list[dict[str, int]]:
        return [await revoker.revoke_now(DEVICE, "admin"), await revoker.revoke_now(DEVICE, "registry")]

    first, second = asyncio.run(asyncio.wait_for(twice(), 5))
    assert first == second == {"good": 2, "sessions_closed": 1}
    assert seen["audits"] == [(DEVICE, "admin", {"good": 2, "sessions_closed": 1})]
    assert f"hook bad_answer failed ({type(error).__name__})" in caplog.text and "planted-get" not in caplog.text
