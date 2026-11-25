# SPDX-License-Identifier: Apache-2.0
"""The reply channel (protocol/README.md, "Reply channel"): where answers and hand-off results reach the operator.
Pure core: no I/O, no Hermes import; ``glasses.reply_channel_io`` reads the gateway, the choice file and the clock.

* A channel id is a Hermes platform name, or ``APP`` (``glasses``) = the Wayfinch app: always offered, the default.
* ``offered``: every connected platform of the gateway (``GatewayConfig.get_connected_platforms()``, in its order)
  except ``glasses``, for which the DEFAULT profile has a home channel, narrowed (never widened) by the setting
  ``reply_channel.platforms`` when it is not empty; at most ``MAX_CHANNELS`` (the frame's bound). The label is the
  platform registry's ``label`` when the wire takes it (1-64 characters, no control or bidi character), else the
  platform name.
* ``choice_of``: the choice file's bytes are exactly ``{"platform": "<channel id>"}`` (one key, no duplicate), else
  ``None``; ``effective``: the choice when it is ``APP`` or offered now, else ``APP``.
* ``turn_line``: the setting's template with ``{channel}`` = the label (``reply_channel.app_name`` for the app);
  an empty template = no line.
"""

from __future__ import annotations

import json
import re
from collections.abc import Iterable
from dataclasses import dataclass
from typing import Literal, cast

from .generated.protocol_types import ErrorFrame, ReplyChannelChannelsItem, ReplyChannelFrame

APP = "glasses"  # the Wayfinch app's channel id (the plugin's own platform name)
REPLY_CHANNEL_PROTOCOL = 3  # the lowest hello.protocol that reads reply.channel and may send reply.channel.set
MAX_CHANNELS = 16  # reply.channel.channels maxItems (envelope.schema.json)
_PLATFORM = re.compile(r"[a-z][a-z0-9_-]{0,31}")  # envelope.schema.json $defs/platform
# reply.channel.channels[].label (envelope.schema.json): 1-64 code points, none a control, line or bidi character
_LABEL = re.compile("[^\x00-\x1f\x7f-\x9f\u061c\u200e\u200f\u2028\u2029\u202a-\u202e\u2066-\u2069]{1,64}")
UNAVAILABLE = "reply_channel_unavailable"
Decision = Literal["same", "write", "refuse"]


@dataclass(frozen=True)
class Offer:
    """One offered channel: its platform name and the label the phone shows."""

    platform: str
    label: str


@dataclass(frozen=True)
class Connected:
    """One connected platform of the gateway as ``reply_channel_io`` reads it: whether the default profile has a
    home channel for it (never the channel itself) and the registry's label, if any."""

    platform: str
    has_home: bool
    label: str | None = None


def label_of(platform: str, label: object) -> str:
    """*label* when the wire takes it, else the platform name (threat model C-RC-2)."""
    return label if isinstance(label, str) and _LABEL.fullmatch(label) else platform


def offered(connected: Iterable[Connected], allow: Iterable[str] = ()) -> tuple[Offer, ...]:
    """The offered channels (see the module text), in the gateway's order, each platform once."""
    narrow, out = frozenset(allow), dict[str, Offer]()
    for item in connected:
        name = item.platform
        if name == APP or not item.has_home or _PLATFORM.fullmatch(name) is None or name in out:
            continue
        if narrow and name not in narrow:
            continue
        out[name] = Offer(name, label_of(name, item.label))
    return tuple(out.values())[:MAX_CHANNELS]


def _no_duplicates(pairs: list[tuple[str, object]]) -> dict[str, object]:
    keys = [key for key, _ in pairs]
    if len(set(keys)) != len(keys):
        raise ValueError("duplicate key")
    return dict(pairs)


def choice_of(raw: bytes) -> str | None:
    """The channel id of the choice file's bytes, or ``None`` when they are not exactly ``{"platform": <id>}``."""
    try:
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=_no_duplicates)
    except (ValueError, UnicodeDecodeError):
        return None
    if not isinstance(value, dict) or set(value) != {"platform"}:
        return None
    platform = value["platform"]
    return platform if isinstance(platform, str) and _PLATFORM.fullmatch(platform) else None


def file_text(platform: str) -> str:
    """The choice file's text for *platform* (root's contract: one key)."""
    return json.dumps({"platform": platform}) + "\n"


def effective(choice: str | None, offers: Iterable[Offer]) -> str:
    """The channel in effect: *choice* when it is the app or offered now, else the app."""
    if choice is not None and (choice == APP or any(o.platform == choice for o in offers)):
        return choice
    return APP


def decide(requested: str, current: str, offers: Iterable[Offer]) -> Decision:
    """A ``reply.channel.set``: ``same`` (nothing written, C-RC-7), ``write``, or ``refuse`` (not offered now)."""
    if requested == current:
        return "same"
    return "write" if effective(requested, offers) == requested else "refuse"


def channel_name(current: str, offers: Iterable[Offer], app_name: str) -> str:
    """What ``{channel}`` says: the offered label, or *app_name* for the app."""
    if current == APP:
        return app_name
    return next((o.label for o in offers if o.platform == current), current)


def turn_line(template: str, channel: str) -> str | None:
    """The per-turn line, or ``None`` when the template is empty (``{channel}`` replaced, no other placeholder)."""
    return template.replace("{channel}", channel) if template else None


def channel_frame(current: str, offers: Iterable[Offer], header: tuple[str, str]) -> ReplyChannelFrame:
    """``reply.channel`` (ephemeral S->D: no ``seq``)."""
    items = [cast(ReplyChannelChannelsItem, {"platform": o.platform, "label": o.label}) for o in offers]
    frame = {"v": 1, "id": header[0], "type": "reply.channel", "ts": header[1]}
    return cast(ReplyChannelFrame, {**frame, "body": {"current": current, "channels": items}})


def refusal_frame(corr: str, header: tuple[str, str]) -> ErrorFrame:
    """``error`` ``reply_channel_unavailable`` answering the set frame *corr* (connection-scoped: no ``seq``)."""
    body = {"code": UNAVAILABLE, "message": "reply channel not offered"}
    return cast(ErrorFrame, {"v": 1, "id": header[0], "type": "error", "ts": header[1], "corr": corr, "body": body})
