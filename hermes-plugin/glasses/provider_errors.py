# SPDX-License-Identifier: Apache-2.0
"""Typed provider error codes (T1.351b; protocol/README.md, *Error codes used so far*).

Pure core: no I/O, no Hermes import; the frame id, the timestamp and the schema come from the caller.

* ``code_for(failure)`` maps a provider failure to one code of the closed list ``PROVIDER_ERROR_CODES`` (the schema's
  ``$defs/providerErrorCode``): first by its Hermes failure reason (``REASON_CODES``), then by its HTTP status
  (429, 402, 5xx), else ``provider_error``. Unknown or missing input never raises and never invents a code.
* ``provider_error_frame`` / ``encode_provider_error`` build the connection-scoped ``error`` frame: no ``seq`` (the
  codec refuses one on these codes), no ``corr``, and the fixed ``message`` of its code (``MESSAGES``). The
  provider's own text (``ProviderFailure.text``) is for the plugin's logs only and never enters a frame; a code
  outside the closed list is refused (``EncodeRefused("error_code")``) before anything is encoded.

Reason source: the values of ``agent.error_classifier.FailoverReason`` in the pinned Hermes clone, which Hermes
stamps on a failed turn result as ``failure_reason``. A platform adapter is told only ``ProcessingOutcome.FAILURE``,
so ``glasses.status_wiring`` (T1.351c) reads ``reason`` and ``status_code`` of the ``api_request_error`` hook and
builds a ``ProviderFailure`` without ``text``.
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass, field
from types import MappingProxyType
from typing import Final

from .envelope import FrameSchema
from .envelope_encode import EncodeRefused, encode
from .envelope_rules import PROVIDER_ERROR_CODES
from .generated.protocol_types import ErrorFrame, ProviderErrorCode

GENERIC: Final[ProviderErrorCode] = "provider_error"

# Fixed per code; the device shows its own word for the code and never this text (logs only).
MESSAGES: Final[Mapping[str, str]] = MappingProxyType({
    "rate_limited": "provider rate limit reached",
    "out_of_credits": "provider credits exhausted",
    "provider_down": "provider unavailable",
    "provider_error": "provider request failed",
})

# FailoverReason values (pinned clone, agent/error_classifier.py) -> code; any other reason goes on to the status.
REASON_CODES: Final[Mapping[str, ProviderErrorCode]] = MappingProxyType({
    "rate_limit": "rate_limited",  # 429 or quota-based throttling
    "upstream_rate_limit": "rate_limited",  # an aggregator's upstream model 429
    "billing": "out_of_credits",  # 402 or confirmed credit exhaustion
    "overloaded": "provider_down",  # 503/529
    "server_error": "provider_down",  # 500/502
    "timeout": "provider_down",  # connection/read timeout: the provider did not answer
})

STATUS_CODES: Final[Mapping[int, ProviderErrorCode]] = MappingProxyType({429: "rate_limited", 402: "out_of_credits"})


@dataclass(frozen=True)
class ProviderFailure:
    """One provider failure as Hermes reports it; ``text`` is the provider's message, for logs only."""

    reason: str | None = None
    status: int | None = None
    text: str = field(default="", repr=False)


def code_for(failure: ProviderFailure) -> ProviderErrorCode:
    """The typed code of ``failure``: its reason, else its HTTP status class, else ``provider_error``."""
    if isinstance(failure.reason, str) and failure.reason in REASON_CODES:
        return REASON_CODES[failure.reason]
    status = failure.status
    if not isinstance(status, int) or isinstance(status, bool):
        return GENERIC
    if status in STATUS_CODES:
        return STATUS_CODES[status]
    return "provider_down" if 500 <= status <= 599 else GENERIC


def provider_error_frame(code: str, header: tuple[str, str]) -> ErrorFrame:
    """The ``error`` frame of ``code``; ``header`` = ``(frame id, ts)``. Refuses a code outside the closed list."""
    if code not in PROVIDER_ERROR_CODES or code not in MESSAGES:
        raise EncodeRefused("error_code")
    frame_id, ts = header
    return {"v": 1, "id": frame_id, "type": "error", "ts": ts, "body": {"code": code, "message": MESSAGES[code]}}


def encode_provider_error(failure: ProviderFailure, header: tuple[str, str], schema: FrameSchema) -> str:
    """The encoded ``error`` frame for ``failure`` (its typed code and fixed message; never its text)."""
    return encode(provider_error_frame(code_for(failure), header), schema)
