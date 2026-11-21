# SPDX-License-Identifier: Apache-2.0
"""The approval ``profile`` against the pinned Hermes: the real ``GlassesAdapter.build_source`` (Hermes'
``_profile_name_for_source`` behind it) stamps each lane's source, the real session context is bound with that
source's chat and user id, and ``approval_profile`` (``profile_reader`` over the same runner, ``session_profile`` over
``gateway.session_context``) names the same profile, or none where it must not: a route to a profile the gateway does
not serve (Hermes rejects the source), a served profile that is a reserved word, a served name outside the wire
pattern. No route = the gateway's own profile (Hermes leaves ``source.profile`` empty for it). Skipped (named reason)
without the pinned venv; scratch ``HERMES_HOME``, no gateway, no network."""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

import yaml

from test_config_check_edges import _scratch
from test_config_check_live import hermes_python
from test_inbound_pinned_hermes import DEVICE_ID, SETUP

_PROBE = (
    SETUP
    + f"""
from gateway.session_context import set_session_vars
from glasses import status_wiring
from glasses.approval_profile import profile_reader, session_profile

runner.config.profile_routes = parse_profile_routes([
    {{"name": "w", "platform": "glasses", "profile": "work", "chat_id": "glasses:work"}},
    {{"name": "g", "platform": "glasses", "profile": "gone", "chat_id": "glasses:gone"}},
    {{"name": "s", "platform": "glasses", "profile": "system", "chat_id": "glasses:sys"}},
    {{"name": "n", "platform": "glasses", "profile": "9lives", "chat_id": "glasses:nine"}},
    {{"name": "u", "platform": "glasses", "profile": "work", "chat_id": "glasses:mine", "user_id": {DEVICE_ID!r}}}])
lookup = profile_reader(runner)
out = {{}}
for lane, user in (("assistant", {DEVICE_ID!r}), ("work", {DEVICE_ID!r}), ("gone", {DEVICE_ID!r}),
                   ("sys", {DEVICE_ID!r}), ("nine", {DEVICE_ID!r}), ("mine", {DEVICE_ID!r}), ("mine", "other")):
    chat = "glasses:" + lane
    src = adapter.build_source(chat_id=chat, chat_type="dm", user_id=user)
    stamped = None if src.profile_route_rejected else (src.profile or "")
    set_session_vars(platform="glasses", chat_id=chat, user_id=user, profile=src.profile or "")
    out[lane + "/" + user[:5]] = [stamped, session_profile(status_wiring._hermes_session_env, lookup)]
print(json.dumps(out))
"""
)


def test_pinned_hermes_routes_each_lane_to_the_profile_the_card_names() -> None:
    python = hermes_python()  # skips with a named reason when the venv is missing
    with _scratch() as tmp:
        home, user = Path(tmp) / "home", Path(tmp) / "user"
        for name in ("work", "system", "9lives"):
            (home / "profiles" / name).mkdir(parents=True)
            (home / "profiles" / name / "config.yaml").write_text(yaml.safe_dump({"agent": {}}))
        user.mkdir()
        script = Path(tmp) / "probe.py"
        script.write_text(_PROBE, encoding="utf-8")
        env = {"PATH": "/usr/bin:/bin", "HOME": str(user), "HERMES_HOME": str(home)}
        proc = subprocess.run(
            [str(python), str(script)], cwd=tmp, env=env, capture_output=True, text=True, timeout=240, check=False
        )
    assert proc.returncode == 0, proc.stderr[-3000:]
    assert json.loads(proc.stdout.splitlines()[-1]) == {
        "assistant/01234": ["", "default"],  # no route: Hermes runs the gateway's own profile
        "work/01234": ["work", "work"],
        "gone/01234": [None, ""],  # routed to a profile the gateway does not serve: Hermes rejects the source
        "sys/01234": ["system", ""],  # served, but a reserved word
        "nine/01234": ["9lives", ""],  # served (Hermes' id rule), but outside the wire pattern
        "mine/01234": ["work", "work"],  # a route for this device's user id
        "mine/other": ["", "default"],  # another user: that route does not match
    }
