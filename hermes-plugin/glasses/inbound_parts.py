# SPDX-License-Identifier: Apache-2.0
"""Multi-part ``msg.in`` (T1.454): a text of any length. Pure core: no Hermes import, no I/O, no clock.

A text over 2048 UTF-8 bytes (one frame's ``msg.in.text`` limit, the same part size as ``msg.out``) arrives as
consecutive ``msg.in`` frames, split by the phone on code points:

* part 0: ``part`` 0, ``final`` false, no ``partOf``;
* part k > 0: ``part`` k, ``partOf`` = the envelope ``id`` of part 0, ``final`` false except on the last part.

A frame without ``part`` is a whole text (``final`` absent or true, no ``partOf``). ``Parts`` holds at most one open
text per device and joins it in order once its ``final`` part arrives; the joined text gets the id of part 0 (the id the
phone's send returned and an answer's ``corr`` names). A part that does not continue the open text (wrong index, other
``partOf``, other chat, no open text) or a new text while one is open breaks the open text: it is dropped and refused
(``broken``), nothing reaches the agent. No size cap: the connection's inbound byte budget paces a device.
"""

from __future__ import annotations

from dataclasses import dataclass, field

from .generated.protocol_types import MsgInBody


@dataclass
class Assembly:
    """An open multi-part text: the id of part 0, its chat, the texts and frame ids received so far, in order."""

    first_id: str
    chat_id: str
    texts: list[str] = field(default_factory=list)
    ids: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class Joined:
    """A whole text: *message_id* is the id of part 0 (or of the one frame); *ids* every frame id it came in."""

    text: str
    message_id: str
    ids: tuple[str, ...]


def well_formed(body: MsgInBody) -> bool:
    """Whether the part fields agree: ``partOf`` only on parts after the first, ``final`` false only with ``part``."""
    part = body.get("part")
    if part is None:
        return "partOf" not in body and body.get("final", True) is not False
    return (part == 0) == ("partOf" not in body)


def continues(body: MsgInBody) -> bool:
    """A part after the first (it needs an open text)."""
    return body.get("part", 0) > 0


def opens(body: MsgInBody) -> bool:
    """Part 0 of a text that has more parts."""
    return body.get("part") == 0 and body.get("final", True) is False


class Parts:
    """The open multi-part text of each device (module docstring)."""

    def __init__(self) -> None:
        self._open: dict[str, Assembly] = {}

    def drop(self, device_id: str) -> Assembly | None:
        """Remove and return the device's open text (a new text arrived, or the device was purged)."""
        return self._open.pop(device_id, None)

    def start(self, device_id: str, chat_id: str, frame_id: str, text: str) -> None:
        """Open a text with part 0 (the caller dropped any open one first)."""
        self._open[device_id] = Assembly(frame_id, chat_id, [text], [frame_id])

    def fits(self, device_id: str, chat_id: str, body: MsgInBody) -> bool:
        """Whether part k > 0 continues the device's open text: same ``partOf`` and chat, the next index."""
        open_ = self._open.get(device_id)
        return (
            open_ is not None
            and open_.first_id == body.get("partOf")
            and open_.chat_id == chat_id
            and body.get("part") == len(open_.texts)
        )

    def add(self, device_id: str, frame_id: str, body: MsgInBody) -> Joined | None:
        """Add a part that ``fits``: the ``Joined`` text on its final part, ``None`` while more parts are due."""
        open_ = self._open[device_id]
        open_.texts.append(body["text"])
        open_.ids.append(frame_id)
        if body.get("final", True) is False:
            return None
        del self._open[device_id]
        return Joined("".join(open_.texts), open_.first_id, tuple(open_.ids))
