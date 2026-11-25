# SPDX-License-Identifier: Apache-2.0
"""Reply to a message (protocol level 5, ``protocol/README.md`` "Reply to a message"): what a ``msg.in.replyTo`` becomes
in the Hermes ``MessageEvent``. Pure: no Hermes import, no I/O.

``event_fields(reply_to, level, max_chars)`` gives the keyword arguments of the pinned ``MessageEvent``
(``gateway/platforms/event.py``: ``reply_to_message_id``, ``reply_to_text``, ``reply_to_is_own_message``); Hermes then
writes ``[Replying to: "<text>"]`` (``[Replying to your previous message: ...]`` when the quote is its own) above the
text for the agent (``gateway/run_inbound.py`` ``_prepend_inbound_reply_context``). The result is empty (no reply
context, the message goes on as plain text) when the frame has no ``replyTo``, when the device's last ``hello.protocol``
is below ``REPLY_PROTOCOL`` (ignored, never refused: the operator's own text is never lost for a quote), or when the
quote is empty once cleaned.

The quoted text is plain text: never rendered, parsed or run here; Markdown and HTML stay literal characters. Control
characters (U+0000-U+001F except tab and line feed, U+007F-U+009F) are removed, then the text is cut to *max_chars*
code points (``reply.quote_max_chars``; 0 = no cut of ours, the schema's 2048-byte bound stays) and a cut text ends
with ``…``. A file quote becomes ``File: <name> (<size> bytes)`` (the name passed the schema's one-line pattern). The
``id`` and ``author`` are the phone's words: they only fill these fields and are never used to route, authorise or
look anything up. ``log_line`` names the id only, never the text.
"""

from __future__ import annotations

import re
from collections.abc import Mapping

from .generated.protocol_types import MsgInReplyTo

REPLY_PROTOCOL = 5  # the lowest hello.protocol that reads welcome.limits.maxQuoteChars and may send msg.in.replyTo
ELLIPSIS = "…"
_CONTROL = re.compile("[\x00-\x08\x0b-\x1f\x7f-\x9f]")  # C0 but tab and line feed, DEL, C1


def clean(text: str) -> str:
    """*text* without control characters (tab and line feed kept) and without leading or trailing whitespace."""
    return _CONTROL.sub("", text).strip()


def cut(text: str, max_chars: int) -> str:
    """*text* cut to *max_chars* code points, a cut one ending with ``…``; 0 = unchanged."""
    if max_chars <= 0 or len(text) <= max_chars:
        return text
    return text[:max_chars].rstrip() + ELLIPSIS


def quote_text(reply_to: MsgInReplyTo, max_chars: int) -> str:
    """The text Hermes quotes: the cleaned, cut text, or the file line of a file quote; "" when nothing is left."""
    file = reply_to.get("file")
    if reply_to["kind"] == "file" and file is not None:
        return cut(f"File: {clean(file['name'])} ({file['size']} bytes)", max_chars)
    return cut(clean(reply_to.get("text", "")), max_chars)


def event_fields(reply_to: MsgInReplyTo | None, level: int, max_chars: int) -> dict[str, object]:
    """The ``MessageEvent`` reply fields of a ``msg.in`` (module docstring); ``{}`` = no reply context."""
    if reply_to is None or level < REPLY_PROTOCOL:
        return {}
    text = quote_text(reply_to, max_chars)
    if not text:
        return {}
    return {
        "reply_to_message_id": reply_to["id"],
        "reply_to_text": text,
        "reply_to_is_own_message": reply_to["author"] == "agent",
    }


def log_line(reply_to: MsgInReplyTo | None, level: int, fields: Mapping[str, object]) -> str | None:
    """One log line for a ``replyTo`` (the id, the outcome, never the text); None when the frame had none."""
    if reply_to is None:
        return None
    if level < REPLY_PROTOCOL:
        outcome = f"ignored (device level {level})"
    else:
        outcome = "handed on" if fields else "ignored (empty quote)"
    return f"msg.in replyTo id={reply_to['id']} {outcome}"
