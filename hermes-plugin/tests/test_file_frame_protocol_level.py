# SPDX-License-Identifier: Apache-2.0
"""``msg.out.file`` by protocol level (protocol/README.md, "Attachments", Compatibility): an agent file reaches a device
whose last ``hello.protocol`` is 4 or more with ``file``; a device that said less gets the same answer with its text
line (``File: <name>``) and no ``file``, live and when a stored frame is replayed to it; a device with no ``hello``
since the start keeps ``file`` in the stored frame, and its replay decides at its next ``hello``."""

from __future__ import annotations

import asyncio
import json
from typing import Any

from server_helpers import SCHEMA

from glasses import outbound
from glasses.envelope_encode import encode
from glasses.lane_agents import ATTACHMENTS_PROTOCOL, AgentNames

from test_adapter import adapter_module  # noqa: F401 - the fixture is used by name
from test_files_adapter import _agent_file, _sending

OLD, LEVEL_4, LEVEL_5, UNKNOWN = "0000000000000003", "0000000000000004", "0000000000000005", "00000000000000ff"
_HEADER = (7, "01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-11-23T07:00:00Z")
_FILE = {
    "fileId": "01JABCDEFGHJKMNPQRSTVWXYZ2",
    "name": "report.pdf",
    "size": 15,
    "mime": "application/pdf",
    "kind": "document",
    "expiresAt": "2026-11-24T07:00:00Z",
}


def _frames_for(adapter_module, tmp_path, levels: dict[str, int]) -> dict[str, dict[str, Any]]:  # noqa: F811 - the parameter carries the imported fixture's name; the tests pass their fixture in
    """One ``send_document`` of the agent, its frame built for each device of *levels* (absent level = no hello)."""
    adapter, _store, frames = _sending(adapter_module, tmp_path)
    built: dict[str, dict[str, Any]] = {}
    for device_id, level in levels.items():
        if level:
            adapter.router.names.hello(device_id, level)

    async def _send(_devices, _lane, build) -> bool:
        for device_id in levels:
            built[device_id] = json.loads(build(device_id, 1))  # encoded against the schema: a valid frame
        return True

    adapter._edge.outbox.send = _send
    result = asyncio.run(adapter.send_document("glasses:assistant", _agent_file(tmp_path, "report.pdf")))
    assert result.success is True and frames == []
    return built


def test_a_level_3_device_gets_the_file_line_without_file_and_level_4_and_5_get_the_file(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    built = _frames_for(adapter_module, tmp_path, {OLD: 3, LEVEL_4: 4, LEVEL_5: 5})
    old, four, five = built[OLD]["body"], built[LEVEL_4]["body"], built[LEVEL_5]["body"]
    assert "file" not in old and old["text"] == "File: report.pdf" and old["kind"] == "answer"
    assert four["file"]["name"] == five["file"]["name"] == "report.pdf"
    assert four["file"]["fileId"] == five["file"]["fileId"] and four["text"] == five["text"] == "File: report.pdf"
    assert {k: v for k, v in four.items() if k != "file"} == old  # the rest of the answer is the same


def test_a_device_with_no_hello_since_the_start_keeps_the_file_in_its_stored_frame(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    built = _frames_for(adapter_module, tmp_path, {UNKNOWN: 0, OLD: 1})
    assert built[UNKNOWN]["body"]["file"]["name"] == "report.pdf"
    assert "file" not in built[OLD]["body"] and "agent" not in built[OLD]["body"]


def test_the_level_of_attachments_is_4_and_drops_file_follows_the_last_hello():
    names = AgentNames()
    assert ATTACHMENTS_PROTOCOL == 4 and names.drops_file(UNKNOWN) is False
    names.hello(LEVEL_4, 3)
    assert names.drops_file(LEVEL_4) is True
    names.hello(LEVEL_4, 4)  # the same phone after an app update
    assert names.drops_file(LEVEL_4) is False
    names.hello(LEVEL_4, 255)
    assert names.drops_file(LEVEL_4) is False


def _answer(with_file: bool, agent: str | None) -> str:
    frame = outbound.msg_out("File: report.pdf", "glasses:assistant", None, _HEADER)
    if with_file:
        frame["body"] = {**frame["body"], "file": _FILE}  # type: ignore[typeddict-unknown-key]
    return encode(outbound.with_agent(frame, agent), SCHEMA)


def test_a_stored_file_frame_replayed_below_level_4_is_byte_identical_to_one_built_without_file():
    names = AgentNames()
    stored, other = _answer(True, None), encode(outbound.msg_out("hi", "glasses:assistant", None, _HEADER), SCHEMA)
    names.hello(OLD, 3)
    assert names.replay(OLD, [stored, other], SCHEMA) == [_answer(False, None), other]
    names.hello(LEVEL_4, 4)
    assert names.replay(LEVEL_4, [stored], SCHEMA) == [stored]  # a level-4 device keeps it, untouched
    names.hello(OLD, 1)  # below level 2 as well: neither agent nor file
    assert names.replay(OLD, [_answer(True, "work")], SCHEMA) == [_answer(False, None)]
