# SPDX-License-Identifier: Apache-2.0
"""The glasses answer against the pinned Hermes queue (T1.354b fix round, SEC B1): two real
``_await_gateway_decision`` waits in one session, an MCP elicitation consent first (surface ``mcp-elicitation``,
no card) and a gateway ``ls -la`` second. The card built from the real ``pre_approval_request`` payload is answered
``once`` through ``Desk`` wired to the real ``list_gateway_approvals`` / ``resolve_gateway_approval(request_id=...)``
(``status_wiring``'s ports): ``ls -la`` is approved, the consent stays pending. The control then calls
``resolve_gateway_approval`` without ``request_id`` (the old call) and shows it takes the consent, so the check is not
vacuous. Skipped (named reason) without the pinned venv; scratch ``HERMES_HOME``, no gateway, no network.
"""

from __future__ import annotations

import json
import os
import subprocess
from pathlib import Path

from conftest import PLUGIN_ROOT
from test_config_check_live import hermes_python

PROBE = f"""\
import json, sys, threading, time
sys.path.insert(0, {str(PLUGIN_ROOT)!r})
from tools import approval, approval_context
from tools.approval_gateway_wait import _await_gateway_decision
from glasses import status_wiring
from glasses.approval_request import Desk, DeskPorts, ask_of

KEY = "agent:main:glasses:dm:glasses:assistant"
hooks, results = [], {{}}
approval_context._fire_approval_hook = lambda name, **kw: hooks.append((name, kw))

def wait(name, data, surface):
    results[name] = _await_gateway_decision(KEY, lambda _d: None, data, surface=surface)

def pre_hooks(n):
    end = time.monotonic() + 30
    while len([h for h in hooks if h[0] == "pre_approval_request"]) < n:
        if time.monotonic() > end:
            raise SystemExit("no pre_approval_request hook")
        time.sleep(0.01)
    return [kw for name, kw in hooks if name == "pre_approval_request"]

consent = {{"command": "Allow the server to delete the repo?", "description": "d", "pattern_key": "mcp_elicitation",
            "pattern_keys": ["mcp_elicitation"]}}
listing = {{"command": "ls -la", "description": "d", "pattern_key": "listing", "pattern_keys": ["listing"]}}
threads = [threading.Thread(target=wait, args=("consent", consent, "mcp-elicitation"), daemon=True)]
threads[0].start()
pre_hooks(1)
threads.append(threading.Thread(target=wait, args=("listing", listing, "gateway"), daemon=True))
threads[1].start()
payload = pre_hooks(2)[1]
ids = iter(range(100))
new_id = lambda: f"appr-{{next(ids)}}"
desk = Desk(DeskPorts(time.time, new_id, status_wiring._hermes_pending, status_wiring._hermes_resolve))
body = desk.ask("glasses:assistant", ask_of(payload))
outcome, _line = desk.answer(("assistant",), {{"approvalId": body["approvalId"], "choice": "once", "via": "phone"}})
threads[1].join(5)
after = [entry["command"] for entry in approval.list_gateway_approvals(KEY)]
fifo = approval.resolve_gateway_approval(KEY, "deny")  # control: the old call without request_id
threads[0].join(5)
approval.resolve_gateway_approval(KEY, "deny", resolve_all=True)  # a planted mutant must not leave a waiter behind
for thread in threads:
    thread.join(5)
print(json.dumps({{"surface": payload["surface"], "summary": body["summary"], "outcome": outcome,
                  "listing": results.get("listing", {{}}).get("choice"), "pending_after": after, "fifo": fifo,
                  "consent": results.get("consent", {{}}).get("choice")}}))
"""


def test_pinned_queue_answer_resolves_the_carded_entry_not_the_mcp_consent_at_the_head(tmp_path: Path) -> None:
    python = hermes_python()
    env = {**os.environ, "HERMES_HOME": str(tmp_path)}
    env.pop("HERMES_SESSION_PLATFORM", None)
    env.pop("HERMES_SESSION_CHAT_ID", None)
    done = subprocess.run([str(python), "-c", PROBE], capture_output=True, text=True, env=env, timeout=120, check=False)
    assert done.returncode == 0, done.stderr[-2000:]
    out = json.loads(done.stdout.strip().splitlines()[-1])
    assert out == {
        "surface": "gateway",
        "summary": "ls -la",
        "outcome": "accepted",
        "listing": "once",
        "pending_after": ["Allow the server to delete the repo?"],
        "fifo": 1,
        "consent": "deny",
    }
