# SPDX-License-Identifier: Apache-2.0
"""The plugin's admin socket ``$state_dir/admin.sock`` (T1.63a): the server of the ``admin_protocol`` wire format, used
by ``glasses-admin revoke`` after the signer's revoke. Adapter layer, on the gateway loop.

``start()``: the state dir must be a real directory of this euid with no group or other bits (0700), else
``AdminSocketError``; at the socket path a left-over socket of this euid is removed only when a connect to it is
refused (stale); a socket that accepts (another live instance), a symlink, a file, a directory or another owner's
socket is refused and left untouched. The socket is bound by ``asyncio.start_unix_server`` under umask 077 (0600 from
the first moment, no wider window; the umask is process-wide for that moment, which only narrows modes). ``close()``
removes only the inode this instance bound.

Per connection: the peer's ``SO_PEERCRED`` uid must equal the euid, else the connection is closed without a reply;
one request line of at most ``REQUEST_CAP`` bytes (longer, no newline before EOF, or no line within
``CALL_TIMEOUT_S``: closed without a reply); one answer line, then close. ``revoke`` runs the injected revoke (the
``Revoker``'s ``revoke_now``, reason ``admin``) and answers its counts, or ``not_persisted`` when the counts carry
``overlay_failed`` (the session is cut but the deny record was not written; asking again retries the write);
``status`` answers the injected counts; a malformed request is ``bad_request``, another op ``unknown_op``, a failing
call ``internal`` (logged by type only).
"""

from __future__ import annotations

import asyncio
import logging
import os
import socket
import stat
import struct
from collections.abc import Awaitable, Callable
from pathlib import Path

from . import admin_protocol as proto

_LOG = logging.getLogger(__name__)
_CRED = struct.Struct("3i")  # struct ucred: pid, uid, gid


class AdminSocketError(Exception):
    """The admin socket cannot be bound safely (state dir or socket path); the message names no path."""


def _peer_uid(sock: socket.socket) -> int:
    _pid, uid, _gid = _CRED.unpack(sock.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, _CRED.size))
    return int(uid)


def _check_dir(state_dir: Path) -> None:
    st = os.lstat(state_dir)
    if not stat.S_ISDIR(st.st_mode) or st.st_uid != os.geteuid() or st.st_mode & 0o077:
        raise AdminSocketError("admin socket: the state dir must be a 0700 directory of this user")


def _clear_stale(path: Path) -> None:
    try:
        st = os.lstat(path)
    except FileNotFoundError:
        return
    if not stat.S_ISSOCK(st.st_mode) or st.st_uid != os.geteuid():
        raise AdminSocketError("admin socket: something other than our socket is at the socket path; refusing")
    if _answers(path):
        raise AdminSocketError("admin socket: another instance serves the socket path; refusing")
    os.unlink(path)


def _answers(path: Path) -> bool:
    """A socket that accepts a connection is live (another instance); only a refused connect makes it stale."""
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as probe:
        probe.setblocking(False)  # a unix connect never waits: accepted, refused, or EAGAIN (a full backlog: live)
        try:
            probe.connect(str(path))
        except (ConnectionRefusedError, FileNotFoundError):
            return False
        except OSError:
            return True
        return True


class AdminSocket:
    """``admin.sock`` in *state_dir*: ``revoke(deviceId) -> counts`` and ``status() -> counts`` (see the module)."""

    def __init__(
        self,
        state_dir: Path,
        revoke: Callable[[str], Awaitable[dict[str, int]]],
        status: Callable[[], dict[str, int]],
    ) -> None:
        self._path = state_dir / proto.SOCKET_NAME
        self._revoke, self._status = revoke, status
        self._server: asyncio.AbstractServer | None = None
        self._ino = -1  # the inode this instance bound: close() removes that file only

    async def start(self) -> None:
        """Bind and serve (see the module); ``AdminSocketError`` when it cannot be done safely."""
        _check_dir(self._path.parent)
        _clear_stale(self._path)
        old = os.umask(0o077)
        try:
            self._server = await asyncio.start_unix_server(self._client, path=str(self._path), limit=proto.REQUEST_CAP)
            self._ino = os.lstat(self._path).st_ino
            os.chmod(self._path, 0o600)  # bound 0700 (umask 077, no wider window); a socket needs no x bit
        except OSError:
            await self.close()  # never left serving after a failed start
            raise
        finally:
            os.umask(old)

    async def close(self) -> None:
        """Stop serving and remove our socket file (the inode this instance bound, never another instance's).
        Never raises."""
        server, self._server = self._server, None
        if server is None:
            return
        server.close()
        try:
            st = os.lstat(self._path)
            if stat.S_ISSOCK(st.st_mode) and st.st_ino == self._ino:
                os.unlink(self._path)
        except FileNotFoundError:
            return
        except OSError as exc:
            _LOG.warning("glasses admin socket: removing the socket failed (%s)", type(exc).__name__)

    async def _client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        try:
            if _peer_uid(writer.get_extra_info("socket")) != os.geteuid():
                _LOG.warning("glasses admin socket: a peer of another uid was refused")
                return
            line = await asyncio.wait_for(reader.readline(), proto.CALL_TIMEOUT_S)
            answer = await self._answer(line) if line.endswith(b"\n") and len(line) <= proto.REQUEST_CAP else None
            if answer is not None:
                writer.write(answer)
                await writer.drain()
        except (ValueError, TimeoutError, OSError) as exc:  # over the cap, too slow, gone: closed without a reply
            _LOG.debug("glasses admin socket: request closed without a reply (%s)", type(exc).__name__)
        finally:
            writer.close()

    async def _answer(self, line: bytes) -> bytes:
        try:
            op, device_id = proto.decode_request(line)
        except proto.AdminRefusal as exc:
            return proto.error_answer(exc.code)
        except proto.AdminError:
            return proto.error_answer("bad_request")
        try:
            if device_id is None:
                return proto.status_answer(self._status())
            counts = await self._revoke(device_id)
            if counts.get(proto.OVERLAY_FAILED):  # cut, but not persisted: the caller must not read it as done
                return proto.error_answer("not_persisted")
            return proto.revoke_answer(device_id, counts)
        except Exception as exc:  # noqa: BLE001 - the caller learns "internal"; the type only is logged
            _LOG.warning("glasses admin socket: %s failed (%s)", op, type(exc).__name__)
            return proto.error_answer("internal")
