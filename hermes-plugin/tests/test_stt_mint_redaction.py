# SPDX-License-Identifier: Apache-2.0
"""Key and credential canaries (SAT-DT-165-02, -05, -07) and the timeout kill of the child's process group."""

from __future__ import annotations

import asyncio
import json
import logging
import os
import time
from pathlib import Path

import pytest
from fakes.fake_soniox_auth import PLACEHOLDER, SENTINEL_KEY
from stt_mint_helpers import CLIENT_ID, CLIENT_SECRET, SESSION_ID, make_rig, mint, mint_lines, minter_for

from glasses.stt import Grant, MintRequest, Refusal

CANARIES = (SENTINEL_KEY, CLIENT_SECRET, CLIENT_ID, PLACEHOLDER)


@pytest.fixture(autouse=True)
def _all_levels(caplog):
    caplog.set_level(logging.DEBUG)


def _files_text(root: Path, skip: tuple[Path, ...]) -> str:
    texts = []
    for path in root.rglob("*"):
        if path.is_file() and not any(path.is_relative_to(s) for s in skip):
            texts.append(path.read_bytes().decode("utf-8", "replace"))
    return "\n".join(texts)


def test_key_is_in_the_grant_only(tmp_path, caplog, capfd):
    rig = make_rig(tmp_path, "201")
    grant = mint(minter_for(rig))
    assert isinstance(grant, Grant) and grant.api_key == SENTINEL_KEY
    assert SENTINEL_KEY not in repr(grant) and SENTINEL_KEY not in str(grant)
    seen = caplog.text + "".join(capfd.readouterr())
    for canary in CANARIES:
        assert canary not in seen
    # the plugin writes nothing: the only files are the fake's record and the canary credentials themselves
    assert all(c not in _files_text(tmp_path, (rig.record, rig.creds)) for c in CANARIES)
    assert [line.split(" expires")[0] for line in mint_lines(caplog)] == ["minted ok http=201"]


@pytest.mark.parametrize(
    ("step", "line"), [("stderr-canary", "http=500 reason=exit"), ("stdout-canary", "http=none reason=exit")]
)
def test_child_output_holding_the_key_is_never_logged(tmp_path, caplog, capfd, step, line):
    rig = make_rig(tmp_path, step)
    assert mint(minter_for(rig)) == Refusal("provider_error")
    seen = caplog.text + "".join(capfd.readouterr())
    assert SENTINEL_KEY not in seen and "error body" not in seen
    assert mint_lines(caplog) == ["minted failed " + line]


def test_refusal_and_log_carry_no_exception_text(tmp_path, caplog):
    rig = make_rig(tmp_path, "201-garbage")
    result = mint(minter_for(rig))
    assert result == Refusal("provider_error") and SENTINEL_KEY not in repr(result)
    assert all(r.exc_info is None and r.exc_text is None for r in caplog.records)


def _state(pid: int) -> str:
    try:
        return Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0]
    except FileNotFoundError:
        return "gone"


async def _watch(record: Path, seen: dict[str, object]) -> None:
    """Read both pids and their /proc cmdline while the hanging child and grandchild are alive."""
    while not (record / "pids-0.json").exists():
        await asyncio.sleep(0.02)
    await asyncio.sleep(0.2)
    pids = json.loads((record / "pids-0.json").read_text())
    seen["pids"] = pids
    seen["cmdline"] = [Path(f"/proc/{pid}/cmdline").read_bytes() for pid in pids.values()]


async def _timed_mint(rig, ticks: list[float]) -> tuple[object, float, dict[str, object]]:
    seen: dict[str, object] = {}

    async def ticker() -> None:
        while True:
            ticks.append(time.monotonic())
            await asyncio.sleep(0.05)

    tick_task = asyncio.create_task(ticker())
    watch_task = asyncio.create_task(_watch(rig.record, seen))
    started = time.monotonic()
    result = await minter_for(rig).mint(MintRequest(SESSION_ID, 60, 35))
    elapsed = time.monotonic() - started
    tick_task.cancel()
    await watch_task
    return result, elapsed, seen


def test_timeout_kills_the_group_and_is_not_retried(tmp_path, caplog):
    rig = make_rig(tmp_path, "hang", timeout_s=1)
    ticks: list[float] = []
    result, elapsed, seen = asyncio.run(_timed_mint(rig, ticks))
    assert result == Refusal("provider_error")
    assert elapsed < 1 + 2
    assert len(ticks) >= 10  # the loop kept running while the child hung
    pids = seen["pids"]
    assert isinstance(pids, dict) and set(pids) == {"child", "grandchild"}
    for pid in pids.values():
        assert _state(pid) in ("gone", "Z"), pid  # a zombie is dead: an orphan waits for its reaper
        if _state(pid) == "gone":
            with pytest.raises(ProcessLookupError):
                os.kill(pid, 0)
    cmdlines = b"\0".join(seen["cmdline"])  # type: ignore[arg-type]
    for canary in (*CANARIES, SESSION_ID):
        assert canary.encode() not in cmdlines
    assert len(rig.spawns()) == 1 and rig.sleeps == []
    assert mint_lines(caplog) == ["minted failed http=none reason=timeout"]
