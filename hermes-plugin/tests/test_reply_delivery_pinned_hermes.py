# SPDX-License-Identifier: Apache-2.0
"""Contract of the reply-channel delivery against the pinned Hermes (``bf0203a794``): every private Hermes name
``glasses.reply_delivery`` uses is pinned at its file:line in the reference tree ``.local/hermes-agent-bf0203a``, and,
in the Hermes venv (``.local/venv314``), the real ``GatewayRunner`` lookups keep their meaning: the live runner comes
from ``gateway.run._gateway_runner_ref``, a secondary profile without an adapter gets ``None`` (never the default bot),
a lane profile with its own bot and home channel is sent to there, any other profile falls back to the default's pair.
Skipped (named reason) without the reference tree or the venv; no gateway, no network."""

from __future__ import annotations

import re
import subprocess
from pathlib import Path

import pytest

from conftest import PLUGIN_ROOT
from test_inbound_pinned_hermes import _run

_pins = [
    # (file in the reference tree, line, the pinned line as a regex)
    ("gateway/run.py", 3078, r"_gateway_runner_ref: _weakref\.ref = lambda: None"),
    ("gateway/run.py", 3472, r"\s+_gateway_runner_ref = _weakref\.ref\(self\)"),
    (
        "gateway/authz_mixin.py",
        205,
        r"\s+def _authorization_adapter\(self, platform: Optional\[Platform\], profile: Optional\[str\] = None\):",
    ),
    ("gateway/authz_mixin.py", 211, r"\s+return self\._adapters_for_profile\(profile\)\.get\(platform\)"),
    ("gateway/run.py", 3470, r"\s+self\._profile_configs: dict\[str, Any\] = \{\}"),
    ("gateway/run_adapters.py", 1263, r"\s+configs\[profile_name\] = profile_cfg"),
    ("gateway/run.py", 492, r'\s+merged\["_interim_send"\] = True'),
    ("gateway/config.py", 690, r"\s+def get_home_channel\(self, platform: Platform\) -> Optional\[HomeChannel\]:"),
    ("gateway/config.py", 344, r"\s+chat_id: str"),
    ("gateway/config.py", 346, r"\s+thread_id: Optional\[str\] = None"),
]


def _reference_tree() -> Path:
    common = subprocess.run(
        ["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
        cwd=PLUGIN_ROOT,
        capture_output=True,
        text=True,
        check=False,
    ).stdout.strip()
    tree = Path(common).parent / ".local" / "hermes-agent-bf0203a" if common else Path()
    if not (tree / "gateway" / "run.py").is_file():
        pytest.skip("reference tree .local/hermes-agent-bf0203a not found; the fakes of test_reply_delivery.py stay")
    return tree


@pytest.mark.parametrize(("path", "line", "pattern"), _pins)
def test_each_private_name_is_pinned_in_the_reference_tree(path, line, pattern):
    lines = (_reference_tree() / path).read_text(encoding="utf-8").splitlines()
    assert re.fullmatch(pattern, lines[line - 1]), f"{path}:{line} is now {lines[line - 1]!r}"


_meaning = f"""\
import asyncio, json, sys, weakref
sys.path.insert(0, {str(PLUGIN_ROOT)!r})
import gateway.run
from gateway.config import GatewayConfig, HomeChannel, Platform, PlatformConfig
from gateway.run import GatewayRunner
from glasses import reply_delivery

tg = Platform("telegram")

class _Spy:
    def __init__(self):
        self.calls = []
    async def _send(self, chat_id, content, reply_to=None, metadata=None):
        self.calls.append([chat_id, content, reply_to, metadata])
        return type("R", (), {{"success": True}})()
    send = _send

def _config(chat, thread=None):
    cfg = GatewayConfig(multiplex_profiles=True)
    cfg.platforms = {{tg: PlatformConfig(enabled=True, home_channel=HomeChannel(tg, chat, "home", thread_id=thread))}}
    return cfg

default, alpha = _Spy(), _Spy()
runner = object.__new__(GatewayRunner)
runner.config = _config("default-home")
runner.adapters = {{tg: default}}
runner._profile_adapters = {{"alpha": {{tg: alpha}}, "worker": {{}}}}
runner._profile_configs = {{"alpha": _config("alpha-home", "5"), "worker": _config("worker-home")}}
runner._primary_profile_name = "default"
gateway.run._gateway_runner_ref = weakref.ref(runner)

def _pair(profile):
    adapter, home, used = reply_delivery.destination(runner, tg, profile)
    return [adapter is alpha, adapter is default, home.chat_id, used]

used = asyncio.run(reply_delivery.forward(reply_delivery.Lookups(), "telegram", "alpha", "whole text"))
print(json.dumps({{
    "live": reply_delivery.live_runner() is runner,
    "worker": runner._authorization_adapter(tg, "worker") is None,
    "ghost": runner._authorization_adapter(tg, "ghost") is None,
    "default": runner._authorization_adapter(tg, None) is default,
    "pairs": [_pair("alpha"), _pair("worker"), _pair("ghost"), _pair(None)],
    "forward": [used, alpha.calls, default.calls],
}}))
"""


def test_pinned_hermes_lookups_keep_their_meaning_for_the_delivery():
    result = _run(_meaning)
    assert result["live"] and result["worker"] and result["ghost"] and result["default"], result
    assert result["pairs"] == [
        [True, False, "alpha-home", "alpha"],
        [False, True, "default-home", None],
        [False, True, "default-home", None],
        [False, True, "default-home", None],
    ]
    assert result["forward"] == ["alpha", [["alpha-home", "whole text", None, {"thread_id": "5"}]], []]
