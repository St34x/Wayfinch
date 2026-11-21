# SPDX-License-Identifier: Apache-2.0
"""``voice.session`` refusals and failure paths on top of the mint policy: a port that raises or answers nonsense,
the same session id twice at once, a revocation that lands while the mint runs, streaming off, an unconfigured mint
child, a connection that is gone when the key is ready, and a key that must never be kept."""

from __future__ import annotations

import asyncio
import json
import logging
from types import SimpleNamespace
from typing import Any

import pytest
from server_helpers import SCHEMA

from glasses import voice_session
from glasses.config import load
from glasses.stt import Grant, MintRequest
from glasses.stt.minter import Minted, Minter, MintPolicy, Revoked
from glasses.voice_session import VoicePorts, VoiceSessions, stream_endpoint

import test_adapter
from test_voice_session_wiring import DEV, EXTRA, KEY, SESSION, GatedPort, Table, holds

adapter_module = test_adapter.adapter_module  # the fixture of test_adapter, used by name as a test argument
SID = SESSION["body"]["sessionId"]
OTHER = "01JXYZ0123456789ABCDEFGHJM"
NOW = 1_793_761_200.0


class Port:
    def __init__(self, answer: Any = None, error: BaseException | None = None) -> None:
        self.answer = Grant(KEY, "2026-11-04T03:00:57Z", 57) if answer is None else answer
        self.error, self.requests = error, list[MintRequest]()

    async def mint(self, request: MintRequest) -> Any:
        self.requests.append(request)
        if self.error is not None:
            raise self.error
        return self.answer


def minter(port: Any, revoked: set[str] | None = None, **policy: Any) -> Minter:
    gone = revoked if revoked is not None else set()
    return Minter(port, gone.__contains__, MintPolicy(**policy), lambda: NOW)


def ulid(n: int) -> str:
    return f"01HZY3K8M9N0P1Q2R3S4T5V{n:03d}"


def again(frame: Any, frame_id: str) -> Any:
    return {**frame, "id": frame_id}


# --- the mint port misbehaves -------------------------------------------------------------------------------------


@pytest.mark.xfail(strict=True, reason="known gap: a mint port that raises keeps the reserved daily seconds")
def test_a_mint_port_that_raises_gives_the_reserved_daily_seconds_back():
    m = minter(Port(error=RuntimeError("port bug")))
    with pytest.raises(RuntimeError):
        asyncio.run(m.mint(DEV, ulid(1), False))
    assert m.used_seconds(DEV) == 0


def test_a_port_that_raises_is_provider_error_to_the_phone_and_no_key_goes_out(caplog):
    caplog.set_level(logging.DEBUG)
    sent: list[Any] = []
    ports = VoicePorts(lambda d, f: sent.append(f) or True, _no_close, lambda: ("01JAAAAAAAAAAAAAAAAAAAA001", "t"))
    # the error text carries the canary on purpose
    voice = VoiceSessions(minter(Port(error=OSError(KEY))), ports, stream_endpoint("us"))
    assert asyncio.run(voice.session(DEV, SESSION)) == "provider_error"
    assert [f["body"] for f in sent] == [{"sessionId": SID, "refused": {"reason": "provider_error"}}]
    assert KEY not in caplog.text and "OSError" in caplog.text  # the exception type only, never its text


@pytest.mark.parametrize("nonsense", ["a-string", 7, {"api_key": KEY}, [Grant(KEY, "x", 1)]])
def test_a_port_answer_that_is_neither_grant_nor_refusal_yields_no_key_and_no_grant(nonsense):
    result = asyncio.run(minter(Port(nonsense)).mint(DEV, ulid(1), False))
    assert not isinstance(result, Minted)


@pytest.mark.xfail(strict=True, reason="known gap: a port answer of the wrong type reads as a revoked device (4403)")
def test_a_port_answer_of_the_wrong_type_does_not_close_the_device():
    result = asyncio.run(minter(Port("a-string")).mint(DEV, ulid(1), False))
    assert not isinstance(result, Revoked)


# --- refusals through the router ----------------------------------------------------------------------------------


def routed(module: Any, voice: dict[str, Any], revoked: set[str] | None = None, port: Any = None) -> tuple[Any, Table]:
    adapter = test_adapter.new_adapter(module, {**EXTRA, "voice": voice})
    table = Table()
    if port is not None:
        adapter.router.mint_port = port
    gone = revoked if revoked is not None else set()
    adapter.router.bind(table, SCHEMA, None, gone.__contains__)  # type: ignore[arg-type]
    return adapter, table


async def feed(adapter: Any, *frames: Any) -> None:
    for frame in frames:  # a frame loop held by the mint would wait here for the gate: fail instead of hang
        await asyncio.wait_for(adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), frame), 3)
    await asyncio.gather(*adapter.router._tasks)


def bodies(table: Table) -> list[dict[str, Any]]:
    return [json.loads(text)["body"] for _to, text in table.sent]


def test_streaming_off_refuses_not_configured_and_never_reaches_the_port(adapter_module):
    port = Port()
    adapter, table = routed(adapter_module, {"stream_stt": ""}, port=port)
    asyncio.run(feed(adapter, SESSION))
    assert bodies(table) == [{"sessionId": SID, "refused": {"reason": "not_configured"}}]
    assert port.requests == [] and adapter.router.voice._minter.used_seconds(DEV) == 0


def test_streaming_on_without_a_mint_command_refuses_not_configured_and_spawns_nothing(adapter_module):
    adapter, table = routed(adapter_module, {"stream_stt": "soniox"})  # the real mint adapter, default settings
    asyncio.run(feed(adapter, SESSION))
    assert bodies(table) == [{"sessionId": SID, "refused": {"reason": "not_configured"}}]
    assert adapter.router.voice._minter.used_seconds(DEV) == 0


def test_the_same_session_id_twice_at_once_mints_one_key(adapter_module):
    port = GatedPort()
    adapter, table = routed(adapter_module, {"stream_stt": "soniox"}, port=port)
    second = again(SESSION, "01JABCDEFGHJKMNPQRSTVWXY99")

    async def scenario() -> None:
        loop_frames = [feed(adapter, SESSION), feed(adapter, second)]
        task = asyncio.gather(*loop_frames)
        for _ in range(20):
            await asyncio.sleep(0)
        port.open.set()
        await task

    asyncio.run(scenario())
    reasons = sorted("grant" if "grant" in b else b["refused"]["reason"] for b in bodies(table))
    assert reasons == ["grant", "session_used"] and len(port.requests) == 1
    assert adapter.router.voice._minter.used_seconds(DEV) == 18000


def test_a_revocation_that_lands_while_the_mint_runs_sends_no_key_and_closes_4403(adapter_module):
    port, gone = GatedPort(), set[str]()
    adapter, table = routed(adapter_module, {"stream_stt": "soniox"}, revoked=gone, port=port)

    async def scenario() -> None:
        on_frame = adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), SESSION)
        await asyncio.wait_for(on_frame, 3)
        for _ in range(20):
            await asyncio.sleep(0)
        assert len(port.requests) == 1  # the mint is in flight
        gone.add(DEV)
        port.open.set()
        await asyncio.gather(*adapter.router._tasks)

    asyncio.run(scenario())
    assert table.sent == [] and table.closed == [(DEV, 4403)]
    assert adapter.router.voice._minter.used_seconds(DEV) == 0
    assert not holds(adapter.router, KEY)


def test_a_revoked_device_is_refused_before_streaming_off_is_looked_at(adapter_module):
    adapter, table = routed(adapter_module, {"stream_stt": ""}, revoked={DEV})
    asyncio.run(feed(adapter, SESSION))
    assert table.sent == [] and table.closed == [(DEV, 4403)]  # revocation first: not a not_configured frame


def test_a_daily_cap_of_one_minute_allows_exactly_one_35_s_grant_and_no_follow_up(adapter_module):
    port = Port()
    adapter, table = routed(adapter_module, {"stream_stt": "soniox", "stream_minutes_per_day": 1}, port=port)
    follow = json.loads(json.dumps(SESSION))
    follow["id"], follow["body"]["sessionId"], follow["body"]["followUp"] = "01JABCDEFGHJKMNPQRSTVWXY98", OTHER, True
    asyncio.run(feed(adapter, SESSION, follow))
    assert ["grant" in b for b in bodies(table)] == [True, False]
    assert bodies(table)[1]["refused"] == {"reason": "cap_reached"} and len(port.requests) == 1


# --- the connection is gone, and what stays behind -----------------------------------------------------------------


def test_a_key_the_connection_could_not_take_is_dropped_not_retried_not_logged(caplog):
    caplog.set_level(logging.DEBUG)
    cfg = load({"voice": {"stream_stt": "soniox"}})
    port = Port()
    m = Minter(port, set().__contains__, voice_session.policy(cfg), lambda: NOW)
    ports = VoicePorts(lambda d, f: False, _no_close, lambda: ("01JAAAAAAAAAAAAAAAAAAAA001", "t"))
    voice = VoiceSessions(m, ports, stream_endpoint("us"))
    assert asyncio.run(voice.session(DEV, SESSION)) == "granted not sent"
    assert asyncio.run(voice.session(DEV, again(SESSION, "01JABCDEFGHJKMNPQRSTVWXY99"))) == "session_used not sent"
    kept = [vars(voice._ports), {k: v for k, v in vars(m).items() if k != "_port"}]  # the fake port holds its answer
    assert len(port.requests) == 1 and KEY not in caplog.text and not holds(kept, KEY)


def test_no_log_line_of_any_outcome_carries_the_key_or_the_word_token_value(adapter_module, caplog):
    caplog.set_level(logging.DEBUG)
    adapter, _table = routed(adapter_module, {"stream_stt": "soniox"}, port=Port())
    asyncio.run(feed(adapter, SESSION))
    lines = [r.getMessage() for r in caplog.records if "voice.token" in r.getMessage()]
    assert lines == [f"voice.token deviceId={DEV} sessionId={SID} outcome=granted capS=18000"]
    assert KEY not in caplog.text


async def _no_close(_device: str) -> None:
    return None
