# SPDX-License-Identifier: Apache-2.0
"""Port of the streaming speech-to-text key mint (T1.165): value types only, no I/O.

``MintPort.mint`` turns one ``MintRequest`` into a ``Grant`` (a temporary provider key for one capture) or a
``Refusal`` with a closed reason. The Soniox adapter is ``glasses.stt.soniox_token``; ``glasses.stt.minter`` checks
the device, the ``sessionId``, the daily cap and the session cap before calling a port; ``glasses.voice_session``
handles the ``voice.session`` frame (T1.165b).

A ``Grant`` holds a credential: its ``repr`` and ``str`` never show the key, and nothing in this package logs or
stores it.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Literal, Protocol

# = protocol voice.token refused.reason
RefusalReason = Literal["provider_error", "rate_limited", "not_configured", "cap_reached", "session_used"]


@dataclass(frozen=True)
class MintRequest:
    """One mint: the capture's session id (a ULID the phone made), the key TTL and the stream cap, both in seconds."""

    session_id: str
    ttl_s: int
    session_cap_s: int


@dataclass(frozen=True)
class Grant:
    """A temporary key, its expiry (ISO 8601 as the provider sent it) and the seconds left at parse time."""

    api_key: str = field(repr=False)
    expires_at: str
    expires_in_s: int

    def __str__(self) -> str:
        return repr(self)


@dataclass(frozen=True)
class Refusal:
    reason: RefusalReason


class MintPort(Protocol):
    async def mint(self, request: MintRequest) -> Grant | Refusal: ...
