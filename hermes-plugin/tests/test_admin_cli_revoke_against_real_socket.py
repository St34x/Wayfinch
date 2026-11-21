# SPDX-License-Identifier: Apache-2.0
"""``python -m glasses.admin revoke DEVICE_ID`` as docs/admin-cli.md documents it, a real subprocess against the REAL
admin socket and the real cut on the aiohttp test server (no fake admin socket): the signer leg fails (no signer is
running), the plugin leg is still asked, the device's session is closed ``4403`` within 1 s, and the CLI says so and
exits 1 (a leg not confirmed), as the page says.
"""

from __future__ import annotations

import asyncio
import os
import shutil
import sys
import tempfile
import time
from collections.abc import Iterator
from pathlib import Path

import aiohttp
import pytest
from revoke_helpers import connect, rig, served, until_close

from glasses.admin_protocol import SOCKET_NAME
from glasses.admin_socket import AdminSocket

PLUGIN_DIR = Path(__file__).resolve().parents[1]


@pytest.fixture
def short() -> Iterator[Path]:
    root = Path(tempfile.mkdtemp(prefix="qa-cli-"))
    try:
        yield root
    finally:
        shutil.rmtree(root, ignore_errors=True)


def test_the_documented_cli_cuts_a_live_session_through_the_real_admin_socket_and_exits_1_without_a_signer(
    short, tmp_path
):
    r = rig(tmp_path)
    device = r.w.device.device_id
    state = short / "state"
    state.mkdir(mode=0o700)
    os.chmod(state, 0o700)
    config = short / "config.yaml"
    config.write_text(
        "gateway:\n  platforms:\n    glasses:\n      extra:\n"
        f"        state_dir: {state}\n"
        f"        signer:\n          socket: {short}/no-signer.sock\n          user: nobody\n",
        encoding="utf-8",
    )
    env = {"PYTHONPATH": str(PLUGIN_DIR), "PATH": os.environ.get("PATH", ""), "HOME": str(short)}

    async def main() -> tuple[int, str, int | None, float]:
        async with served(r) as port, aiohttp.ClientSession() as session:
            sock = AdminSocket(state, lambda d: r.revoker.revoke_now(d, "admin"), lambda: {"revoked_now": 0})
            await sock.start()
            try:
                ws = await connect(r, port, session)
                started = time.monotonic()
                proc = await asyncio.create_subprocess_exec(
                    sys.executable,
                    "-m",
                    "glasses.admin",
                    "revoke",
                    device,
                    "--config",
                    str(config),
                    "--hermes-home",
                    str(short),
                    env=env,
                    cwd=str(short),
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.STDOUT,
                )
                _types, code = await until_close(ws, limit=8.0)
                elapsed = time.monotonic() - started
                out, _ = await proc.communicate()
                return proc.returncode or 0, out.decode(), code, elapsed
            finally:
                await sock.close()

    status, out, code, elapsed = asyncio.run(asyncio.wait_for(main(), 30))
    assert (
        code == 4403 and elapsed < 6.0
    )  # the bound of the CUT is 1 s (revoke tests); here the CLI start-up counts too
    assert f"plugin: live cut confirmed for {device} (sessions_closed=1)" in out, out
    assert status == 1, (status, out)
    assert not (state / SOCKET_NAME).exists()
