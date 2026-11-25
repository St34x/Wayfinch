# SPDX-License-Identifier: Apache-2.0
"""The adapter's frame router (T1.08, T1.09b; moved out of ``adapter.py`` unchanged, T1.249): the server's
``on_frame`` and the encoder of each reply's ``msg.out``. Its records keep ``adapter``'s logger name. A
``voice.session`` (T1.165b) is answered in its own task by ``voice_session.VoiceSessions`` once ``bind`` got the
revocation check, so a mint (up to two ``voice.mint.timeout_s`` plus 3 s) never holds the device's frame loop. A
``weather.request`` is answered the same way, in its own task, by ``weather_answer.WeatherAnswers`` (up to two
``weather.timeout_s`` plus a short backoff).
Each ``msg.out`` part carries ``agent`` (the lane's Hermes profile from the gateway's route table, ``lane_agents``)
only for a device whose last ``hello.protocol`` was 2 or more; a protocol-1 device gets the frames as before.
"""

from __future__ import annotations

import asyncio
import logging
import secrets
import time
from collections.abc import Callable, Coroutine
from typing import TYPE_CHECKING, cast

from gateway.platforms.event import MessageEvent, MessageType

from . import (
    inbound,
    lane_agents,
    lane_routes,
    outbound,
    reply_channel_io,
    reply_quote,
    status_wiring,
    voice_session,
    weather_answer,
    weather_fetch,
)
from .config import GlassesConfig, default_state_dir
from .config_core import PLATFORM_NAME
from .connections import CLOSE_REVOKED, ConnectionTable
from .envelope import FrameSchema
from .envelope_encode import encode
from .file_store_send import _BODY, _Files, take_inbound
from .generated.protocol_types import Frame, MsgInReplyTo, MsgOutBody, VoiceTokenFrame
from .outbox import Outbox
from .registry import Device
from .reply_channel import REPLY_CHANNEL_PROTOCOL
from .server import _now, _ulid
from .stt import MintPort
from .stt.minter import Minter
from .stt.soniox_token import SonioxTokenMinter

if TYPE_CHECKING:  # annotations only: adapter imports this module
    from .adapter import GlassesAdapter

logger = logging.getLogger(__name__.removesuffix("_router"))  # adapter's logger: the records keep their name


def _unrouted(source: object) -> bool:
    """The gateway marks a source whose ``profile_routes`` target it does not serve (``build_source``)."""
    return getattr(source, "profile_route_rejected", False) is True


class _FrameRouter:
    """The server's ``on_frame`` (T1.08): ``msg.in`` through ``inbound.Inbound``; any other type is logged by type.
    ``bind`` gives it the running app's connection table and schema for the ``error`` frames."""

    def __init__(self, adapter: GlassesAdapter) -> None:
        self._adapter = adapter
        self._send: Callable[[str, str], bool] | None = None
        self._schema: FrameSchema | None = None
        self.outbox: Outbox | None = None
        ports = inbound.Ports(self._source, _unrouted, self._deliver, self._refuse)
        self.text = inbound.Inbound(adapter.settings, time.monotonic, ports)
        # voice.region is read ONCE here: the minter mints in it and the grants name its stream endpoint.
        region = adapter.settings.voice_region
        self.mint_port: MintPort = SonioxTokenMinter(adapter.settings.voice_mint, region=region)  # owns the limiter
        self._stream_url = voice_session.stream_endpoint(region)
        self.voice: voice_session.VoiceSessions | None = None  # None until bind() got the revocation check
        self.weather: weather_answer.WeatherAnswers | None = None  # None until bind()
        self.replies: reply_channel_io.ReplyChannels | None = None  # None until bind()
        self._tasks: set[asyncio.Task[str]] = set()
        self.files: _Files | None = None  # the store of the running start (file_store_send.register)
        self.files_of: dict[str, list[str]] = {}  # per device: the fileIds of the msg.in being routed (ATT-4)
        self.reply_of: dict[str, MsgInReplyTo | None] = {}  # per device: the replyTo of the msg.in being routed
        # the server's hello records each device's protocol here; the config's agents.name / agents.about label the
        # lanes of welcome.agents (written by the server's operator, never by an agent); reply.quote_max_chars is the
        # welcome.limits.maxQuoteChars of a level-5 device (reply_quote)
        settings = adapter.settings
        self.names = lane_agents.AgentNames(
            labels=dict(settings.agent_names),
            about=dict(settings.agent_about),
            quote_max_chars=settings.reply_quote_max_chars,
        )

    def bind(
        self,
        table: ConnectionTable,
        schema: FrameSchema,
        outbox: Outbox | None = None,
        is_revoked: Callable[[str], bool] | None = None,
    ) -> None:
        """The running app's table, schema and outbox; with *is_revoked* (the frame loop's check, which also holds the
        signer registry's revoked ids) ``voice.session`` is answered, else it is logged by type and dropped. The
        gateway's route table for the agent names is taken here, once (``lane_routes.read``)."""
        self._send, self._schema, self.outbox = table.send, schema, outbox
        cfg = self._adapter.settings.weather
        ports = _weather_ports(table, schema, weather_fetch.fetcher(cfg.timeout_s))
        self.weather = weather_answer.WeatherAnswers(cfg, ports, secrets.token_bytes(32))  # log-hash key
        self.names.routes = lane_routes.read(getattr(self._adapter, "gateway_runner", None))
        self.replies = _reply_channels(self._adapter.settings, table, schema, self.names)
        reply_channel_io.bind(self.replies)  # reply.channel after welcome and the per-turn line
        if is_revoked is not None:
            minter = Minter(self.mint_port, is_revoked, voice_session.policy(self._adapter.settings), time.time)
            self.voice = voice_session.VoiceSessions(minter, _voice_ports(table, schema), self._stream_url)

    async def on_frame(self, device: Device, frame: Frame) -> None:
        """Route one authenticated frame. A ``msg.in`` awaits the gate check: a stalled one holds this device's frame
        loop up to ``gate.LOCK_TIMEOUT`` + 1 = 3 s per ``msg.in`` (fails closed; a phone cannot trigger the stall).
        A ``voice.session`` or ``weather.request`` starts its own task and returns at once."""
        if frame["type"] == "ack" and self.outbox is not None:
            self.outbox.ack_soon(device.device_id, frame["body"]["upToSeq"])
            return
        if frame["type"] == "voice.session" and self.voice is not None:
            self._start(self.voice.session(device.device_id, frame), "voice.session")
            return
        if frame["type"] == "weather.request" and self.weather is not None:
            self._start(self.weather.request(device.device_id, frame), "weather.request")
            return
        if frame["type"] == "approval.response":  # checked and audited in glasses.approval_request (T1.354b)
            status_wiring.answer(device.lanes, frame["body"])
            return
        if frame["type"] == "reply.channel.set" and self.replies is not None:
            self.replies.on_set(device.device_id, frame)
            return
        if frame["type"] != "msg.in":
            logger.debug("glasses adapter: %s frame not dispatched (dispatch not built yet)", frame["type"])
            return
        voice_session.audit_stt(device.device_id, frame)  # the stt block: an audit line only
        self.files_of[device.device_id] = [item["fileId"] for item in frame["body"].get("attachments", [])]
        self.reply_of[device.device_id] = frame["body"].get("replyTo")  # level 5: the quoted message, if any
        try:  # the device's frame loop awaits each msg.in, so _deliver reads this frame's files and quote
            outcome = await self.text.msg_in(device.device_id, device.lanes, frame)
        finally:
            self.files_of.pop(device.device_id, None)
            self.reply_of.pop(device.device_id, None)
        logger.debug("glasses adapter: msg.in %s", outcome)  # the outcome only, never the text

    def _start(self, answer: Coroutine[object, object, str], kind: str) -> None:
        """Run the answer to one ``voice.session`` / ``weather.request`` in its own task (named after ``kind``)."""
        task = asyncio.get_running_loop().create_task(answer, name="glasses-" + kind.replace(".", "-"))
        self._tasks.add(task)  # held until done (the loop keeps weak references only)
        task.add_done_callback(lambda done: self._done(done, kind))

    def _done(self, task: asyncio.Task[str], kind: str) -> None:
        self._tasks.discard(task)
        if not task.cancelled() and task.exception() is not None:  # voice: the close failed, no key was sent;
            # weather: the answer was not encodable; the type only, never the text (it may hold a field value)
            logger.warning("glasses adapter: %s failed (%s)", kind, type(task.exception()).__name__)

    def _source(self, chat_id: str, user_id: str) -> object:
        return self._adapter.build_source(chat_id=chat_id, chat_type="dm", user_id=user_id)

    async def _deliver(self, text: inbound.TextIn, source: object) -> bool:  # False: the open gate dropped the event
        files = self.files_of.get(text.user_id)  # the msg.in's attachments: one event with media, or refused
        media = await take_inbound(self.files, files, text, self._refuse)
        if media is None:
            return False
        status_wiring.note_msg_in(text.chat_id, text.message_id, text.text)  # the only source of forText (T1.354b)
        kind = str(media.pop("message_type", "TEXT"))
        return await self._adapter.hand_on(
            MessageEvent(
                text=text.text,
                message_type=MessageType[kind],
                **media,
                **self._reply_fields(text.user_id),
                user_id=text.user_id,
                source=source,
                message_id=text.message_id,
                # Glasses text stays conversational: never a gateway command, never an answer to a pending
                # approval, clarify or confirm prompt (approvals only through the T1.10 card: once or deny).
                allow_gateway_control=False,
            )
        )

    def _reply_fields(self, device_id: str) -> dict[str, object]:
        """The Hermes reply fields of the routed ``msg.in`` (``reply_quote``); one log line with the id only."""
        reply_to, level = self.reply_of.get(device_id), self.names.level(device_id)
        fields = reply_quote.event_fields(reply_to, level, self._adapter.settings.reply_quote_max_chars)
        line = reply_quote.log_line(reply_to, level, fields)
        if line is not None:
            logger.info("glasses adapter: %s", line)  # the id and the outcome, never the quoted text
        return fields

    def _refuse(self, device_id: str, refusal: inbound.Refusal, corr: str) -> None:
        # The server's private _ulid/_now on purpose (defined in server_session.py, re-exported by server): every frame
        # on the edge takes its id and time from there.
        if self._send is not None and self._schema is not None:
            self._send(device_id, encode(inbound.error_for(refusal, corr, _ulid(), _now()), self._schema))

    def answer(self, chat_id: str, content: str, reply_to: str | None) -> list[Callable[[str, int], str]]:
        """The encoders of one reply's ``msg.out`` parts per (device, seq), in order (the whole answer, T1.452);
        ``corr`` only for a device that sent *reply_to*; the last part also gets the ``file`` / ``notice`` body
        fields of a ``file_store_send.send_file`` call (ATT-4)."""
        extra = _BODY.get()
        texts, schema = outbound.parts(content, self._adapter.settings.answer_max_bytes), self._schema
        if schema is None:
            raise RuntimeError("glasses adapter: frame router not bound")
        sizes = len(content.encode(errors="replace")), sum(len(t.encode()) for t in texts), len(texts)
        logger.info("glasses adapter: reply %d bytes, sent %d bytes in %d parts", *sizes)  # counts only, never text
        senders = self.text.dedupe.senders(reply_to) if reply_to else frozenset()
        lane, names = chat_id.removeprefix(f"{PLATFORM_NAME}:"), self.names

        def builder(text: str, final: bool) -> Callable[[str, int], str]:
            def build(device_id: str, seq: int) -> str:
                corr = reply_to if device_id in senders else None
                frame = outbound.msg_out(text, chat_id, corr, (seq, _ulid(), _now()))
                if final and extra is not None:  # a device below level 4 gets the text line without ``file``
                    shown = {k: v for k, v in extra.items() if k != "file"} if names.drops_file(device_id) else extra
                    frame["body"] = cast(MsgOutBody, {**frame["body"], **shown})
                frame = outbound.with_agent(frame if final else outbound.as_delta(frame), names.agent(device_id, lane))
                return encode(frame, schema)

            return build

        return [builder(text, i == len(texts) - 1) for i, text in enumerate(texts)]


def _reply_channels(
    settings: GlassesConfig, table: ConnectionTable, schema: FrameSchema, names: lane_agents.AgentNames
) -> reply_channel_io.ReplyChannels:
    """The reply channel over live sends (never the outbox) to the devices whose ``hello.protocol`` is 3 or more."""
    ports = reply_channel_io.Ports(
        table.send,
        lambda: names.at_least(REPLY_CHANNEL_PROTOCOL),
        lambda frame: encode(frame, schema),
        lambda: (_ulid(), _now()),
        names.level,
    )
    try:
        loop: asyncio.AbstractEventLoop | None = asyncio.get_running_loop()  # outside changes are pushed on it
    except RuntimeError:  # bound outside a loop (tests): outside changes are logged, not pushed
        loop = None
    return reply_channel_io.ReplyChannels(settings, default_state_dir(settings), ports, loop=loop)


def _voice_ports(table: ConnectionTable, schema: FrameSchema) -> voice_session.VoicePorts:
    """The live-only sender of ``voice.token`` (encoded here; never the outbox), the ``4403`` close, the stamp."""

    def send(device_id: str, frame: VoiceTokenFrame) -> bool:
        return table.send(device_id, encode(frame, schema))

    return voice_session.VoicePorts(
        send, lambda device_id: table.close_device(device_id, CLOSE_REVOKED), lambda: (_ulid(), _now())
    )


def _weather_ports(
    table: ConnectionTable, schema: FrameSchema, fetch: weather_fetch.Fetch
) -> weather_answer.WeatherPorts:
    """The live-only sender of the weather answers (encoded here; never the outbox), the stamp, the event loop."""

    def send(device_id: str, frame: weather_answer.WeatherAnswer) -> bool:
        return table.send(device_id, encode(frame, schema))

    return weather_answer.WeatherPorts(fetch, send, lambda: (_ulid(), _now()), time.monotonic, asyncio.sleep)
