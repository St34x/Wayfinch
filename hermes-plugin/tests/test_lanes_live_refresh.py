# SPDX-License-Identifier: Apache-2.0
"""The live lanes refresh (setting ``lanes_live_refresh``, on by default): when the 0.5 s poll of the signer's
``devices.json`` (``revoked_ids.RevokedIds``, the one reader) reads another granted-lane set for a device than its open
session was admitted with, the session is closed ``4410`` (reason ``lanes changed``) within about a second, with one
INFO line (device id, old and new lane count) and no alert; the phone reconnects at once and its new ``welcome``
carries the new lanes and agents. An equal set (same content, another order, ``*`` against the equal explicit list)
closes nothing; a revoked device keeps its ``4403``; a bad read cuts ``1001`` as before and never ``4410``; with the
setting off nothing changes. Driven over the wire through the real signer-file reader, granted against the config
lanes as ``signer_file_registry`` does."""

from __future__ import annotations

import asyncio
import json
import logging
import time
from typing import Any

import aiohttp
import pytest
from aiohttp import WSMsgType
from revoke_helpers import SignerRig, make_bad, signer_rig, signer_served
from revoked_ids_helpers import REVOKED
from server_helpers import HELLO, PING

from glasses.config_values import build
from glasses.lane_agents import AgentNames

from test_lane_agents import ROUTES

_CONFIG_LANES = ("assistant", "lab", "work")
_HELLO_2 = {**HELLO, "body": {**HELLO["body"], "protocol": 2}}  # a phone that reads welcome.agents
_LOGGER = "glasses.connections"


def _run(coro: Any) -> Any:
    return asyncio.run(asyncio.wait_for(coro, 30))


def _rig(tmp_path: Any, lanes: list[str], n: int = 1) -> SignerRig:
    s = signer_rig(tmp_path, n, _CONFIG_LANES)
    for i in range(n):
        s.put_lanes(i, lanes)
    return s


async def _welcomed(s: SignerRig, port: int, session: aiohttp.ClientSession, i: int = 0) -> tuple[Any, dict[str, Any]]:
    """Device *i* upgraded with a protocol-2 hello, and the body of its ``welcome``."""
    ws = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=s.headers(i))
    await ws.send_str(json.dumps(_HELLO_2))
    frame = await ws.receive_json(timeout=5)
    assert frame["type"] == "welcome"
    return ws, frame["body"]


async def _closed(ws: aiohttp.ClientWebSocketResponse, limit: float = 3.0) -> tuple[int | None, str, float]:
    """The close code, the close reason and when the close came (code None: no close within *limit* seconds)."""
    deadline = time.monotonic() + limit
    while (left := deadline - time.monotonic()) > 0:
        try:
            message = await ws.receive(timeout=left)
        except TimeoutError:
            break
        if message.type is WSMsgType.CLOSE:
            return message.data, message.extra or "", time.monotonic()
        if message.type in (WSMsgType.CLOSING, WSMsgType.CLOSED):
            return ws.close_code, "", time.monotonic()
    return None, "", time.monotonic()


async def _alive(ws: aiohttp.ClientWebSocketResponse) -> bool:
    """The session still answers a ``ping`` with a ``pong``."""
    await ws.send_str(json.dumps(PING))
    message = await ws.receive(timeout=3)
    return message.type is WSMsgType.TEXT and json.loads(message.data)["type"] == "pong"


async def _change(s: SignerRig, port: int, write: Any) -> tuple[int | None, str, float, bool]:
    """Device 0 welcomed, then *write* (the file change) with a reader already waiting: the close it sees, the time
    from the write to the close, and the still open socket (for a session that was not closed)."""
    async with aiohttp.ClientSession() as session:
        ws, _welcome = await _welcomed(s, port, session)
        await asyncio.sleep(0.6)  # the poll is mid-interval; the session is idle from here on
        closing = asyncio.ensure_future(_closed(ws, limit=1.5))
        changed = time.monotonic()
        write()
        code, reason, at = await closing
        alive = code is None and await _alive(ws)
        return code, reason, at - changed, alive


def _lane_lines(caplog: pytest.LogCaptureFixture) -> list[str]:
    return [r.getMessage() for r in caplog.records if r.name == _LOGGER and "lanes changed" in r.getMessage()]


def _served_change(s: SignerRig, write: Any, refresh: bool = True) -> tuple[int | None, str, float, bool]:
    async def _main() -> tuple[int | None, str, float, bool]:
        async with signer_served(s, lanes_live_refresh=refresh) as port:
            return await _change(s, port, write)

    return _run(_main())


def test_lanes_widened_to_the_wildcard_close_the_open_session_4410_within_a_second_with_one_count_line(
    tmp_path, caplog
):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant"])
    code, reason, elapsed, _alive_after = _served_change(s, lambda: s.put_lanes(0, ["*"]))
    assert (code, reason) == (4410, "lanes changed") and elapsed < 1.0
    device = s.devices[0][0]
    assert _lane_lines(caplog) == [f"glasses ws: lanes changed, closed 4410 (deviceId={device} lanes=1->3)"]
    assert s.alerts == []  # no alert, no notification


def test_a_lane_the_session_is_on_taken_away_closes_it_4410(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant", "lab"])
    code, reason, elapsed, _alive_after = _served_change(s, lambda: s.put_lanes(0, ["assistant"]))
    assert (code, reason) == (4410, "lanes changed") and elapsed < 1.0
    assert len(_lane_lines(caplog)) == 1 and _lane_lines(caplog)[0].endswith("lanes=2->1)")


@pytest.mark.parametrize(
    ("before", "after"),
    [
        (["assistant", "lab"], None),  # the same content rewritten (a new inode)
        (["assistant", "lab"], ["lab", "assistant"]),  # another order only
        (["*"], ["assistant", "lab", "work"]),  # the wildcard against the equal explicit list
        (["assistant", "lab", "work"], ["*"]),
    ],
)
def test_a_rewrite_with_the_same_granted_set_leaves_the_session_open(tmp_path, caplog, before, after):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, before)
    reads = s.reads[0]

    def _write() -> None:
        if after is None:
            s.put(s.good)
        else:
            s.put_lanes(0, after)

    code, _reason, _elapsed, alive = _served_change(s, _write)
    assert code is None and alive and _lane_lines(caplog) == []
    assert s.reads[0] >= reads + 2  # the load and the re-read of the rewritten file: the poll did read it


def test_a_device_revoked_and_regranted_in_one_write_is_closed_4403_only(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant"])
    code, _reason, elapsed, _alive_after = _served_change(s, lambda: s.put_lanes(0, ["*"], REVOKED))
    assert code == 4403 and elapsed < 1.0  # the phone wipes on 4403 as before
    assert _lane_lines(caplog) == []


def test_a_bad_file_read_never_closes_4410_and_keeps_the_1001_cut(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant"])
    code, _reason, _elapsed, _alive_after = _served_change(s, lambda: make_bad(s, "malformed"))
    assert code == 1001 and _lane_lines(caplog) == [] and s.alerts == ["registry_bad"]


def test_with_the_setting_off_a_lane_change_leaves_the_session_open(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant"])
    code, _reason, _elapsed, alive = _served_change(s, lambda: s.put_lanes(0, ["*"]), refresh=False)
    assert code is None and alive and _lane_lines(caplog) == []
    assert build({}).lanes_live_refresh is True and build({"lanes_live_refresh": False}).lanes_live_refresh is False


def test_the_reconnect_gets_the_new_lanes_and_agents_and_is_not_cut_again(tmp_path, caplog):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant"], n=2)

    async def _main() -> tuple[int | None, dict[str, Any], dict[str, Any], int | None, bool]:
        names = AgentNames(ROUTES)
        async with signer_served(s, lanes_live_refresh=True, agent_names=names) as port, aiohttp.ClientSession() as c:
            ws, first = await _welcomed(s, port, c)
            closing = asyncio.ensure_future(_closed(ws))
            s.put_lanes(0, ["*"])
            code, _reason, _at = await closing
            again, second = await _welcomed(s, port, c)  # the phone's ReconnectNow
            other = asyncio.ensure_future(_closed(again, limit=1.5))
            s.put_lanes(1, ["lab"])  # a later change of another device: the new session's own lanes are equal
            later, _reason, _at = await other
            return code, first, second, later, later is None and await _alive(again)

    code, first, second, later, alive = _run(_main())
    assert code == 4410 and first["lanes"] == ["assistant"]
    assert second["lanes"] == list(_CONFIG_LANES)
    agents = [(a["lane"], a["profile"]) for a in second["agents"]]
    assert agents == [("assistant", "default"), ("lab", "lab"), ("work", "work")]
    assert later is None and alive and len(_lane_lines(caplog)) == 1


def test_a_connection_admitted_with_lanes_the_current_read_does_not_grant_is_closed_4410_before_its_welcome(
    tmp_path, caplog
):
    caplog.set_level(logging.INFO, logger=_LOGGER)
    s = _rig(tmp_path, ["assistant"])

    async def _main() -> tuple[int | None, str]:
        stale = frozenset({"assistant", "lab"})  # what the poll's current read grants: not what it upgraded with
        async with signer_served(s, granted_now=lambda _id: stale) as port, aiohttp.ClientSession() as session:
            ws = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=s.headers(0))
            code, reason, _at = await _closed(ws)
            return code, reason

    assert _run(_main()) == (4410, "lanes changed")  # the phone reconnects at once and authenticates afresh
    assert _lane_lines(caplog) == [f"glasses ws: lanes changed, closed 4410 (deviceId={s.devices[0][0]} lanes=1->2)"]
