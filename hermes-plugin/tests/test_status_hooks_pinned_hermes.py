# SPDX-License-Identifier: Apache-2.0
"""The status hook against the pinned Hermes: the real ``hermes_cli.plugins.invoke_hook("pre_tool_call")`` run in an
executor thread under ``copy_context()`` of a context whose session variables the pinned ``gateway.session_context``
set for ``glasses:assistant`` offers ``tool`` for that chat; under another platform's context it offers nothing.
Skipped (named reason) without the pinned venv; a scratch ``HERMES_HOME`` with no plugins, no gateway, no network.
"""

from __future__ import annotations

import json
import os
import subprocess
from pathlib import Path

from conftest import PLUGIN_ROOT
from test_config_check_live import hermes_python

PROBE = f"""\
import asyncio, contextvars, json, sys
from types import SimpleNamespace
sys.path.insert(0, {str(PLUGIN_ROOT)!r})
from hermes_cli import plugins
from gateway.session_context import clear_session_vars, set_session_vars
from glasses import status_wiring

offers = []
loop = SimpleNamespace(call_soon_threadsafe=lambda fn, *a: fn(*a))
hub = SimpleNamespace(
    loop=loop, deps=SimpleNamespace(cfg=SimpleNamespace(lanes=("assistant",))), offer=lambda c, s: offers.append([c, s])
)
status_wiring.bind(hub)
manager = plugins._delivery_manager()
manager._hooks.setdefault("pre_tool_call", []).append(status_wiring.CALLBACKS["pre_tool_call"])

async def turn(platform):
    tokens = set_session_vars(platform=platform, chat_id="glasses:assistant")
    try:
        ctx = contextvars.copy_context()
        call = lambda: plugins.invoke_hook("pre_tool_call", tool_name="terminal", args={{}}, task_id="t")
        return await asyncio.get_running_loop().run_in_executor(None, ctx.run, call)
    finally:
        clear_session_vars(tokens)

results = {{p: asyncio.run(turn(p)) for p in ("glasses", "telegram")}}
print(json.dumps({{"offers": offers, "results": {{k: repr(v) for k, v in results.items()}}}}))
"""


def test_pinned_dispatch_offers_tool_for_the_glasses_session_only(tmp_path: Path) -> None:
    python = hermes_python()
    env = {**os.environ, "HERMES_HOME": str(tmp_path)}
    env.pop("HERMES_SESSION_PLATFORM", None)
    env.pop("HERMES_SESSION_CHAT_ID", None)
    done = subprocess.run([str(python), "-c", PROBE], capture_output=True, text=True, env=env, timeout=120, check=False)
    assert done.returncode == 0, done.stderr[-2000:]
    out = json.loads(done.stdout.strip().splitlines()[-1])
    assert out["offers"] == [["glasses:assistant", "tool"]]
    assert out["results"] == {"glasses": "[]", "telegram": "[]"}
