# SPDX-License-Identifier: Apache-2.0
"""``GlassesAdapter.connect()`` / ``disconnect()`` and the admin socket (T1.63a wiring, the part the Developer's
tests leave to the unit level): ``connect()`` binds ``$state_dir/admin.sock`` 0600 (own user only), the socket answers
``status`` and a ``revoke`` of an id the plugin does not hold (zero counts, ``reason=admin`` in the one audit line, no
overlay file), and ``disconnect()`` removes the socket and nothing answers any more.
"""

from __future__ import annotations

import asyncio
import os
import socket
import stat
from pathlib import Path

import pytest
from edge_helpers import other_user, short_dir

from glasses import edge_auth
from glasses.admin_protocol import SOCKET_NAME, revoke_request
from glasses.registry_signer_file import OVERLAY_NAME

from test_adapter import adapter_module, new_adapter  # noqa: F401 - the fixture is used by name

UNKNOWN = "0123456789abcdef"


def _extra(sock: Path, state: Path, tmp_path: Path) -> dict[str, object]:
    user = other_user().pw_name
    signer = {"user": user, "public_dir": str(tmp_path / "pub"), "socket": "/run/device-signer/signer.sock"}
    return {"edge": {"socket": str(sock), "user": user}, "signer": signer, "state_dir": str(state)}


def _talk(path: Path, data: bytes) -> bytes:
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as client:
        client.settimeout(5)
        client.connect(str(path))
        client.sendall(data)
        client.shutdown(socket.SHUT_WR)
        out = b""
        while chunk := client.recv(65536):
            out += chunk
        return out


def test_connect_binds_admin_sock_0600_answers_and_disconnect_removes_it(adapter_module, tmp_path, monkeypatch, caplog):  # noqa: F811 - fixture by name
    monkeypatch.setattr(edge_auth, "peer_uid", lambda _transport: other_user().pw_uid)
    with short_dir() as d:
        state = d / "st"
        admin_path = state / SOCKET_NAME
        adapter = new_adapter(adapter_module, _extra(d / "edge.sock", state, tmp_path))

        async def run() -> tuple[int, bytes, bytes, bool]:
            assert await adapter.connect() is True
            mode = stat.S_IMODE(os.lstat(admin_path).st_mode)
            status = await asyncio.to_thread(_talk, admin_path, b'{"op":"status","v":1}\n')
            with caplog.at_level("INFO", logger="glasses.revoke"):
                revoked = await asyncio.to_thread(_talk, admin_path, revoke_request(UNKNOWN))
            await adapter.disconnect()
            try:
                await asyncio.to_thread(_talk, admin_path, b'{"op":"status","v":1}\n')
                answered = True
            except OSError:
                answered = False
            return mode, status, revoked, answered

        mode, status, revoked, answered = asyncio.run(run())
    assert mode == 0o600
    assert status == b'{"v":1,"ok":true,"counts":{"revoked_now":0}}\n'
    # no devices.json in this rig: whether the plugin holds the id is unknown, so the deny record is not written and
    # the answer says so (never a plain ok)
    assert revoked == b'{"v":1,"ok":false,"error":"not_persisted"}\n'
    audits = [r.getMessage() for r in caplog.records if "glasses revoke: deviceId=" in r.getMessage()]
    # the attachments hook (files_purged, registered at connect, ATT-4) counts first, then the cut's own counts
    counts = "files_purged=0 sessions_closed=0 overlay_failed=1"
    assert audits == [f"glasses revoke: deviceId={UNKNOWN} reason=admin {counts}"]
    assert not admin_path.exists() and answered is False
    assert not (state / OVERLAY_NAME).exists()  # nothing persistent while the registry cannot be read
    assert adapter.fatal_errors == []


@pytest.mark.parametrize("bad_mode", [0o755, 0o750])
def test_loose_state_dir_no_admin_socket_one_warning(adapter_module, tmp_path, monkeypatch, caplog, bad_mode):  # noqa: F811 - fixture by name
    monkeypatch.setattr(edge_auth, "peer_uid", lambda _transport: other_user().pw_uid)
    with short_dir() as d:
        state = d / "st"
        state.mkdir()
        os.chmod(state, bad_mode)
        adapter = new_adapter(adapter_module, _extra(d / "edge.sock", state, tmp_path))

        async def run() -> bool:
            with caplog.at_level("WARNING"):
                ok = await adapter.connect()
            await adapter.disconnect()
            return ok

        connected = asyncio.run(run())
        assert not (state / SOCKET_NAME).exists()
    warnings = [r.getMessage() for r in caplog.records if "admin socket not started" in r.getMessage()]
    assert warnings == ["glasses adapter: admin socket not started (AdminSocketError)"], (connected, warnings)
