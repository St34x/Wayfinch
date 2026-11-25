# SPDX-License-Identifier: Apache-2.0
"""Agent names of the lanes (protocol/README.md, "Agent names"): which Hermes profile answers on a lane, for
``msg.out.agent`` and ``welcome.agents``. Pure core: no I/O, no Hermes import; the route table comes in as a value
(``lane_routes.read`` takes it from the running gateway once, when the frame router is bound).

* ``Routes``: the gateway's table. ``route(chat_id, user_id)`` is the profile of the first matching
  ``gateway.profile_routes`` entry, ``None`` when none matches (or the gateway does not multiplex: Hermes then ignores
  the routes), ``""`` when the match failed; ``served`` the profiles this gateway serves; ``home`` its own profile,
  where Hermes runs a turn no route claims.
* ``profile_of``: the profile of chat ``glasses:<lane>`` the way Hermes routes it (no route = ``home``), or ``None``
  (no name is sent) when the target is not served (the inbound path refuses that lane, ``lane_unrouted``), the match
  failed, or the name is not a protocol profile name. The name always comes from the server's table, never from agent
  output: a hand-off result the Kanban notifier sends to the creating chat (``glasses:<front-desk lane>``) carries the
  name of that lane's profile.
* ``AgentNames``: per device, whether its last ``hello.protocol`` was ``AGENT_NAMES_PROTOCOL`` (2) or more. Only then
  do ``agent`` and ``welcome`` give names: a protocol-1 phone refuses an unknown body key, so it gets byte-identical
  frames as before; ``replay`` drops ``agent`` from a stored ``msg.out`` replayed to it (stored while the device last
  said 2). Unknown devices (none since the start) get no names. Names are looked up once per (device, lane). Each
  ``welcome`` item also carries the lane's ``name`` / ``about`` from the config (``agents``), when set. The same
  levels gate ``msg.out.file`` (``ATTACHMENTS_PROTOCOL``, 4; protocol/README.md, "Attachments"): ``drops_file`` for
  a frame built for a device that said less, and ``replay`` drops a stored ``file`` for it.
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable, Iterable, Mapping
from dataclasses import dataclass, field
from typing import cast

from .config_core import PLATFORM_NAME
from .envelope import FrameSchema
from .envelope_encode import encode
from .generated.protocol_types import Frame, WelcomeAgentsItem

AGENT_NAMES_PROTOCOL = 2  # the lowest hello.protocol that reads msg.out.agent and welcome.agents
ATTACHMENTS_PROTOCOL = 4  # the lowest hello.protocol that reads msg.out.file and welcome.limits.maxUpload
PROFILE_NAME = re.compile(r"[a-z0-9][a-z0-9_-]{0,63}")  # envelope.schema.json $defs/profile
_KEY_NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_]{0,63}")
# welcome.agents[].name / .about (envelope.schema.json): 1-64 / 1-120 code points, none a control or bidi override
_NAME_MAX, _ABOUT_MAX = 64, 120
_LABEL_CHAR = "[^\x00-\x1f\x7f-\x9f\u2028\u2029\u202a-\u202e\u2066-\u2069]"


def _wire_text(text: str | None, limit: int) -> str | None:
    """*text* when the wire takes it as a ``name`` / ``about`` of at most *limit* characters, else ``None`` (left
    out): the config check refuses the same values, so this only keeps a frame valid (an empty ``about`` is "none")."""
    if not isinstance(text, str) or re.fullmatch(f"{_LABEL_CHAR}{{1,{limit}}}", text) is None:
        return None
    return text


@dataclass(frozen=True)
class Routes:
    """The gateway's route table, taken once (see the module text)."""

    route: Callable[[str, str], str | None]
    served: frozenset[str]
    home: str


def profile_of(routes: Routes, lane: str, device_id: str) -> str | None:
    """The profile of chat ``glasses:<lane>`` for the device *device_id*, or ``None`` when no name may be sent."""
    routed = routes.route(f"{PLATFORM_NAME}:{lane}", device_id)
    name = routes.home if routed is None else routed
    if name not in routes.served or PROFILE_NAME.fullmatch(name) is None:
        return None
    return name


@dataclass
class AgentNames:
    """Which devices read agent names, and the name of each (device, lane); ``routes`` None = no names at all.
    ``labels`` and ``about`` (lane -> text, the config's ``agents.name`` / ``agents.about``, written by the server's
    operator, never by an agent) add ``name`` / ``about`` to a lane's ``welcome.agents`` item; a text the wire would
    refuse is left out (``_wire_text``)."""

    routes: Routes | None = None
    labels: Mapping[str, str] = field(default_factory=dict)
    about: Mapping[str, str] = field(default_factory=dict)
    # reply.quote_max_chars: welcome.limits.maxQuoteChars for a device of level 5 or more; None = left out
    quote_max_chars: int | None = None
    _readers: set[str] = field(default_factory=set)
    _names: dict[tuple[str, str], str | None] = field(default_factory=dict)
    _levels: dict[str, int] = field(default_factory=dict)

    def hello(self, device_id: str, protocol: int) -> None:
        """Record the device's ``hello.protocol``: 2 or more reads names from now on, 1 does not."""
        self._levels[device_id] = protocol
        if protocol >= AGENT_NAMES_PROTOCOL:
            self._readers.add(device_id)
        else:
            self._readers.discard(device_id)

    def level(self, device_id: str) -> int:
        """The device's last ``hello.protocol`` since the start; 0 for a device that sent none."""
        return self._levels.get(device_id, 0)

    def at_least(self, protocol: int) -> list[str]:
        """The devices whose last ``hello.protocol`` was *protocol* or more."""
        return [device_id for device_id, level in self._levels.items() if level >= protocol]

    def agent(self, device_id: str, lane: str) -> str | None:
        """``msg.out.agent`` for the device: the lane's profile, or ``None`` (field left out)."""
        if device_id not in self._readers or self.routes is None:
            return None
        key = (device_id, lane)
        if key not in self._names:
            self._names[key] = profile_of(self.routes, lane, device_id)
        return self._names[key]

    def welcome(self, device_id: str, lanes: Iterable[str]) -> list[WelcomeAgentsItem]:
        """``welcome.agents``: one item per lane of *lanes* that has a name, in order, with the lane's configured
        ``name`` and ``about`` when set; empty = field left out. *lanes* are the device's granted lanes only."""
        items: list[WelcomeAgentsItem] = []
        for lane in dict.fromkeys(lanes):
            profile = self.agent(device_id, lane)
            if profile is None:
                continue
            item: WelcomeAgentsItem = {"lane": lane, "profile": profile}
            name, about = _wire_text(self.labels.get(lane), _NAME_MAX), _wire_text(self.about.get(lane), _ABOUT_MAX)
            if name is not None:
                item["name"] = name
            if about is not None:
                item["about"] = about
            items.append(item)
        return items

    def drops_file(self, device_id: str) -> bool:
        """Whether a ``msg.out`` built now for the device leaves out ``file``: its last ``hello.protocol`` was below
        ``ATTACHMENTS_PROTOCOL`` (a lower phone refuses the unknown key). A device with no ``hello`` since the start
        keeps it in the stored frame: ``replay`` decides at its next ``hello``."""
        level = self._levels.get(device_id)
        return level is not None and level < ATTACHMENTS_PROTOCOL

    def replay(self, device_id: str, texts: list[str], schema: FrameSchema) -> list[str]:
        """The stored frames to replay: unchanged for a device that reads names and files, else each without the
        ``agent`` (below level 2) and ``file`` (below level 4) keys it does not read."""
        keys: tuple[str, ...] = () if device_id in self._readers else ("agent",)
        if self.drops_file(device_id):
            keys = (*keys, "file")
        if not keys:
            return texts
        return [_without(text, schema, keys) for text in texts]


def plain(text: str, schema: FrameSchema) -> str:
    """An encoded ``msg.out`` without its ``agent`` key, byte-identical to the frame built without it (``agent`` is
    the last key of the body and ``encode`` keeps key order); any other text unchanged."""
    return _without(text, schema, ("agent",))


def _without(text: str, schema: FrameSchema, keys: tuple[str, ...]) -> str:
    """An encoded ``msg.out`` without the body *keys* it has, byte-identical to the frame built without them
    (``encode`` keeps key order); any other text unchanged."""
    if not any(f'"{key}"' in text for key in keys):
        return text
    frame = json.loads(text)
    body = frame.get("body") if isinstance(frame, dict) and frame.get("type") == "msg.out" else None
    if not isinstance(body, dict) or not any(key in body for key in keys):
        return text
    for key in keys:
        body.pop(key, None)
    return encode(cast(Frame, frame), schema)


def key_names(metadata: Iterable[object] | None) -> list[str]:
    """The key NAMES of a ``send()`` metadata mapping for a log line (never a value), sorted; a key that is not a
    plain identifier is shown as ``<other>``."""
    if not metadata:
        return []
    return sorted({k if isinstance(k, str) and _KEY_NAME.fullmatch(k) else "<other>" for k in metadata})
