# SPDX-License-Identifier: Apache-2.0
"""Reply-channel delivery (``glasses.reply_delivery``): with a non-app channel chosen, a final answer of a
``glasses:<lane>`` chat goes once, whole, to ONE profile's adapter and home channel (the lane's own, else the
default's), the app gets one stub (or, on failure, a system notice and the full answer); with the app chosen nothing
else is called. A fake gateway runner (a default and secondary profiles), spy adapters and the real choice file reader
(``reply_channel_io.ReplyChannels``) over a tmp state dir; frames are encoded by the real codec."""

from __future__ import annotations

import asyncio
import json
import logging
import re
from pathlib import Path
from types import SimpleNamespace

import pytest
from outbox_helpers import TS, ULID
from server_helpers import SCHEMA

from glasses import lane_agents, outbound, reply_channel_io, reply_delivery
from glasses import reply_channel as rc
from glasses.config import load
from glasses.envelope_encode import encode

_mark_text = "MARK-TEXT-7f3a"
_mark_chat = "990011223344"
_mark_user = "880077665544"
_mark_tok = "tok-MARK-91c2"
_emoji = "\U0001f600"  # 4 UTF-8 bytes
_plugin = Path(reply_delivery.__file__).resolve().parent


async def _record(self, chat_id, content, reply_to=None, metadata=None):
    self.calls.append((chat_id, content, reply_to, metadata))
    if self.during is not None:
        self.during()
    if self.raises:
        raise RuntimeError(f"chat {_mark_chat} token {_mark_tok}")
    return SimpleNamespace(success=self.ok, error=None if self.ok else f"chat {_mark_chat} {_mark_tok}")


class _Spy:
    """A platform adapter that records every ``send`` and answers as told."""

    def __init__(self, ok: bool = True, raises: bool = False, during=None) -> None:
        self.calls: list[tuple[str, str, object, object]] = []
        self.ok, self.raises, self.during = ok, raises, during

    send = _record  # the adapter method Hermes calls


def _home_of(self, key):
    return self.homes.get(key)


class _Config:
    def __init__(self, homes: dict) -> None:
        self.homes = homes

    get_home_channel = _home_of  # the GatewayConfig method the delivery calls


class _Runner:
    """The pinned runner's lookups: ``_authorization_adapter`` as ``gateway/authz_mixin.py:205-235`` decides it."""

    def __init__(self, primary: dict, secondary: dict, configs: dict, default_homes: dict, shared=()) -> None:
        self.adapters, self._profile_adapters, self.shared = primary, secondary, frozenset(shared)
        self._profile_configs, self.config = configs, _Config(default_homes)

    def _authorization_adapter(self, platform, profile=None):
        if not profile or profile == "default":
            return self.adapters.get(platform)
        if profile not in self._profile_adapters:
            return None
        own = self._profile_adapters[profile]
        return (own or (self.adapters if profile in self.shared else {})).get(platform)


def _home(chat: str, thread: str | None = None):
    return SimpleNamespace(chat_id=chat, thread_id=thread, user_id=_mark_user)


_routes = lane_agents.Routes(
    route=lambda chat, _user: {
        "glasses:work": "work",
        "glasses:assistant": "assistant",
        "glasses:shared": "shared",
    }.get(chat),
    served=frozenset({"default", "work", "assistant", "shared"}),
    home="default",
)


class _Router:
    """The frame router's members the delivery reads; ``answer`` builds the app's parts as the real router does."""

    def __init__(self, replies, routes=_routes) -> None:
        self.replies, self._schema = replies, SCHEMA
        self.names = lane_agents.AgentNames(routes=routes)

    def answer(self, chat_id, content, reply_to):
        texts = outbound.parts(content)

        def _builder(text, final):
            def _build(device_id, seq):
                frame = outbound.msg_out(text, chat_id, reply_to, (seq, ULID, TS))
                return encode(frame if final else outbound.as_delta(frame), SCHEMA)

            return _build

        return [_builder(text, i == len(texts) - 1) for i, text in enumerate(texts)]


def _choose(state: Path, platform: str | None) -> None:
    state.mkdir(exist_ok=True)
    path = state / reply_channel_io.FILE_NAME
    if platform is None:
        path.unlink(missing_ok=True)
    else:
        path.write_text(rc.file_text(platform) if platform != "bad" else "{not json", encoding="utf-8")


def _setup(tmp_path: Path, choice: str | None = "telegram", **settings):
    state = tmp_path / "glasses"
    _choose(state, choice)
    ports = reply_channel_io.Ports(
        lambda _d, _t: True, list, lambda f: encode(f, SCHEMA), lambda: (ULID, TS), lambda _d: rc.REPLY_CHANNEL_PROTOCOL
    )
    cfg = load({"lanes": [], "reply_channel": settings} if settings else {"lanes": []})
    connected = lambda: [rc.Connected("telegram", True, "Telegram")]  # noqa: E731 - the fake gateway, one value
    replies = reply_channel_io.ReplyChannels(cfg, state, ports, connected)
    return _Router(replies), state


def _world(default_bot=True, work=("bot", "home"), **extra):
    spies = {"default": _Spy(**extra.get("default_spy", {})), "work": _Spy(**extra.get("work_spy", {}))}
    spies["assistant"], spies["shared"] = _Spy(), _Spy()
    primary = {"telegram": spies["default"]} if default_bot else {}
    secondary = {"work": {"telegram": spies["work"]} if "bot" in work else {}, "assistant": {}, "shared": {}}
    configs = {
        "work": _Config({"telegram": _home("work-home-5151", "7")} if "home" in work else {}),
        "assistant": _Config({"telegram": _home("assist-home-7171")}),
        "shared": _Config({"telegram": _home("shared-home-8181")}),
    }
    runner = _Runner(primary, secondary, configs, {"telegram": _home("default-home-6161")}, shared=("shared",))
    return runner, spies


def _lookups(runner, seen: list | None = None):
    def _runner():
        if seen is not None:
            seen.append("runner")
        return runner

    return reply_delivery.Lookups(runner=_runner, platform=lambda name: name)


def _frames(builds) -> list[dict]:
    return [json.loads(build("dev-device", seq)) for seq, build in enumerate(builds, 1)]


def _send(router, chat: str, text: str, lookups, reply_to=None, metadata=None) -> list[dict]:
    answer = reply_delivery.Answer(chat, text, reply_to, metadata)
    return _frames(asyncio.run(reply_delivery.builds(router, answer, lookups)))


def _external(spies) -> list:
    return [call for spy in spies.values() for call in spy.calls]


def test_a_lane_with_its_own_bot_and_home_gets_the_whole_answer_and_the_app_one_stub(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    frames = _send(router, "glasses:work", f"the answer {_mark_text}", _lookups(runner))
    assert spies["work"].calls == [("work-home-5151", f"the answer {_mark_text}", None, {"thread_id": "7"})]
    assert _external(spies) == spies["work"].calls
    ((stub,),) = [frames]
    body = stub["body"]
    assert body["kind"] == "answer" and body["final"] is True and body["text"] == "Answer sent to Telegram."
    assert set(body["longRef"]) == {"id", "channel", "profile", "status"}
    assert (body["longRef"]["channel"], body["longRef"]["profile"], body["longRef"]["status"]) == (
        "telegram",
        "work",
        "sent",
    )


_cells = [
    # (lane setup of profile work, default has a bot, expected spy or failure code, expected home chat)
    (("bot", "home"), True, "work", "work-home-5151"),
    (("bot",), True, "default", "default-home-6161"),
    (("home",), True, "default", "default-home-6161"),
    ((), True, "default", "default-home-6161"),
    (("bot", "home"), False, "work", "work-home-5151"),
    (("bot",), False, "failed:no_adapter", None),
    (("home",), False, "failed:no_adapter", None),
    ((), False, "failed:no_adapter", None),
]


@pytest.mark.parametrize(("work", "default_bot", "expected", "chat"), _cells)
def test_the_destination_pair_always_comes_from_one_profile(tmp_path, caplog, work, default_bot, expected, chat):
    router, _ = _setup(tmp_path)
    runner, spies = _world(default_bot=default_bot, work=work)
    with caplog.at_level(logging.INFO, logger="glasses.reply_delivery"):
        frames = _send(router, "glasses:work", "hello", _lookups(runner))
    if expected.startswith("failed:"):
        assert _external(spies) == [] and frames[0]["body"]["kind"] == "notice"
        assert f"outcome={expected}" in caplog.text
        return
    ((call,),) = [_external(spies)]
    assert spies[expected].calls == [call] and call[0] == chat  # the bot and the chat of the same profile


def test_a_shared_bot_profile_never_pairs_the_default_bot_with_its_own_chat(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    _send(router, "glasses:shared", "hello", _lookups(runner))
    assert [call[0] for call in spies["default"].calls] == ["default-home-6161"] and _external(spies) == spies[
        "default"
    ].calls


@pytest.mark.parametrize("choice", ["glasses", None, "bad"])
def test_with_the_app_chosen_no_other_adapter_is_called_and_the_runner_is_never_read(tmp_path, choice):
    router, _ = _setup(tmp_path, choice)
    runner, spies = _world()
    seen: list = []
    for chat, metadata in (("glasses:work", None), ("glasses:assistant", {"_interim_send": True}), ("glasses:x", {})):
        frames = _send(router, chat, f"answer {_mark_text}", _lookups(runner, seen), metadata=metadata)
        assert [f["body"]["text"] for f in frames] == [f"answer {_mark_text}"] and "longRef" not in frames[0]["body"]
    assert _external(spies) == [] and seen == []


def test_a_mid_turn_send_stays_in_the_app(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    seen: list = []
    frames = _send(
        router, "glasses:work", f"working {_mark_text}", _lookups(runner, seen), metadata={"_interim_send": True}
    )
    assert _external(spies) == [] and seen == [] and frames[0]["body"]["text"] == f"working {_mark_text}"


def test_only_send_reaches_the_delivery_module():
    """Acks, heard, agent.status and approval frames are written by their own modules, never through ``send()``: the
    delivery module is imported by the adapter alone and called from ``send()`` alone."""
    importer = re.compile(r"^\s*from \.(?:reply_delivery import| import [^#\n]*\breply_delivery\b)", re.MULTILINE)
    users = sorted(p.name for p in _plugin.glob("**/*.py") if importer.search(p.read_text(encoding="utf-8")))
    assert users == ["adapter.py"]
    adapter = (_plugin / "adapter.py").read_text(encoding="utf-8")
    send = adapter[adapter.index("    async def send(") : adapter.index("    async def get_chat_info(")]
    assert adapter.count("await builds(") == 1 and "await builds(" in send


def test_full_copy_is_cut_at_4096_bytes_on_a_code_point(tmp_path):
    router, _ = _setup(tmp_path, app_copy="full")
    runner, _spies = _world()
    text = "a" * 4094 + _emoji + "b" * (6000 - 4098)  # the emoji covers bytes 4094-4097, across the 4096 point
    (stub,) = _send(router, "glasses:work", text, _lookups(runner))
    ref = stub["body"]["longRef"]
    assert ref["fullText"] == "a" * 4094 and ref["truncated"] is True and len(ref["fullText"].encode()) <= 4096
    short = _send(router, "glasses:work", "short", _lookups(runner))[0]["body"]["longRef"]
    assert short["fullText"] == "short" and "truncated" not in short


def test_stub_mode_frames_hold_no_answer_text(tmp_path):
    router, _ = _setup(tmp_path)
    runner, _spies = _world()
    builds = asyncio.run(
        reply_delivery.builds(router, reply_delivery.Answer("glasses:work", _mark_text), _lookups(runner))
    )
    stored = [build(device, 1) for build in builds for device in ("phone-a", "phone-b")]  # what the outbox keeps
    assert all(_mark_text not in text for text in stored)
    assert set(json.loads(stored[0])["body"]["longRef"]) == {"id", "channel", "profile", "status"}


def test_the_choice_at_send_time_decides_and_one_destination_per_answer(tmp_path):
    router, state = _setup(tmp_path, "glasses")
    assert router.replies.state()[0] == "glasses"  # the value when the turn started
    flip = lambda: _choose(state, "glasses")  # noqa: E731 - the change during the slow send
    runner, spies = _world(work_spy={"during": flip})
    _choose(state, "telegram")
    frames = _send(router, "glasses:work", "first", _lookups(runner))
    assert len(spies["work"].calls) == 1 and frames[0]["body"]["longRef"]["status"] == "sent"
    after = _send(router, "glasses:work", "second", _lookups(runner))
    assert len(_external(spies)) == 1 and after[0]["body"]["text"] == "second"


def test_a_long_answer_goes_out_whole_once_with_one_stub(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    text = "x" * 6000
    assert len(router.answer("glasses:work", text, None)) == 3  # the app would get three parts
    frames = _send(router, "glasses:work", text, _lookups(runner))
    assert [call[1] for call in spies["work"].calls] == [text] and len(frames) == 1


def test_the_answer_never_chooses_the_destination(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    metadata = {"thread_id": "999", "chat_id": _mark_chat, "platform": "slack", "profile": "other"}
    _send(
        router, "glasses:work", "see chat_id -1001234567890", _lookups(runner), "01JABCDEFGHJKMNPQRSTVWXYZ2", metadata
    )
    assert spies["work"].calls == [("work-home-5151", "see chat_id -1001234567890", None, {"thread_id": "7"})]
    assert _external(spies) == spies["work"].calls


def test_a_kanban_notice_is_forwarded_like_an_answer(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    frames = _send(router, "glasses:assistant", f"Task done: {_mark_text}", _lookups(runner), metadata={"kanban": 1})
    assert [call[0] for call in spies["default"].calls] == [
        "default-home-6161"
    ]  # assistant has no bot: the default's pair
    assert len(frames) == 1 and frames[0]["body"]["longRef"]["profile"] == "default"
    assert _mark_text not in json.dumps(frames)


def test_a_custom_stub_text_uses_the_registry_label(tmp_path):
    router, _ = _setup(tmp_path, stub_text="Ответ в {channel}.")
    runner, _spies = _world()
    (stub,) = _send(router, "glasses:work", "hello", _lookups(runner))
    assert stub["body"]["text"] == "Ответ в Telegram."


def test_hermes_home_does_not_choose_the_profile(tmp_path, monkeypatch):
    monkeypatch.setenv("HERMES_HOME", str(tmp_path / "profiles" / "assistant"))
    router, _ = _setup(tmp_path)
    runner, spies = _world()
    _send(router, "glasses:work", "hello", _lookups(runner))
    assert [call[0] for call in spies["work"].calls] == ["work-home-5151"] and spies["assistant"].calls == []


def test_a_send_to_another_lanes_chat_names_that_lane_and_its_profile(tmp_path, monkeypatch, caplog):
    monkeypatch.setenv("HERMES_SESSION_CHAT_ID", "glasses:assistant")  # the sending session is lane assistant
    router, _ = _setup(tmp_path)
    runner, _spies = _world()
    with caplog.at_level(logging.INFO, logger="glasses.reply_delivery"):
        _send(router, "glasses:work", "hello", _lookups(runner))
    assert "lane=work profile=work outcome=sent" in caplog.text


_private = re.compile(
    r"(?<![A-Za-z0-9])(?:_gateway_runner_ref|_authorization_adapter|_profile_adapters|_profile_configs|_interim_send)\b"
    r"|\bgateway\.run\b(?!_)|\btools\.send_message"
)


def test_private_hermes_names_live_in_the_delivery_module_only():
    found = sorted(
        f"{p.relative_to(_plugin)}:{i}"
        for p in _plugin.glob("**/*.py")
        if p.name != "reply_delivery.py"
        for i, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1)
        if _private.search(line)
    )
    assert found == []
    own = (_plugin / "reply_delivery.py").read_text(encoding="utf-8")
    for name in ("_gateway_runner_ref", "_authorization_adapter", "_profile_configs", "_interim_send", "gateway.run"):
        assert name in own
