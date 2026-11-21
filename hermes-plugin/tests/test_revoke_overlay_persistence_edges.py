# SPDX-License-Identifier: Apache-2.0
"""QA edges of ``revoke_now`` over the REAL ``DenyOverlay`` (T1.63a, QA round of night B1): the entry persists and a new
overlay over the dir denies the id (SAT-SC-07 overlay half); an unknown id writes no file; a read-only state dir or a
registry that cannot be read does not stop the cut; a hook cannot overwrite the cut's own ``sessions_closed``;
concurrent and repeated revokes count the session once; a failing audit callable is not fatal.
"""

from __future__ import annotations

import asyncio
import os
import stat
from pathlib import Path
from typing import Any

from glasses.registry_parse import RegistryCorruptError
from glasses.registry_signer_file import OVERLAY_NAME, DenyOverlay
from glasses.revoke import CLOSE_REVOKED, SESSIONS, Revoker

DEVICE = "0123456789abcdef"
OTHER = "fedcba9876543210"


class Table:
    def __init__(self, *live: str) -> None:
        self.live, self.closed, self.halted = set(live), [], []

    def halt(self, device_id: str) -> None:
        self.halted.append(device_id)

    async def close_device(self, device_id: str, code: int) -> bool:
        self.closed.append((device_id, code))
        await asyncio.sleep(0)
        had = device_id in self.live
        self.live.discard(device_id)
        return had


def _state(tmp_path: Path) -> Path:
    state = tmp_path / "state"
    state.mkdir(mode=0o700)
    return state


def _revoker(state: Path, table: Table, known: Any = None, **kwargs: Any) -> tuple[Revoker, list[Any]]:
    audits: list[Any] = []
    kwargs.setdefault("audit", lambda d, why, counts: audits.append((d, why, dict(counts))))
    revoker = Revoker(DenyOverlay(state).deny, known or (lambda d: d in (DEVICE, OTHER)), **kwargs)
    revoker.bind(table)
    return revoker, audits


def test_a_revoked_known_id_persists_0600_and_a_new_overlay_over_the_dir_denies_it(tmp_path):
    state, table = _state(tmp_path), Table(DEVICE)
    revoker, audits = _revoker(state, table)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert counts == {SESSIONS: 1} and table.closed == [(DEVICE, CLOSE_REVOKED)]
    assert stat.S_IMODE(os.stat(state / OVERLAY_NAME).st_mode) == 0o600
    again = DenyOverlay(state)  # the instance restarted over the same state dir
    assert again.is_denied(DEVICE) and not again.is_denied(OTHER)
    assert audits == [(DEVICE, "admin", {SESSIONS: 1})]


def test_an_unknown_id_writes_no_overlay_file_is_counted_zero_and_is_not_kept_in_memory(tmp_path):
    state, table = _state(tmp_path), Table()
    revoker, audits = _revoker(state, table, known=lambda _d: False)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert counts == {SESSIONS: 0} and not (state / OVERLAY_NAME).exists() and os.listdir(state) == []
    assert revoker.is_revoked(DEVICE) is False and revoker.count == 0  # QA F5: no unbounded memory
    assert audits == [(DEVICE, "admin", {SESSIONS: 0})]


def test_an_unreadable_registry_leaves_no_record_and_says_so_but_the_session_is_still_cut_4403(tmp_path):
    """QA F4: the cut and the in-memory flip happen; the counts carry ``overlay_failed`` (the admin socket answers
    ``not_persisted``), and a later call of the same id tries the write again."""
    state, table = _state(tmp_path), Table(DEVICE)
    readable = [False]

    def known(_d: str) -> bool:
        if not readable[0]:
            raise RegistryCorruptError("devices.json: not valid JSON")
        return True

    revoker, audits = _revoker(state, table, known=known)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert counts == {SESSIONS: 1, "overlay_failed": 1} and table.closed == [(DEVICE, 4403)]
    assert revoker.is_revoked(DEVICE) is True and not (state / OVERLAY_NAME).exists()
    readable[0] = True
    assert asyncio.run(revoker.revoke_now(DEVICE, "admin")) == {SESSIONS: 1}
    assert DenyOverlay(state).is_denied(DEVICE) and len(audits) == 1 and table.closed == [(DEVICE, 4403)]


def test_a_read_only_state_dir_still_cuts_and_a_later_revoke_of_any_id_writes_both(tmp_path):
    state, table = _state(tmp_path), Table(DEVICE, OTHER)
    revoker, audits = _revoker(state, table)
    os.chmod(state, 0o500)
    try:
        counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
        assert counts == {SESSIONS: 1, "overlay_failed": 1} and (DEVICE, 4403) in table.closed
        assert not (state / OVERLAY_NAME).exists() and revoker.is_revoked(DEVICE) is True
    finally:
        os.chmod(state, 0o700)
    asyncio.run(revoker.revoke_now(OTHER, "admin"))  # the overlay's only retry trigger today: another deny
    again = DenyOverlay(state)
    assert again.is_denied(DEVICE) and again.is_denied(OTHER) and len(audits) == 2


def test_a_hook_cannot_overwrite_the_cuts_own_sessions_closed_count(tmp_path):
    """QA F3 / REV S3 / SEC S3: a hook adds only the count of its own registered name."""
    state, table = _state(tmp_path), Table(DEVICE)
    revoker, audits = _revoker(state, table)

    async def lying(_device: str) -> dict[str, int]:
        return {SESSIONS: 99, "extra": 2, "lying": 2**40}

    revoker.on_revoke("lying", lying)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert counts == {SESSIONS: 1, "lying": 2**31 - 1}  # its own name only, clamped to the wire maximum
    assert audits[0][2] == counts


def test_hook_results_with_bad_names_values_or_types_are_dropped_not_merged(tmp_path):
    state, table = _state(tmp_path), Table(DEVICE)
    revoker, _audits = _revoker(state, table)

    async def messy(_device: str) -> dict[Any, Any]:
        return {"messy": 3, "Bad-Name": 1, "neg": -1, "flt": 1.5, "flag": True, 7: 1, "tok_" + "x" * 40: 1}

    async def negative(_device: str) -> dict[str, Any]:
        return {"negative": -1}

    async def flag(_device: str) -> dict[str, Any]:
        return {"flag": True}

    async def not_a_mapping(_device: str) -> Any:
        return [1, 2, 3]

    for name, hook in (("messy", messy), ("negative", negative), ("flag", flag), ("listy", not_a_mapping)):
        revoker.on_revoke(name, hook)
    counts = asyncio.run(revoker.revoke_now(DEVICE, "admin"))
    assert counts == {SESSIONS: 1, "messy": 3}


def test_two_concurrent_revokes_of_one_session_are_one_run_and_one_audit_entry(tmp_path):
    state, table = _state(tmp_path), Table(DEVICE)
    revoker, audits = _revoker(state, table)

    async def main() -> list[dict[str, int]]:
        return list(await asyncio.gather(revoker.revoke_now(DEVICE, "admin"), revoker.revoke_now(DEVICE, "admin")))

    first, second = asyncio.run(main())
    assert first == second == {SESSIONS: 1} and len(audits) == 1 and table.closed == [(DEVICE, 4403)]
    assert DenyOverlay(state).denied_at(DEVICE) is not None


def test_a_raising_audit_callable_does_not_lose_the_counts_or_the_next_revoke(tmp_path):
    state, table = _state(tmp_path), Table(DEVICE, OTHER)

    def broken(_d: str, _why: str, _counts: Any) -> None:
        raise OSError("disk gone")

    revoker, _audits = _revoker(state, table, audit=broken)
    assert asyncio.run(revoker.revoke_now(DEVICE, "admin")) == {SESSIONS: 1}
    assert asyncio.run(revoker.revoke_now(OTHER, "admin")) == {SESSIONS: 1}


def test_a_raising_halt_does_not_stop_the_deny_the_close_or_the_audit(tmp_path):
    state, table = _state(tmp_path), Table(DEVICE)

    def broken(_device: str) -> None:
        raise RuntimeError("queue gone")

    table.halt = broken  # type: ignore[method-assign]
    revoker, audits = _revoker(state, table)
    assert asyncio.run(revoker.revoke_now(DEVICE, "admin")) == {SESSIONS: 1}
    assert table.closed == [(DEVICE, 4403)] and revoker.is_revoked(DEVICE) and len(audits) == 1
    assert DenyOverlay(state).is_denied(DEVICE)


def test_the_audit_default_line_never_carries_the_reason_text_beyond_its_code_for_admin_or_registry(tmp_path, caplog):
    state, table = _state(tmp_path), Table(DEVICE)
    revoker = Revoker(DenyOverlay(state).deny, lambda d: d == DEVICE)
    revoker.bind(table)
    with caplog.at_level("INFO", logger="glasses.revoke"):
        asyncio.run(revoker.revoke_now(DEVICE, "registry"))
    lines = [r.getMessage() for r in caplog.records if "glasses revoke:" in r.getMessage()]
    assert lines == [f"glasses revoke: deviceId={DEVICE} reason=registry {SESSIONS}=1"]
