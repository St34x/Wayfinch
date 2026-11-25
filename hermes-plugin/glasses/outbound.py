# SPDX-License-Identifier: Apache-2.0
"""Outbound answers (T1.09b): what a gateway ``send()`` becomes. Pure core: no I/O, no clock, no Hermes import.

* ``lane_of_chat``: ``chat_id`` must be ``glasses:<lane>`` with ``lane`` in the config ``lanes`` (``lanes: []``: any
  lane name); anything else is refused (``BAD_CHAT``).
* ``recipients``: every registry device that is not revoked and has the lane in its registry ``lanes`` (the device's
  outbound grant, as ``registry_parse.granted_lanes`` read it: ``*`` = every config lane; ``GLASSES_ALLOWED_USERS``
  stays the gateway's inbound check), and apart from them every revoked device, whatever its lanes (the caller purges
  their outbox rows).
* ``cut``: a ``text`` over ``TEXT_BUDGET`` (2048) UTF-8 bytes is cut on a code-point boundary to at most 2045 bytes
  plus ``…`` (U+2026); no longer on the answer path (T1.452), which sends ``parts``: the whole answer as consecutive
  ``msg.out`` frames of at most ``TEXT_BUDGET`` bytes, with an optional total limit ``answer_max_bytes`` (0 = none).
* ``msg_out`` / ``as_delta`` / ``overflow_error``: the ``msg.out`` (``kind`` ``answer``, ``final`` true; ``as_delta``
  makes it ``delta``/false for a part
  before the last; ``with_agent`` adds the optional ``agent`` name) and the ``error`` ``outbox_overflow`` frames, both
  with ``seq``.
* Reply channel (``glasses.reply_delivery``): ``channel_text`` fills a ``reply_channel.*_text`` template with the
  channel's label; ``long_ref`` / ``with_long_ref`` make the stub of an answer forwarded to another channel
  (``longRef`` ``{id, channel, profile, status sent}``, ``fullText`` only for ``app_copy`` ``full``, at most
  ``FULL_TEXT_BUDGET`` bytes, ``truncated`` true when cut; the stub text at most ``STUB_BUDGET`` bytes);
  ``as_system_notice`` makes the ``notice`` ``system`` frame of a forward that failed.
"""

from __future__ import annotations

from collections.abc import Iterable
from typing import Protocol, cast

from .config_core import PLATFORM_NAME, GlassesConfig
from .envelope_rules import MSG_OUT_TEXT_WITH_LONGREF
from .envelope_text import cut_utf8
from .generated.protocol_types import ErrorBody, ErrorFrame, MsgOutBody, MsgOutFrame, MsgOutLongRef

TEXT_BUDGET = 2048  # bytes of msg.out text (protocol/README.md; envelope.schema.json maxBytes)
STUB_BUDGET = MSG_OUT_TEXT_WITH_LONGREF  # 512 bytes of msg.out text beside a longRef (envelope.schema.json)
FULL_TEXT_BUDGET = 4096  # bytes of msg.out.longRef.fullText (envelope_rules.BYTE_LIMITS; envelope.schema.json)
ELLIPSIS = "\u2026"
BAD_CHAT = "glasses: chat_id must be glasses:<lane> with a configured lane"
NO_RECIPIENT = "glasses: no enrolled device holds this lane"
OVERFLOW_MESSAGE = "outbox full: the oldest frame was dropped"


class DeviceView(Protocol):
    """The part of a registry ``Device`` this module reads."""

    @property
    def device_id(self) -> str: ...

    @property
    def lanes(self) -> tuple[str, ...]: ...

    @property
    def revoked_at(self) -> str | None: ...


def lane_of_chat(chat_id: object, cfg: GlassesConfig) -> str | None:
    """The lane of a ``glasses:<lane>`` chat id, or None when the id is malformed or the lane is not configured."""
    prefix = f"{PLATFORM_NAME}:"
    if not isinstance(chat_id, str) or not chat_id.startswith(prefix):
        return None
    lane = chat_id[len(prefix) :]
    if not lane or (cfg.lanes and lane not in cfg.lanes):
        return None
    return lane


def recipients(devices: Iterable[DeviceView], lane: str) -> tuple[list[str], list[str]]:
    """``(to, revoked)``: the active devices holding *lane*, and every revoked device, whatever its lanes (to purge)."""
    to: list[str] = []
    revoked: list[str] = []
    for device in devices:
        if device.revoked_at is not None:
            revoked.append(device.device_id)
        elif lane in device.lanes:
            to.append(device.device_id)
    return to, revoked


def cut(text: str) -> str:
    """*text* unchanged when it fits ``TEXT_BUDGET`` bytes, else cut on a code-point boundary and ended by ``…``. A
    lone surrogate (which ``encode`` refuses) becomes ``?`` first."""
    text = text.encode("utf-8", "replace").decode("utf-8")
    if len(text.encode()) <= TEXT_BUDGET:
        return text
    return cut_utf8(text, TEXT_BUDGET - len(ELLIPSIS.encode())) + ELLIPSIS


def parts(text: str, max_bytes: int = 0) -> list[str]:
    """The whole *text* as ``msg.out`` texts of at most ``TEXT_BUDGET`` bytes each, cut on code-point boundaries, in
    order (T1.452: no length cap on an answer; the phone joins the parts up to the ``final`` one). *max_bytes* > 0 is
    the operator's optional total limit (config ``answer_max_bytes``; 0 = unlimited, the default): a longer text is
    cut to it first and ended by ``…``. A lone surrogate becomes ``?``; an empty text is one empty part."""
    text = text.encode("utf-8", "replace").decode("utf-8")
    if max_bytes > 0 and len(text.encode()) > max_bytes:
        text = cut_utf8(text, max(0, max_bytes - len(ELLIPSIS.encode()))) + ELLIPSIS
    out: list[str] = []
    while len(text.encode()) > TEXT_BUDGET:
        head = cut_utf8(text, TEXT_BUDGET)
        out.append(head)
        text = text[len(head) :]
    out.append(text)
    return out


def msg_out(text: str, chat_id: str, corr: str | None, header: tuple[int, str, str]) -> MsgOutFrame:
    """The ``msg.out`` answer frame (``kind`` ``answer``, ``final`` true); *header* is ``(seq, id, ts)``."""
    seq, frame_id, ts = header
    frame: MsgOutFrame = {
        "v": 1,
        "id": frame_id,
        "type": "msg.out",
        "ts": ts,
        "seq": seq,
        "body": {"kind": "answer", "text": text, "chatId": chat_id, "final": True},
    }
    if corr is not None:
        frame["corr"] = corr
    return frame


def as_delta(frame: MsgOutFrame) -> MsgOutFrame:
    """A part before the last of a long answer: the same frame as ``kind`` ``delta`` with ``final`` false."""
    frame["body"] = {**frame["body"], "kind": "delta", "final": False}
    return frame


def with_agent(frame: MsgOutFrame, agent: str | None) -> MsgOutFrame:
    """The frame with ``agent`` (the lane's profile, ``glasses.lane_agents``) as the last body key; ``None`` leaves
    the frame unchanged (a protocol-1 device, or no name known)."""
    if agent is not None:
        frame["body"] = {**frame["body"], "agent": agent}
    return frame


def channel_text(template: str, channel: str, budget: int = TEXT_BUDGET) -> str:
    """A reply-channel text for the app (``reply_channel.stub_text`` / ``failed_text``): *template* with
    ``{channel}`` = the channel's label, cut to *budget* UTF-8 bytes on a code-point boundary (the frame's bound)."""
    return cut_utf8(template.replace("{channel}", channel).encode("utf-8", "replace").decode("utf-8"), budget)


def long_ref(ref: tuple[str, str, str], content: str | None) -> MsgOutLongRef:
    """``msg.out.longRef`` ``{id, channel, profile, status sent}`` for *ref* ``(id, channel, profile)``; with
    *content* (``reply_channel.app_copy`` ``full``) also ``fullText``, cut to ``FULL_TEXT_BUDGET`` bytes on a code-point
    boundary with ``truncated`` true when it was cut."""
    out: MsgOutLongRef = {"id": ref[0], "channel": ref[1], "profile": ref[2], "status": "sent"}
    if content is not None:
        whole = content.encode("utf-8", "replace").decode("utf-8")
        out["fullText"] = cut_utf8(whole, FULL_TEXT_BUDGET)
        if out["fullText"] != whole:
            out["truncated"] = True
    return out


def _body_before_agent(frame: MsgOutFrame, extra: dict[str, object]) -> MsgOutFrame:
    """*frame* with *extra* keys added to its body in front of ``agent``, which stays the last key (``lane_agents``)."""
    body = {key: value for key, value in frame["body"].items() if key != "agent"}
    agent = {"agent": frame["body"]["agent"]} if "agent" in frame["body"] else {}
    frame["body"] = cast(MsgOutBody, {**body, **extra, **agent})
    return frame


def with_long_ref(frame: MsgOutFrame, ref: MsgOutLongRef) -> MsgOutFrame:
    """The stub of an answer forwarded to another channel: the frame with ``longRef``."""
    return _body_before_agent(frame, {"longRef": ref})


def as_system_notice(frame: MsgOutFrame) -> MsgOutFrame:
    """The frame as ``kind`` ``notice`` with ``notice.kind`` ``system`` (a forward that failed)."""
    frame["body"] = {**frame["body"], "kind": "notice"}
    return _body_before_agent(frame, {"notice": {"kind": "system"}})


def overflow_error(header: tuple[int, str, str]) -> ErrorFrame:
    """The outboxed ``error`` ``outbox_overflow`` (with ``seq``, README Delivery); *header* is ``(seq, id, ts)``."""
    seq, frame_id, ts = header
    body: ErrorBody = {"code": "outbox_overflow", "message": OVERFLOW_MESSAGE}
    return {"v": 1, "id": frame_id, "type": "error", "ts": ts, "seq": seq, "body": body}
