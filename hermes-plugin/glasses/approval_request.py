# SPDX-License-Identifier: Apache-2.0
"""The ``approval.request`` builder and the ``approval.response`` check (T1.354b; protocol/README.md, Message types;
SEC delta ``glasses-status-approvals-threat-delta.md`` section 8). Pure: no Hermes import, no I/O, clock passed in.

* ``ask_of(kwargs)`` keeps only ``command``, ``surface``, ``session_key`` and ``pattern_keys`` of Hermes'
  ``pre_approval_request`` kwargs (``description``, ``pattern_key``, ``reason`` or any other key never reaches the
  builder). ``pattern_keys`` (Hermes' fixed pattern ids) only binds the answer to Hermes' entry; it is never sent.
* ``build_request`` refuses every ``source`` but ``hermes`` (root-side, notify-only and phone-skill items never travel
  on the Hermes link) and every ``surface`` but ``gateway``. The body holds the allowlist fields it can fill:
  ``approvalId``, ``source``, ``summary``, ``choices``, ``requestedAt``, ``expiresAt``, ``forText`` when there is
  one, ``profile`` and ``detail``. Never ``cwd`` or ``tool``.
* ``profile``: the ``Ask``'s profile (``status_wiring`` takes it from Hermes' session context through
  ``approval_profile``, never from the hook's kwargs), sent only when ``wire_profile`` keeps it: the wire pattern
  ``PROFILE_PATTERN`` and not a ``RESERVED_PROFILES`` word.
* ``detail``: when the one-line ``summary`` had to be cut, the whole command as ``filter_block`` text when it fits
  ``DETAIL_MAX`` bytes; when it does not, the cut block, and ``choices`` is ``["deny"]`` (a command nobody can read
  in full can only be refused; ``Desk`` then resolves a ``once`` as ``deny``). A summary that was not cut: no
  ``detail``.
* ``filter_choices``: ``once`` is kept, ``session``/``always``/anything else dropped, ``deny`` always first.
* ``filter_line``: NFKC, card glyphs mapped, C0/C1 controls to spaces, format characters (bidi, zero-width) and lone
  surrogates dropped, whitespace collapsed to one line, cut with ``…`` within the byte limit. ``filter_block``: the
  same, but line breaks (``\\n``) kept and each line's trailing whitespace trimmed.
* ``Desk``: ``forText`` only from this plugin's own ``msg.in`` that started the turn (``note_msg_in`` then
  ``turn_start`` with the same message id); a turn started any other way (cron, hand-off, another platform) has none.
  ``answer`` checks an ``approval.response`` and returns one audit line (``status_wiring`` logs it): ``approvalId``,
  choice, ``via``, outcome code; never the summary or ``forText``. Unknown id, a second answer, a device without the
  lane or an answer after ``expiresAt``: no-op. A ``via`` other than ``phone`` (``PHONE_VIA``): no-op, outcome
  ``via``, the card stays (approvals on the glasses are not built). A choice that was not offered: resolved as
  ``deny``. The card's life is ``DeskPorts.timeout_s`` (the ``approval_ttl_s`` setting).
* The answer resolves exactly the Hermes entry the card was built for, never the session's oldest one (T1.354c,
  SEC R2-I1): ``ask`` lists the session's pending entries (``list_gateway_approvals``) and binds the first whose
  ``command`` and ``pattern_keys`` equal the ask's and whose ``request_id`` no other card holds (``match_request_id``);
  none, or the list raised: refused (``unbound`` / ``pending``), no card, no id burnt. ``answer`` resolves that bound
  ``request_id`` only. Hermes resolved none: outcome ``gone``; the resolve port raised: outcome ``port_error`` (one
  audit line either way). ``close`` (Hermes' ``post_approval_response``) drops the session's cards whose bound id
  is no longer pending, never by command (REV S-1; all of the session's when the list raises or the decided
  pattern keys are missing). ``expire_due`` drops the cards past ``expiresAt``.
"""

from __future__ import annotations

import re
import unicodedata
from collections import OrderedDict
from collections.abc import Callable, Collection, Iterable, Mapping
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Final, Literal

from .config_core import PLATFORM_NAME
from .envelope_text import cut_utf8
from .generated.protocol_types import ApprovalRequestBody, ApprovalRequestFrame, ApprovalResponseBody

Choice = Literal["once", "deny"]
SOURCE: Final = "hermes"
SURFACES: Final = frozenset({"gateway"})
HERMES_GATEWAY_CHOICES: Final = ("once", "session", "always", "deny")  # what Hermes' gateway prompt offers
SUMMARY_MAX, FOR_TEXT_MAX = 300, 200
DETAIL_MAX: Final = 4000  # = the byte limit of approval.request.detail (protocol/README.md, Limits)
PROFILE_PATTERN: Final = re.compile(r"[a-z][a-z0-9_-]{0,31}")  # = approval.request.profile in envelope.schema.json
# Names a card title must never carry: they would make a Hermes card read like another approval source.
RESERVED_PROFILES: Final = frozenset({"root_side", "rule_of_two", "notify", "hermes", "system"})
PHONE_VIA: Final = "phone"  # the only approval.response.via the server accepts (no approvals on the glasses)
MARKER: Final = "…"
GLYPHS: Final = str.maketrans({"▶": ">", "▷": ">", "━": "-", "◆": "*", "▸": ">", "►": ">", "◇": "*"})
DROPPED: Final = ("Cf", "Cs")  # format characters (bidi, zero-width, soft hyphen) and lone surrogates
MAX_PENDING, MAX_NOTED = 64, 256
ACCEPTED, DENIED_UNOFFERED, UNKNOWN, EXPIRED, FOREIGN = "accepted", "unoffered_denied", "unknown", "expired", "foreign"
GONE: Final = "gone"  # the card's Hermes entry is no longer pending: nothing was resolved
PORT_ERROR: Final = "port_error"  # Hermes' resolve raised: nothing is known to be resolved, the card is closed
VIA_REFUSED: Final = "via"  # an answer with a via other than PHONE_VIA: nothing resolved, the card stays
CARD_TTL_S: Final = 120.0  # GS-24 card TTL (SEC I7); Hermes' own approvals timeout still decides its entry


class BuildRefused(ValueError):
    """The builder was asked for a request it never sends; ``reason`` is a fixed code."""

    def __init__(self, reason: str) -> None:
        super().__init__(reason)
        self.reason = reason


@dataclass(frozen=True)
class Ask:
    """One Hermes approval prompt, reduced to what the builder may use."""

    source: str
    surface: str
    session_key: str
    command: str
    offered: tuple[str, ...] = HERMES_GATEWAY_CHOICES
    pattern_keys: tuple[str, ...] | None = None  # None: not a list of strings, so the card matches no Hermes entry
    coalesced: bool = False  # a coalesced follower's hook (Hermes shows no prompt of its own): never a card
    profile: str = ""  # the asking session's profile from Hermes' session context, never from the hook's kwargs


def _keys(value: object) -> tuple[str, ...] | None:
    if isinstance(value, list | tuple) and all(isinstance(key, str) for key in value):
        return tuple(value)
    return None


def ask_of(kwargs: Mapping[str, object]) -> Ask:
    """The ``Ask`` of a ``pre_approval_request`` (or ``post_approval_response``) hook's kwargs; every other key is
    dropped."""

    def text(key: str) -> str:
        value = kwargs.get(key)
        return value if isinstance(value, str) else ""

    keys = _keys(kwargs.get("pattern_keys"))
    coalesced = kwargs.get("coalesced") is not None and kwargs.get("coalesced") is not False
    return Ask(SOURCE, text("surface"), text("session_key"), text("command"), pattern_keys=keys, coalesced=coalesced)


def match_request_id(
    entries: object, command: str, pattern_keys: tuple[str, ...] | None, taken: Collection[str] = frozenset()
) -> str | None:
    """The ``request_id`` of the first of Hermes' pending *entries* (``list_gateway_approvals``) whose ``command`` and
    ``pattern_keys`` equal the card's and that is not *taken*; ``pattern_keys`` defaults as in Hermes' hook payload
    (``[pattern_key]``)."""
    if pattern_keys is None or not isinstance(entries, list):
        return None
    for entry in entries:
        if not isinstance(entry, Mapping):
            continue
        keys, request_id = _keys(entry.get("pattern_keys", [entry.get("pattern_key", "")])), entry.get("request_id")
        matched = entry.get("command", "") == command and keys == pattern_keys
        if matched and isinstance(request_id, str) and request_id and request_id not in taken:
            return request_id
    return None


def _ids(entries: object) -> frozenset[str] | None:
    """The ``request_id`` values of Hermes' pending *entries*; None when *entries* is not a list."""
    if not isinstance(entries, list):
        return None
    ids = (entry.get("request_id") for entry in entries if isinstance(entry, Mapping))
    return frozenset(request_id for request_id in ids if isinstance(request_id, str))


def refusal(ask: Ask) -> str | None:
    """The fixed code ``build_request`` refuses *ask* with, or None (checked before any id is drawn, QA I-1)."""
    if ask.source != SOURCE:
        return "source"
    if ask.surface not in SURFACES:
        return "surface"
    if ask.coalesced:
        return "coalesced"
    return None if filter_line(ask.command, SUMMARY_MAX) else "summary"


def _clean(text: str, kept: str = "") -> str:
    """NFKC, card glyphs mapped, format characters and lone surrogates dropped, C0/C1 controls to spaces (except
    *kept*)."""
    normal = unicodedata.normalize("NFKC", text).translate(GLYPHS)
    return "".join(
        ch if ch in kept or unicodedata.category(ch) != "Cc" else " "
        for ch in normal
        if unicodedata.category(ch) not in DROPPED
    )


def _cut(text: str, max_bytes: int) -> str:
    if len(text.encode("utf-8")) <= max_bytes:
        return text
    return cut_utf8(text, max_bytes - len(MARKER.encode("utf-8"))).rstrip() + MARKER


def _line(text: str) -> str:
    return " ".join(_clean(text).split())


def _block(text: str) -> str:
    return "\n".join(line.rstrip() for line in _clean(text, "\n").split("\n")).rstrip()


def filter_line(text: str, max_bytes: int) -> str:
    """*text* as one display line of at most *max_bytes* UTF-8 bytes (module docstring)."""
    return _cut(_line(text), max_bytes)


def filter_block(text: str, max_bytes: int) -> str:
    """*text* as display lines (``\\n`` kept, each line's trailing whitespace trimmed) of at most *max_bytes* bytes."""
    return _cut(_block(text), max_bytes)


def full_detail(command: str) -> tuple[str, bool] | None:
    """``(detail, whole)`` when the one-line summary of *command* is cut: the block text and whether it holds the whole
    command within ``DETAIL_MAX`` bytes (else it is cut too); None when the summary shows the whole command."""
    if len(_line(command).encode("utf-8")) <= SUMMARY_MAX:
        return None
    block = _block(command)
    return _cut(block, DETAIL_MAX), len(block.encode("utf-8")) <= DETAIL_MAX


def wire_profile(name: object) -> str:
    """*name* when it may travel as ``approval.request.profile`` (``PROFILE_PATTERN``, not in ``RESERVED_PROFILES``),
    else ``""`` (the field is left out)."""
    if not isinstance(name, str) or PROFILE_PATTERN.fullmatch(name) is None or name in RESERVED_PROFILES:
        return ""
    return name


def filter_choices(offered: Iterable[str]) -> list[Choice]:
    """``["deny"]`` or ``["deny", "once"]``: never ``session``/``always``, ``deny`` always present."""
    return ["deny", "once"] if "once" in set(offered) else ["deny"]


def _stamp(seconds: float) -> str:
    return datetime.fromtimestamp(seconds, UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def build_request(ask: Ask, approval_id: str, for_text: str | None, window: tuple[float, float]) -> ApprovalRequestBody:
    """The body for *ask*; *window* is ``(requested, expires)`` wall seconds. Raises ``BuildRefused``."""
    reason = refusal(ask)
    if reason is not None:
        raise BuildRefused(reason)
    summary, choices = filter_line(ask.command, SUMMARY_MAX), filter_choices(ask.offered)
    detail = full_detail(ask.command)
    if detail is not None and not detail[1]:
        choices = filter_choices(())  # the whole command does not fit detail: nobody can read it in full: deny-only
    if "deny" not in choices or not set(choices) <= {"deny", "once"}:
        raise BuildRefused("choices")  # unreachable by filter_choices; the encoder's own rule backs it
    body: ApprovalRequestBody = {
        "approvalId": approval_id,
        "source": "hermes",
        "summary": summary,
        "choices": choices,
        "requestedAt": _stamp(window[0]),
        "expiresAt": _stamp(window[1]),
    }
    line = filter_line(for_text or "", FOR_TEXT_MAX)
    if line:
        body["forText"] = line
    if wire_profile(ask.profile):
        body["profile"] = ask.profile
    if detail is not None:
        body["detail"] = detail[0]
    return body


def request_frame(body: ApprovalRequestBody, seq: int, header: tuple[str, str]) -> ApprovalRequestFrame:
    """The sequenced frame of *body*; *header* is ``(id, ts)``."""
    return {"v": 1, "id": header[0], "type": "approval.request", "ts": header[1], "seq": seq, "body": body}


@dataclass(frozen=True)
class Pending:
    chat_id: str
    session_key: str
    choices: tuple[str, ...]
    expires: float
    command: str = ""  # Hermes' (redacted) command and pattern keys: the card's Hermes entry (match_request_id)
    pattern_keys: tuple[str, ...] | None = None
    request_id: str = ""  # the Hermes entry bound at ``ask`` (SEC R2-I1): the only one an answer resolves


@dataclass(frozen=True)
class DeskPorts:
    """``wall`` (seconds), ``new_id`` (approval ids), ``pending(session_key)`` lists Hermes' pending entries,
    ``resolve(session_key, choice, request_id)`` answers that one entry (the number resolved), card TTL."""

    wall: Callable[[], float]
    new_id: Callable[[], str]
    pending: Callable[[str], object]
    resolve: Callable[[str, str, str], object]
    timeout_s: float = CARD_TTL_S


class Desk:
    """Pending requests by ``approvalId`` and the ``forText`` of each chat's current turn; on the adapter's loop."""

    def __init__(self, ports: DeskPorts) -> None:
        self._ports = ports
        self._pending: OrderedDict[str, Pending] = OrderedDict()
        self._noted: OrderedDict[str, tuple[str, str]] = OrderedDict()  # message id -> (chat id, text)
        self._for: dict[str, str] = {}

    def note_msg_in(self, chat_id: str, message_id: str, text: str) -> None:
        self._noted[message_id] = (chat_id, text)
        while len(self._noted) > MAX_NOTED:
            self._noted.popitem(last=False)

    def turn_start(self, chat_id: str, message_id: object) -> None:
        noted = self._noted.pop(message_id, None) if isinstance(message_id, str) else None
        if noted is not None and noted[0] == chat_id:
            self._for[chat_id] = noted[1]
        else:
            self._for.pop(chat_id, None)

    def turn_end(self, chat_id: str) -> None:
        self._for.pop(chat_id, None)

    def ask(self, chat_id: str, ask: Ask) -> ApprovalRequestBody:
        """Bind *ask* to its Hermes entry, build and remember the request for *chat_id*. Raises ``BuildRefused``
        before any approval id is drawn."""
        reason = refusal(ask)
        if reason is not None:
            raise BuildRefused(reason)
        request_id = self._bind(ask)
        now = self._ports.wall()
        window = (now, now + self._ports.timeout_s)
        body = build_request(ask, self._ports.new_id(), self._for.get(chat_id), window)
        keys = ask.pattern_keys
        pending = Pending(chat_id, ask.session_key, tuple(body["choices"]), window[1], ask.command, keys, request_id)
        self._pending[body["approvalId"]] = pending
        while len(self._pending) > MAX_PENDING:
            self._pending.popitem(last=False)
        return body

    def _bind(self, ask: Ask) -> str:
        """The ``request_id`` of *ask*'s Hermes entry that no card of the session holds yet."""
        try:
            entries = self._ports.pending(ask.session_key)
        except Exception:  # noqa: BLE001 - a raising list port never yields a card (fail closed)
            raise BuildRefused("pending") from None
        taken = {p.request_id for p in self._pending.values() if p.session_key == ask.session_key}
        request_id = match_request_id(entries, ask.command, ask.pattern_keys, taken)
        if request_id is None:
            raise BuildRefused("unbound")
        return request_id

    def close(self, decided: Ask) -> list[tuple[str, Pending]]:
        """Hermes decided an approval of the session: the closed ``(approvalId, card)`` pairs (module docstring)."""
        try:
            live = _ids(self._ports.pending(decided.session_key))
        except Exception:  # noqa: BLE001 - unknown pending state: every card of the session is closed
            live = None
        closed: list[tuple[str, Pending]] = []  # REV S-1: by bound id only, never by command (identical twins)
        for approval_id, p in list(self._pending.items()):
            gone = decided.pattern_keys is None or live is None or p.request_id not in live
            if p.session_key == decided.session_key and gone:
                closed.append((approval_id, self._pending.pop(approval_id)))
        return closed

    def expire_due(self) -> list[tuple[str, Pending]]:
        """Drop and return the cards whose ``expiresAt`` has passed."""
        now = self._ports.wall()
        due = [(approval_id, p) for approval_id, p in self._pending.items() if now >= p.expires]
        for approval_id, _p in due:
            del self._pending[approval_id]
        return due

    def card(self, approval_id: str) -> Pending | None:
        return self._pending.get(approval_id)

    @property
    def ttl_s(self) -> float:
        return self._ports.timeout_s

    def live(self, session_key: str) -> bool:
        return any(p.session_key == session_key for p in self._pending.values())

    def count(self, lanes: Iterable[str]) -> int:
        """The number of open cards of *lanes*' chats."""
        chats = {f"{PLATFORM_NAME}:{lane}" for lane in lanes}
        return sum(1 for p in self._pending.values() if p.chat_id in chats)

    def answer(self, device_lanes: Iterable[str], body: ApprovalResponseBody) -> tuple[str, str]:
        """Check one ``approval.response``, answer Hermes when it holds: ``(outcome code, audit line)``."""
        approval_id, choice = body["approvalId"], body["choice"]
        pending = self._pending.get(approval_id)
        outcome = self._outcome(pending, device_lanes, body)
        if pending is not None and outcome not in (FOREIGN, VIA_REFUSED):
            del self._pending[approval_id]
        if pending is not None and outcome in (ACCEPTED, DENIED_UNOFFERED):
            outcome = self._resolve(pending, choice if outcome == ACCEPTED else "deny", outcome)
        shown = approval_id if pending is not None else "-"  # an id we never issued is not echoed
        return outcome, f"glasses approval answer: id={shown} choice={choice} via={body['via']} outcome={outcome}"

    def _resolve(self, pending: Pending, choice: str, outcome: str) -> str:
        """Resolve the card's bound Hermes entry by its ``request_id`` only; never without one (Hermes would take
        the session's oldest entry). *outcome*, ``gone`` when Hermes resolved none, ``port_error`` if it raised."""
        if not pending.request_id:
            return GONE
        try:
            resolved = self._ports.resolve(pending.session_key, choice, pending.request_id)
        except Exception:  # noqa: BLE001 - SEC R2-I2: a fixed outcome and the audit line, never an escape
            return PORT_ERROR
        counted = isinstance(resolved, int) and not isinstance(resolved, bool) and resolved > 0
        return outcome if counted else GONE

    def _outcome(self, pending: Pending | None, device_lanes: Iterable[str], body: ApprovalResponseBody) -> str:
        if pending is None:
            return UNKNOWN
        if body["via"] != PHONE_VIA:
            return VIA_REFUSED
        if pending.chat_id.removeprefix(f"{PLATFORM_NAME}:") not in set(device_lanes):
            return FOREIGN
        if self._ports.wall() >= pending.expires:
            return EXPIRED
        return ACCEPTED if body["choice"] in pending.choices else DENIED_UNOFFERED
