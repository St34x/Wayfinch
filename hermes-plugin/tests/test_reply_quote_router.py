# SPDX-License-Identifier: Apache-2.0
"""A ``msg.in.replyTo`` through the adapter's router (stand-in Hermes modules, as ``test_files_adapter.py``): a level-5
device's quote becomes the event's ``reply_to_*`` fields, a lower device's quote is ignored and the text still goes on,
the device and lane stay the authenticated ones whatever ``id`` and ``author`` say, the log line holds the id only; and
``welcome.limits.maxQuoteChars`` goes to a level-5 device only."""

from __future__ import annotations

import asyncio
import copy
import json
import logging
import sys
from types import SimpleNamespace
from typing import Any

import pytest
from aiohttp.test_utils import TestClient, TestServer
from server_auth_helpers import creds
from server_helpers import HELLO, MSG_IN, SCHEMA, wiring

from glasses.lane_agents import AgentNames
from glasses.server import build_app

from test_adapter import ROUTER_MODULE, adapter_module, new_adapter  # noqa: F401 - the fixture is used by name

QUOTED_ID = "01JABCDEFGHJKMNPQRSTVWXYZ1"
PLANTED = "planted-quote-5521 <script>alert(1)</script>"
_EXTRA = {"lanes": ["assistant"], "home_lane": "assistant"}


def _routed(adapter_module, extra: dict[str, Any] | None = None):  # noqa: F811 - the imported fixture
    router_module = sys.modules[ROUTER_MODULE]
    router_module.MessageEvent = lambda **fields: SimpleNamespace(_gateway_accepted=None, **fields)
    adapter = new_adapter(adapter_module, {**_EXTRA, **(extra or {})})
    sent: list[dict[str, Any]] = []
    adapter.router.bind(SimpleNamespace(send=lambda _d, text: sent.append(json.loads(text)) or True), SCHEMA)
    return adapter, sent


def _frame(reply_to: dict[str, Any]) -> dict[str, Any]:
    body = {**MSG_IN["body"], "text": "yes, rerun them", "replyTo": reply_to}
    return {**MSG_IN, "lane": "assistant", "body": body}


def _quote(**extra: Any) -> dict[str, Any]:
    return {"id": QUOTED_ID, "author": "agent", "kind": "text", "text": PLANTED, **extra}


def _send(adapter, device, frame, level: int) -> Any:
    adapter.router.names.hello(device.device_id, level)
    asyncio.run(adapter.router.on_frame(device, frame))
    (event,) = adapter.handed_on
    return event


def test_a_level_5_reply_becomes_hermes_reply_fields_and_the_text_is_unchanged(adapter_module, tmp_path, caplog):  # noqa: F811 - the imported fixture, used by name
    w = wiring(tmp_path, ("assistant",))
    adapter, sent = _routed(adapter_module)
    with caplog.at_level(logging.INFO):
        event = _send(adapter, w.device, _frame(_quote()), 5)
    assert sent == []
    assert (event.text, event.message_id, event.user_id) == ("yes, rerun them", MSG_IN["id"], w.device.device_id)
    assert (event.reply_to_message_id, event.reply_to_text, event.reply_to_is_own_message) == (QUOTED_ID, PLANTED, True)
    assert event.allow_gateway_control is False
    assert f"replyTo id={QUOTED_ID} handed on" in caplog.text
    assert "planted-quote-5521" not in caplog.text
    assert adapter.router.reply_of == {}


def test_a_level_4_device_s_reply_is_ignored_and_its_text_still_goes_on(adapter_module, tmp_path, caplog):  # noqa: F811 - the imported fixture, used by name
    w = wiring(tmp_path, ("assistant",))
    adapter, sent = _routed(adapter_module)
    with caplog.at_level(logging.INFO):
        event = _send(adapter, w.device, _frame(_quote()), 4)
    assert sent == [] and event.text == "yes, rerun them"
    assert not hasattr(event, "reply_to_message_id") and not hasattr(event, "reply_to_text")
    assert f"replyTo id={QUOTED_ID} ignored (device level 4)" in caplog.text
    assert "planted-quote-5521" not in caplog.text


def test_the_quote_is_cut_to_the_setting_of_the_running_adapter(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w = wiring(tmp_path, ("assistant",))
    adapter, _sent = _routed(adapter_module, {"reply": {"quote_max_chars": 10}})
    event = _send(adapter, w.device, _frame(_quote(text="\x1b[31m" + "q" * 40)), 5)
    assert event.reply_to_text == "[31m" + "q" * 6 + "…"


def test_a_file_quote_of_his_own_message(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w = wiring(tmp_path, ("assistant",))
    adapter, _sent = _routed(adapter_module)
    quote = {"id": QUOTED_ID, "author": "user", "kind": "file", "file": {"name": "report-test.pdf", "size": 42}}
    event = _send(adapter, w.device, _frame(quote), 5)
    assert event.reply_to_text == "File: report-test.pdf (42 bytes)" and event.reply_to_is_own_message is False


def test_id_and_author_never_route_or_authorise(adapter_module, tmp_path):  # noqa: F811 - the imported fixture, used by name
    w = wiring(tmp_path, ("assistant",))
    adapter, _sent = _routed(adapter_module)
    other_device_like = "01" + "Z" * 24  # any ULID: the phone's word, never a key
    event = _send(adapter, w.device, _frame(_quote(id=other_device_like)), 5)
    assert event.user_id == w.device.device_id and event.source.user_id == w.device.device_id
    assert event.source.chat_id == "glasses:assistant" and event.message_id == MSG_IN["id"]
    assert event.reply_to_message_id == other_device_like


def test_a_frame_without_reply_to_has_no_reply_fields_and_no_log_line(adapter_module, tmp_path, caplog):  # noqa: F811 - the imported fixture, used by name
    w = wiring(tmp_path, ("assistant",))
    adapter, _sent = _routed(adapter_module)
    adapter.router.names.hello(w.device.device_id, 5)
    with caplog.at_level(logging.INFO):
        asyncio.run(adapter.router.on_frame(w.device, {**MSG_IN, "lane": "assistant"}))
    (event,) = adapter.handed_on
    assert not hasattr(event, "reply_to_text") and "replyTo" not in caplog.text


async def _welcome_limits(app: object, token: str, protocol: int) -> dict[str, int]:
    hello = copy.deepcopy(HELLO)
    hello["body"]["protocol"] = protocol
    async with TestClient(TestServer(app, host="127.0.0.1")) as client:  # type: ignore[arg-type]
        ws = await client.ws_connect("/ws", headers=creds(token))
        await ws.send_str(json.dumps(hello))
        welcome = json.loads((await ws.receive()).data)
        await ws.close()
        return welcome["body"]["limits"]


@pytest.mark.parametrize(
    ("protocol", "chars", "expected"),
    [(5, 500, 500), (5, 0, 0), (6, 2048, 2048), (4, 500, None), (1, 500, None), (5, None, None)],
)
def test_the_welcome_announces_max_quote_chars_only_to_a_level_5_device(tmp_path, protocol, chars, expected):
    w = wiring(tmp_path)
    app = build_app(w.deps(agent_names=AgentNames(quote_max_chars=chars)))
    limits = asyncio.run(_welcome_limits(app, w.token, protocol))
    assert limits.get("maxQuoteChars") == expected
    assert limits["maxFrame"] == 65_536


def test_the_router_hands_the_setting_to_the_welcome(adapter_module):  # noqa: F811 - the imported fixture, used by name
    adapter = new_adapter(adapter_module, {**_EXTRA, "reply": {"quote_max_chars": 77}})
    assert adapter.router.names.quote_max_chars == 77
