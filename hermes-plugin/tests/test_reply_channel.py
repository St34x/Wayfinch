# SPDX-License-Identifier: Apache-2.0
"""The reply channel's server side: offered list, choice file, set, frames after welcome and change, the turn line."""

from __future__ import annotations

import json
import logging
import os
from pathlib import Path

import pytest

import glasses as plugin
from glasses import config as gcfg
from glasses import config_core, reply_channel_io, status_wiring
from glasses import reply_channel as rc

MARKS = ("990011223344", "880077665544", "tok-MARK-91c2")
GATEWAY = [  # Telegram + default home, Slack without home, Discord no home, api_server, webhook, glasses
    rc.Connected("api_server", False),
    rc.Connected("discord", False, "Discord"),
    rc.Connected("glasses", True, "Glasses"),
    rc.Connected("slack", False, "Slack"),
    rc.Connected("telegram", True, "Telegram"),
    rc.Connected("webhook", False),
]


class Phones:
    """Live sends per device and each device's hello.protocol."""

    def __init__(self, levels: dict[str, int]) -> None:
        self.levels, self.sent = levels, {d: [] for d in levels}

    def ports(self) -> reply_channel_io.Ports:
        def send(device_id: str, text: str) -> bool:
            self.sent.setdefault(device_id, []).append(json.loads(text))
            return True

        return reply_channel_io.Ports(
            send,
            lambda: [d for d, lv in self.levels.items() if lv >= 3],
            json.dumps,
            lambda: ("01JABCDEFGHJKMNPQRSTVWXYZ9", "2026-11-21T22:00:00Z"),
            lambda d: self.levels.get(d, 0),
        )


def _channels(tmp_path: Path, phones: Phones, gateway=None, **settings) -> reply_channel_io.ReplyChannels:
    cfg = gcfg.load({"reply_channel": settings} if settings else {})
    connected = (lambda: list(GATEWAY)) if gateway is None else gateway
    return reply_channel_io.ReplyChannels(cfg, tmp_path / "glasses", phones.ports(), connected)


def _set(platform: str, frame_id: str = "01JABCDEFGHJKMNPQRSTVWXYZ0") -> dict:
    return {
        "v": 1,
        "id": frame_id,
        "type": "reply.channel.set",
        "ts": "2026-11-21T22:00:00Z",
        "body": {"platform": platform},
    }


def test_offered_is_telegram_only_and_the_setting_only_narrows() -> None:
    assert [o.platform for o in rc.offered(GATEWAY)] == ["telegram"]
    assert rc.offered(GATEWAY, ["slack"]) == ()
    assert rc.offered(GATEWAY, ["api_server"]) == ()
    two = [*GATEWAY, rc.Connected("slack", True, "Slack")]
    assert [o.platform for o in rc.offered(two)] == ["telegram", "slack"]  # each once, in the gateway's order
    assert rc.offered([rc.Connected("glasses", True)]) == ()  # no platform besides the app: nothing offered


def test_a_label_the_wire_refuses_becomes_the_platform_name() -> None:
    for bad in ("Tele\u202egram", "Tele\ngram", "x" * 200, "", None):
        assert rc.offered([rc.Connected("telegram", True, bad)])[0].label == "telegram"


@pytest.mark.parametrize(
    "raw",
    [
        b"{",
        b"[]",
        b'"telegram"',
        b"{}",
        b'{"platform":"telegram","chat_id":"1"}',
        b'{"platform":"990011223344"}',
        b'{"platform":"Telegram"}',
        b'{"platform":"glasses","x":1}',
        b"",
        b"\x00\x00",
        '{"platform":"telegram"}'.encode("utf-16"),
        b'{"platform":"slack","platform":"telegram"}',
    ],
)
def test_a_malformed_choice_file_reads_as_nothing(raw: bytes) -> None:
    assert rc.choice_of(raw) is None


def test_no_file_means_the_app_and_reading_creates_nothing(tmp_path: Path) -> None:
    phones = Phones({"p3": 3})
    channels = _channels(tmp_path, phones)
    assert channels.state()[0] == "glasses"
    channels.snapshot("p3")
    channels.on_set("p3", _set("slack"))  # a refused set
    assert not (tmp_path / "glasses").exists()


def test_snapshot_reaches_level_3_only(tmp_path: Path) -> None:
    phones = Phones({"p3": 3, "p2": 2})
    channels = _channels(tmp_path, phones)
    (frame,) = [json.loads(t) for t in channels.snapshot("p3")]
    assert frame["type"] == "reply.channel" and "seq" not in frame
    assert frame["body"] == {"current": "glasses", "channels": [{"platform": "telegram", "label": "Telegram"}]}
    assert channels.snapshot("p2") == [] and channels.snapshot("never") == []


def test_an_accepted_set_writes_the_file_0600_and_reaches_every_level_3_device(tmp_path: Path, caplog) -> None:
    caplog.set_level(logging.DEBUG)
    phones = Phones({"a": 3, "b": 3, "old": 2})
    channels = _channels(tmp_path, phones)
    channels.on_set("a", _set("telegram"))
    path = tmp_path / "glasses" / "reply-channel.json"
    assert json.loads(path.read_bytes()) == {"platform": "telegram"}
    assert os.stat(path).st_mode & 0o777 == 0o600 and os.stat(path.parent).st_mode & 0o777 == 0o700
    for device in ("a", "b"):
        assert phones.sent[device][-1]["body"]["current"] == "telegram"
    assert phones.sent["old"] == []
    assert "reply channel set platform=telegram" in caplog.messages
    assert channels.state()[0] == "telegram"
    assert not [m for m in caplog.messages if "changed outside" in m]


@pytest.mark.parametrize("platform", ["slack", "api_server", "webhook", "app", "discord"])
def test_a_set_not_offered_is_refused_and_writes_nothing(tmp_path: Path, platform: str) -> None:
    phones = Phones({"a": 3, "b": 3})
    channels = _channels(tmp_path, phones)
    channels.on_set("a", _set(platform, "01JABCDEFGHJKMNPQRSTVWXYZ7"))
    error, state = phones.sent["a"]
    assert error["type"] == "error" and error["body"]["code"] == "reply_channel_unavailable"
    assert error["corr"] == "01JABCDEFGHJKMNPQRSTVWXYZ7" and "seq" not in error
    assert state["body"]["current"] == "glasses" and phones.sent["b"] == []
    assert not (tmp_path / "glasses").exists()


def test_the_offered_check_is_made_at_set_time(tmp_path: Path) -> None:
    gateway = list(GATEWAY)
    phones = Phones({"a": 3})
    channels = _channels(tmp_path, phones, gateway=lambda: list(gateway))
    gateway[-2] = rc.Connected("telegram", False, "Telegram")  # its home channel removed since connect
    channels.on_set("a", _set("telegram"))
    assert phones.sent["a"][0]["type"] == "error" and not (tmp_path / "glasses").exists()


def test_a_level_2_set_is_refused_and_writes_nothing(tmp_path: Path) -> None:
    phones = Phones({"p2": 2, "p3": 3})
    channels = _channels(tmp_path, phones)
    channels.on_set("p2", _set("telegram"))
    assert [f["type"] for f in phones.sent["p2"]] == ["error"] and phones.sent["p3"] == []
    assert not (tmp_path / "glasses").exists()


def test_the_same_value_writes_nothing_and_answers_that_device_only(tmp_path: Path) -> None:
    phones = Phones({"a": 3, "b": 3})
    channels = _channels(tmp_path, phones)
    channels.on_set("a", _set("telegram"))
    path = tmp_path / "glasses" / "reply-channel.json"
    before = os.stat(path)
    phones.sent = {"a": [], "b": []}
    for _ in range(200):
        channels.on_set("a", _set("telegram"))
    after = os.stat(path)
    assert (before.st_ino, before.st_mtime_ns) == (after.st_ino, after.st_mtime_ns)
    assert len(phones.sent["a"]) == 200 and phones.sent["b"] == []


def test_a_symlink_at_the_path_is_replaced_and_its_target_untouched(tmp_path: Path) -> None:
    state = tmp_path / "glasses"
    state.mkdir(mode=0o700)
    canary = tmp_path / "canary"
    canary.write_text("keep")
    (state / "reply-channel.json").symlink_to(canary)
    channels = _channels(tmp_path, Phones({"a": 3}))
    channels.on_set("a", _set("telegram"))
    assert canary.read_text() == "keep" and not (state / "reply-channel.json").is_symlink()


def test_a_failed_rename_keeps_the_old_file_and_leaves_no_temp(tmp_path: Path, monkeypatch) -> None:
    phones = Phones({"a": 3})
    channels = _channels(tmp_path, phones)
    channels.on_set("a", _set("telegram"))
    monkeypatch.setattr(os, "replace", lambda *_a: (_ for _ in ()).throw(OSError("no")))
    channels.on_set("a", _set("glasses"))
    state = tmp_path / "glasses"
    assert json.loads((state / "reply-channel.json").read_bytes()) == {"platform": "telegram"}
    assert sorted(p.name for p in state.iterdir()) == ["reply-channel.json"]
    assert phones.sent["a"][-2]["type"] == "error"


@pytest.mark.parametrize("kind", ["fifo", "dir", "symlink", "devzero", "big"])
def test_a_special_file_reads_as_the_app_without_blocking(tmp_path: Path, kind: str, caplog) -> None:
    caplog.set_level(logging.INFO)
    state = tmp_path / "glasses"
    state.mkdir(mode=0o700)
    path = state / "reply-channel.json"
    elsewhere = tmp_path / "valid.json"
    elsewhere.write_text('{"platform": "telegram"}')
    {
        "fifo": lambda: os.mkfifo(path),
        "dir": path.mkdir,
        "symlink": lambda: path.symlink_to(elsewhere),
        "devzero": lambda: path.symlink_to("/dev/zero"),
        "big": lambda: path.write_bytes(b" " * 10_000_000 + b'{"platform": "telegram"}'),
    }[kind]()
    assert reply_channel_io.read_choice(path) is None
    assert any("reply channel file refused" in m for m in caplog.messages)


def test_an_outside_change_is_logged_once_and_pushed(tmp_path: Path, caplog) -> None:
    caplog.set_level(logging.INFO)
    phones = Phones({"a": 3})
    channels = _channels(tmp_path, phones)

    class Loop:
        def call_soon_threadsafe(self, fn, *args):
            fn(*args)

    channels.loop = Loop()  # type: ignore[assignment]
    state = tmp_path / "glasses"
    state.mkdir(mode=0o700)
    (state / "reply-channel.json").write_text('{"platform": "telegram"}')
    assert channels.state()[0] == "telegram" and channels.state()[0] == "telegram"
    lines = [m for m in caplog.messages if "changed outside" in m]
    assert lines == ["reply channel changed outside the plugin platform=telegram"]
    assert phones.sent["a"][-1]["body"]["current"] == "telegram"


def test_no_marker_reaches_a_frame_the_file_or_a_log(tmp_path: Path, caplog) -> None:
    caplog.set_level(logging.DEBUG)
    phones = Phones({"a": 3})
    label = "Telegram " + MARKS[0]  # a label is public text; markers live only in config the plugin never reads
    channels = _channels(tmp_path, phones, gateway=lambda: [rc.Connected("telegram", True, "Telegram")])
    channels.on_set("a", _set("telegram"))
    channels.on_set("a", _set("slack"))
    blob = json.dumps(phones.sent) + (tmp_path / "glasses" / "reply-channel.json").read_text() + caplog.text
    assert not any(mark in blob for mark in MARKS) and label not in blob


@pytest.mark.parametrize(("chosen", "expected"), [(None, "the Wayfinch app"), ("telegram", "Telegram")])
def test_the_turn_line_names_the_channel_on_glasses_turns_only(tmp_path: Path, chosen, expected) -> None:
    channels = _channels(tmp_path, Phones({"a": 3}))
    if chosen:
        channels.on_set("a", _set(chosen))
    reply_channel_io.bind(channels)
    env = {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": "glasses:assistant"}
    status_wiring.set_session_reader(lambda name: env.get(name, ""))
    try:
        line = reply_channel_io.pre_llm_call(session_id="x")
        assert line == {"context": config_core.ReplyChannelConfig().turn_line.replace("{channel}", expected)}
        assert "\n" not in line["context"]
        env["HERMES_SESSION_CHAT_ID"] = "glasses:unknown-lane"
        assert reply_channel_io.pre_llm_call() is None
        env.update(HERMES_SESSION_PLATFORM="telegram", HERMES_SESSION_CHAT_ID="glasses:assistant")
        assert reply_channel_io.pre_llm_call() is None
        env["HERMES_SESSION_PLATFORM"] = "cron"
        assert reply_channel_io.pre_llm_call() is None
    finally:
        reply_channel_io.unbind()
        status_wiring.set_session_reader(status_wiring._hermes_session_env)


def test_an_empty_turn_line_setting_adds_no_line(tmp_path: Path) -> None:
    reply_channel_io.bind(_channels(tmp_path, Phones({}), turn_line=""))
    status_wiring.set_session_reader(
        {"HERMES_SESSION_PLATFORM": "glasses", "HERMES_SESSION_CHAT_ID": "glasses:assistant"}.get
    )
    try:
        assert reply_channel_io.pre_llm_call() is None
    finally:
        reply_channel_io.unbind()
        status_wiring.set_session_reader(status_wiring._hermes_session_env)


def test_the_status_hook_still_returns_none_and_both_hooks_are_registered() -> None:
    assert status_wiring.CALLBACKS["pre_llm_call"]() is None
    hooks: list[tuple[str, object]] = []

    class Ctx:
        def register_platform(self, **_kw):
            return None

        def register_hook(self, name, callback):
            hooks.append((name, callback))

    plugin.register(Ctx())  # type: ignore[arg-type]
    pre = [cb for name, cb in hooks if name == "pre_llm_call"]
    assert pre == [status_wiring.CALLBACKS["pre_llm_call"], reply_channel_io.pre_llm_call]


def test_a_custom_template_is_used_with_the_registry_label() -> None:
    assert rc.turn_line("Ответ в {channel}.", rc.channel_name("telegram", rc.offered(GATEWAY), "app")) == (
        "Ответ в Telegram."
    )


def test_no_default_or_hint_names_telegram() -> None:
    assert "telegram" not in json.dumps(config_core.DEFAULTS).lower()
    assert "forward" not in plugin.PLATFORM_HINT.lower() and "telegram" not in plugin.PLATFORM_HINT.lower()
    schema = (Path(gcfg.__file__).parent / "config.schema.json").read_text().lower()
    assert '"default": "telegram"' not in schema and '"platform": "telegram"' not in schema
    assert gcfg.load({}).long_answers_platform == ""


def test_the_settings_are_read_from_the_config() -> None:
    cfg = gcfg.load({
        "reply_channel": {
            "platforms": ["slack"],
            "turn_line": "",
            "app_name": "App",
            "app_copy": "full",
            "stub_text": "s {channel}",
            "failed_text": "f {channel}",
        }
    })
    assert cfg.reply_channel == config_core.ReplyChannelConfig(
        ("slack",), "", "App", "s {channel}", "f {channel}", "full"
    )
    assert gcfg.check({"reply_channel": {"platforms": ["glasses"]}}).errors
    assert gcfg.check({"reply_channel": {"app_copy": "half"}}).errors
