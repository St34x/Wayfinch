# SPDX-License-Identifier: Apache-2.0
"""The start helpers of ``adapter._start_edge``, moved out of ``adapter.py`` to keep it under the size limit: the undo
of a failed start and the ``admin.sock`` start (T1.63a). Imports no Hermes module."""

from __future__ import annotations

import asyncio
import logging
from collections.abc import Callable
from pathlib import Path

from .admin_socket import AdminSocket, AdminSocketError
from .outbox import Outbox
from .registry_signer_file import LastSeen
from .revoke import Revoker

logger = logging.getLogger("glasses.adapter")  # the adapter's own log lines, as before the move


async def _undo_start(
    stops: tuple[Callable[[], None], ...], admin: AdminSocket | None, outbox: Outbox, last_seen: LastSeen
) -> None:
    """A failed ``_start_edge``: end the frame check's poll and the revoker's retries (*stops*), the admin socket,
    close the outbox and last-seen."""
    for stop in stops:
        stop()
    if admin is not None:
        await admin.close()
    await outbox.close()
    await asyncio.to_thread(last_seen.close)


async def _start_admin(state: Path, revoker: Revoker) -> AdminSocket | None:
    """``admin.sock`` for ``glasses-admin revoke`` (T1.63a); a socket that cannot be bound safely is one WARNING by
    type and the plugin runs without it (the CLI then reports the plugin leg unconfirmed; the backstop still cuts)."""
    admin = AdminSocket(state, lambda d: revoker.revoke_now(d, "admin"), lambda: {"revoked_now": revoker.count})
    try:
        await admin.start()
    except (OSError, AdminSocketError) as exc:
        logger.warning("glasses adapter: admin socket not started (%s)", type(exc).__name__)
        return None
    return admin
