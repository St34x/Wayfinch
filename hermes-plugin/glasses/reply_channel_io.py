# SPDX-License-Identifier: Apache-2.0
"""The reply channel's I/O (protocol/README.md, "Reply channel"; rules in ``glasses.reply_channel``).

* The gateway: ``gateway.config.load_gateway_config()`` run in a fresh ``contextvars.Context`` (so a turn's profile
  home override never applies: the offered list is always the DEFAULT profile's, the gateway's own home), and
  ``gateway.platform_registry`` for the labels; both public Hermes modules. Read on every use, never cached; any
  failure = nothing offered (one DEBUG line by class).
* The choice file ``<state dir>/reply-channel.json``: read with ``O_NOFOLLOW | O_NONBLOCK``, a regular file owned by
  this uid, at most ``MAX_FILE_BYTES`` (the registry's bound); anything else = the app, one INFO line naming the kind,
  and the file is never rewritten by a read. Written only on an accepted phone change, through the signer-file
  registry's atomic replace (mkstemp 0600 in the same dir, fsync, ``os.replace``, dir fsync).
* A value that differs from the last one this process saw (its own write or the value at start) logs one
  ``reply channel changed outside the plugin platform=<id>`` line and pushes ``reply.channel`` to every level-3 device.
* ``reply.channel`` goes to a device only when its last ``hello.protocol`` was 3 or more: after ``welcome``
  (``snapshot``) and after every accepted change (to every level-3 device, looked up at send time).
* ``pre_llm_call``: the second callback of that hook; the status hooks' session filter
  (``status_wiring.session_chat``), then ``{"context": <turn line>}``; never raises.
"""

from __future__ import annotations

import asyncio
import contextlib
import contextvars
import logging
import os
import stat
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path

from . import reply_channel as rc
from . import status_wiring
from .config import GlassesConfig
from .generated.protocol_types import Frame, ReplyChannelSetFrame
from .registry_parse import MAX_FILE_BYTES
from .registry_signer_file import _replace_file

logger = logging.getLogger(__name__)

FILE_NAME = "reply-channel.json"
Connected = Callable[[], list[rc.Connected]]


def gateway_channels() -> list[rc.Connected]:
    """The gateway's connected platforms with the default profile's home-channel presence and registry label."""
    from gateway.config import load_gateway_config  # public Hermes modules; only inside the gateway
    from gateway.platform_registry import platform_registry

    cfg = contextvars.Context().run(load_gateway_config)  # no profile override: the gateway's own (default) home
    out = []
    for platform in cfg.get_connected_platforms():
        name = str(getattr(platform, "value", platform))
        home = cfg.get_home_channel(platform)
        entry = platform_registry.get(name)
        out.append(rc.Connected(name, bool(getattr(home, "chat_id", "")), getattr(entry, "label", None)))
    return out


@dataclass
class Ports:
    """Live sends (never the outbox), the level-3 devices at send time, the frame encoder and header."""

    send: Callable[[str, str], bool]
    readers: Callable[[], list[str]]
    encode: Callable[[Frame], str]
    header: Callable[[], tuple[str, str]]
    level: Callable[[str], int]


@dataclass
class ReplyChannels:
    """The choice, the offered list and the frames; one per running adapter (``bind``)."""

    cfg: GlassesConfig
    state_dir: Path
    ports: Ports
    connected: Connected = gateway_channels
    loop: asyncio.AbstractEventLoop | None = None
    _seen: str | None = field(default=None, init=False)

    def __post_init__(self) -> None:
        self._seen = self._state()[0]  # the value at start: a later different value was written outside

    def offers(self) -> tuple[rc.Offer, ...]:
        try:
            connected = self.connected()
        except Exception as exc:  # noqa: BLE001 - a gateway read never breaks a connect, a set or a turn
            logger.debug("reply channel: gateway config not read (%s)", type(exc).__name__)
            connected = []
        return rc.offered(connected, self.cfg.reply_channel.platforms)

    def _state(self) -> tuple[str, tuple[rc.Offer, ...]]:
        offers = self.offers()
        return rc.effective(read_choice(self.state_dir / FILE_NAME), offers), offers

    def state(self) -> tuple[str, tuple[rc.Offer, ...]]:
        """The channel in effect and the offered list, read now; an outside change is logged and pushed once."""
        current, offers = self._state()
        if current != self._seen:
            self._seen = current
            logger.info("reply channel changed outside the plugin platform=%s", current)
            if self.loop is not None:
                self.loop.call_soon_threadsafe(self.push_all, current, offers)
        return current, offers

    def frame_text(self, current: str, offers: tuple[rc.Offer, ...]) -> str:
        return self.ports.encode(rc.channel_frame(current, offers, self.ports.header()))

    def snapshot(self, device_id: str) -> list[str]:
        """``reply.channel`` for a device that just got ``welcome``, when it reads level 3; else nothing."""
        if self.ports.level(device_id) < rc.REPLY_CHANNEL_PROTOCOL:
            return []
        return [self.frame_text(*self.state())]

    def push_all(self, current: str, offers: tuple[rc.Offer, ...]) -> None:
        text = self.frame_text(current, offers)
        for device_id in self.ports.readers():
            self.ports.send(device_id, text)

    def on_set(self, device_id: str, frame: ReplyChannelSetFrame) -> None:
        """A device's ``reply.channel.set`` (on the loop): written and pushed, or refused with the unchanged state."""
        requested, refusal = frame["body"]["platform"], rc.refusal_frame(frame["id"], self.ports.header())
        if self.ports.level(device_id) < rc.REPLY_CHANNEL_PROTOCOL:
            self.ports.send(device_id, self.ports.encode(refusal))  # a level-1/2 device: nothing written, no frame
            return
        current, offers = self.state()
        decision = rc.decide(requested, current, offers)
        if decision == "write" and not self._write(requested):
            decision = "refuse"
        if decision == "refuse":
            self.ports.send(device_id, self.ports.encode(refusal))
        if decision == "write":
            self.push_all(requested, offers)
        else:
            self.ports.send(device_id, self.frame_text(current, offers))

    def _write(self, platform: str) -> bool:
        try:
            with contextlib.suppress(FileExistsError):
                os.mkdir(self.state_dir, 0o700)
            _replace_file(self.state_dir, FILE_NAME, rc.file_text(platform))
        except OSError as exc:
            logger.warning("reply channel not written (%s)", type(exc).__name__)
            return False
        self._seen = platform
        logger.info("reply channel set platform=%s", platform)
        return True

    def turn_line(self) -> str | None:
        current, offers = self.state()
        settings = self.cfg.reply_channel
        return rc.turn_line(settings.turn_line, rc.channel_name(current, offers, settings.app_name))


def read_choice(path: Path) -> str | None:
    """The choice file's channel id, or ``None`` (missing, special, foreign, too big or malformed; never blocks)."""
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC)
    except FileNotFoundError:
        return None
    except OSError as exc:  # ELOOP: a symlink; EISDIR on some systems
        logger.info("reply channel file refused (%s)", type(exc).__name__)
        return None
    try:
        st = os.fstat(fd)
        kind = "not a regular file" if not stat.S_ISREG(st.st_mode) else None
        kind = kind or ("foreign owner" if st.st_uid != os.geteuid() else None)
        raw = b"" if kind else os.read(fd, MAX_FILE_BYTES + 1)
    finally:
        os.close(fd)
    if kind is None and len(raw) > MAX_FILE_BYTES:
        kind = "too big"
    if kind is not None:
        logger.info("reply channel file refused (%s)", kind)
        return None
    return rc.choice_of(raw)


@dataclass
class _Bound:
    channels: ReplyChannels | None = None


_bound = _Bound()


def bind(channels: ReplyChannels) -> None:
    _bound.channels = channels


def unbind() -> None:
    _bound.channels = None


def snapshot(device_id: str) -> list[str]:
    """The bound instance's post-``welcome`` frame for *device_id*; ``[]`` unbound or on any error (logged)."""
    try:
        return [] if _bound.channels is None else _bound.channels.snapshot(device_id)
    except Exception as exc:  # noqa: BLE001 - the snapshot never breaks a hello
        logger.debug("reply channel snapshot skipped (%s)", type(exc).__name__)
        return []


def pre_llm_call(**_kwargs: object) -> dict[str, str] | None:
    """The per-turn line for a glasses turn of a configured lane; None otherwise; never raises."""
    try:
        channels = _bound.channels
        if channels is None or status_wiring.session_chat(channels.cfg) is None:
            return None
        line = channels.turn_line()
        return {"context": line} if line else None
    except Exception as exc:  # noqa: BLE001 - a hook never breaks the agent turn
        logger.debug("reply channel turn line skipped (%s)", type(exc).__name__)
        return None
