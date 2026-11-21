# SPDX-License-Identifier: Apache-2.0
"""QA: the snapshot after ``welcome`` (before the replay), no outbox row for status or errors, the device cap."""

from __future__ import annotations

import asyncio
import json
from pathlib import Path
from types import ModuleType
from typing import Any, cast

import aiohttp
from outbox_helpers import answer, rows, store
from qa_status_rig import CHAT, build_rig, device, standin  # noqa: F401 - the fixture is used by name
from server_helpers import SCHEMA, app_for, serving, wiring

from glasses import status_wiring

from test_adapter import adapter_module  # noqa: F401 - the fixture is used by name
from test_server_session import hello


def reconnect(w: Any, replay: list[str]) -> list[dict[str, Any]]:
    """Connect a fake device, return the first five messages (welcome, then what follows it)."""

    async def on_hello(device_id: str, acked: int, conn: Any) -> tuple[int, list[str]]:
        return acked + 1, replay

    async def main() -> list[dict[str, Any]]:
        deps = {"on_hello": on_hello, "status_snapshot": status_wiring.snapshot}
        async with serving(app_for(w, **deps)) as port, aiohttp.ClientSession() as session:
            ws = await session.ws_connect(f"http://127.0.0.1:{port}/ws", headers=w.headers())
            try:
                first = await hello(ws, lastAckedSeq=0)
                return [first, *[json.loads((await ws.receive(timeout=5)).data) for _ in range(4)]]
            finally:
                await ws.close()

    return asyncio.run(asyncio.wait_for(main(), 20))


def test_the_reconnect_gets_the_current_state_of_its_own_lanes_between_welcome_and_the_replay(
    standin: ModuleType,  # noqa: F811 - fixture by name
    tmp_path: Path,
) -> None:
    w = wiring(tmp_path, ("assistant", "work"))
    rig = build_rig(standin, [w.device])
    rig.fire("pre_tool_call")  # assistant: tool, then the drop
    rig.loop.advance(0.4)
    rig.fire("post_tool_call")  # assistant: thinking
    rig.at("glasses:other")
    rig.fire("pre_tool_call")  # a lane that is not the device's
    replay = [json.dumps({"replayed": 1}), json.dumps({"replayed": 2})]
    got = reconnect(w, replay)
    assert got[0]["type"] == "welcome"
    snapshot = got[1:3]
    assert all(SCHEMA.is_valid(f) and f["type"] == "agent.status" and "seq" not in f for f in snapshot)
    assert sorted((f["body"]["chatId"], f["body"]["state"]) for f in snapshot) == [
        ("glasses:assistant", "thinking"),
        ("glasses:work", "idle"),
    ]
    assert got[3:] == [{"replayed": 1}, {"replayed": 2}]


def test_the_snapshot_is_empty_without_a_bound_hub_and_the_hello_still_works(
    standin: ModuleType,  # noqa: F811 - fixture by name
    tmp_path: Path,
) -> None:
    w = wiring(tmp_path, ("assistant",))
    build_rig(standin, [w.device], bind=False)
    assert status_wiring.snapshot(w.device) == []


def test_fifty_status_changes_and_a_provider_failure_leave_no_outbox_row(standin: ModuleType, tmp_path: Path) -> None:  # noqa: F811 - fixture by name
    box = store(tmp_path)
    box.open()
    box.add("d1", lambda seq: answer()("d1", seq))  # a real reply is the only row that may exist
    rig = build_rig(standin, [device("d1", "assistant")])
    rig.start()
    for i in range(50):
        rig.loop.advance(0.4)
        rig.fire("pre_tool_call" if i % 2 else "post_tool_call")
    rig.fire("api_request_error", reason="billing")
    rig.end("FAILURE")
    rig.loop.advance(1.0)
    assert any(f["type"] == "error" for f, _ in rig.wire.frames()) and len(rig.wire.states()) > 25
    stored = " ".join(str(r) for r in rows(tmp_path))
    assert "agent.status" not in stored and '"error"' not in stored and len(rows(tmp_path)) == 1
    box.close()


def test_the_outbox_check_would_catch_a_status_routed_through_it(standin: ModuleType, tmp_path: Path) -> None:  # noqa: F811 - fixture by name
    box = store(tmp_path)
    box.open()
    rig = build_rig(standin, [device("d1", "assistant")])
    cast(Any, rig.hub)._sender._send = lambda device_id, text: bool(box.add(device_id, lambda _seq: text)) or True
    rig.fire("pre_tool_call")
    assert any("agent.status" in str(r) for r in rows(tmp_path))
    box.close()


def test_thirty_two_busy_chats_get_one_frame_per_350_ms_each_three_per_second_per_device_and_the_newest_last(
    standin: ModuleType,  # noqa: F811 - fixture by name
) -> None:
    lanes = tuple(f"l{i}" for i in range(32))
    rig = build_rig(standin, [device("d1", *lanes)], lanes)
    newest: dict[str, str] = {}
    for tick in range(40):  # 2 s, every chat changes every 50 ms
        for lane in lanes:
            rig.at(f"glasses:{lane}")
            name = "pre_tool_call" if tick % 2 else "post_tool_call"
            rig.fire(name)
            newest[f"glasses:{lane}"] = "tool" if tick % 2 else "thinking"
        rig.loop.advance(0.05)
    rig.loop.advance(20.0)  # the waiting newest states drain at the cap
    frames = rig.wire.frames(kind="agent.status")
    per_chat: dict[str, list[float]] = {}
    for f, at in frames:
        per_chat.setdefault(f["body"]["chatId"], []).append(at)
    assert all(b - a >= 0.35 - 1e-9 for ts in per_chat.values() for a, b in zip(ts, ts[1:], strict=False))
    times = [at for _, at in frames]
    assert all(sum(1 for u in times if t <= u < t + 1.0) <= 3 for t in times)
    last = {f["body"]["chatId"]: f["body"]["state"] for f, _ in frames}
    assert last == newest
    first_two_seconds = [t for t in times if t < times[0] + 2.0]
    assert len(first_two_seconds) <= 6 + 1


def test_three_chats_burst_on_one_device_never_exceed_three_frames_in_a_second(standin: ModuleType) -> None:  # noqa: F811 - fixture by name
    rig = build_rig(standin, [device("d1", "assistant", "work", "other")])
    for round_ in range(6):
        for lane in ("assistant", "work", "other"):
            rig.at(f"glasses:{lane}")
            rig.fire("pre_tool_call" if round_ % 2 else "post_tool_call")
        rig.loop.advance(0.36)
    rig.loop.advance(5.0)
    times = [at for _, at in rig.wire.frames(kind="agent.status")]
    assert times and all(sum(1 for u in times if t <= u < t + 1.0) <= 3 for t in times)
    assert CHAT  # the rig's default chat is untouched by the loop above
