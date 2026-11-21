# SPDX-License-Identifier: Apache-2.0
"""T1.154 live: the hand-off guard in the pinned Hermes (subprocess, venv314; skipped without it, like
test_config_check_live.py). Scratch HERMES_HOME under pytest's tmp dir (never .local/hh), real plugin manager, real
Kanban board, ``model_tools.handle_function_call``; no gateway, no network. The driver is handoff_live_driver.py."""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

import pytest
import yaml

from conftest import PLUGIN_ROOT
from test_config_check_live import hermes_python

DRIVER = Path(__file__).with_name("handoff_live_driver.py")
ONE_HOP = "(glasses tasks are one hop)"


def build_home(root: Path) -> Path:
    """Plugin enabled, `kanban.dispatch_profiles: [alpha, beta]`, live profiles alpha, beta and gamma."""
    home = root / "home"
    (home / "plugins").mkdir(parents=True)
    (home / "plugins" / "glasses").symlink_to(PLUGIN_ROOT / "glasses", target_is_directory=True)
    settings = {"handoff_origin_profiles": ["assistant"]}
    plugins = {"enabled": ["glasses"], "entries": {"glasses": {"settings": settings}}}
    config = {"plugins": plugins, "kanban": {"dispatch_profiles": ["alpha", "beta"]}}
    (home / "config.yaml").write_text(yaml.safe_dump(config), encoding="utf-8")
    for name in ("alpha", "beta", "gamma"):  # a config.yaml makes a profile directory a live profile
        (home / "profiles" / name).mkdir(parents=True)
        (home / "profiles" / name / "config.yaml").write_text("{}\n", encoding="utf-8")
    (root / "user").mkdir()
    return home


def live_env(root: Path, home: Path) -> dict:
    """Env of a live driver subprocess. HERMES_MANAGED_DIR is an empty dir: Hermes overlays the managed scope
    (default /etc/hermes/config.yaml) onto the config, so a host file replaces the test home's dispatch_profiles."""
    managed = root / "no-managed"
    managed.mkdir(exist_ok=True)
    return {
        "PATH": "/usr/bin:/bin",
        "HOME": str(root / "user"),
        "HERMES_HOME": str(home),
        "HERMES_MANAGED_DIR": str(managed),
        "TERM": "dumb",
    }


@pytest.fixture(scope="module")
def observed(tmp_path_factory):
    python = hermes_python()
    root = tmp_path_factory.mktemp("handoff-live")
    home = build_home(root)
    env = live_env(root, home)
    proc = subprocess.run([str(python), str(DRIVER)], cwd=root, env=env, capture_output=True, text=True, timeout=240)
    line = next((x for x in proc.stdout.splitlines() if x.startswith("OBSERVED ")), "")
    assert line, proc.stdout[-2000:] + proc.stderr[-3000:]
    assert not (root / "user" / ".hermes").exists()
    return json.loads(line[len("OBSERVED ") :])


def refusals(observed, prefix):
    return {k: v for k, v in observed["refusals"].items() if k.startswith(prefix)}


def test_the_real_plugin_manager_registered_the_hook(observed):
    assert observed["hooks"] == 1


@pytest.mark.parametrize("assignee", ["beta", "assistant", "alpha"])
def test_worker_kanban_create_is_refused_and_creates_no_task(observed, assignee):
    case = observed["refusals"][f"kanban_create:{assignee}"]
    assert case["result"] == {"error": f"loop-guard: refused hand-off to {assignee} {ONE_HOP}"}
    assert case["tasks_created"] == 0


def test_worker_review_and_terminal_hand_offs_are_refused(observed):
    cases = {**refusals(observed, "kanban_request_review:"), **refusals(observed, "terminal:")}
    assert len(cases) == 9  # review; create, assign, reassign, swarm, decompose; substitution, redirection, --bo
    for case in cases.values():
        assert case["result"]["error"].startswith("loop-guard: refused hand-off to ")
        assert case["tasks_created"] == 0


def test_calls_that_hand_nothing_on_pass(observed):
    assert observed["passes"] == {
        "show": None,
        "comment": None,
        "complete": None,
        "block": None,
        "review_without_reviewer": None,
        "terminal_actions": [None] * 5,
        "terminal_other": None,
    }


def test_after_a_refused_tool_the_task_is_blocked_with_one_claimable_event(observed):
    for key, case in refusals(observed, "kanban_").items():
        task = case["task"]
        assert (task["status"], task["kind"]) == ("blocked", "needs_input"), key
        assert task["reason"] == case["result"]["error"] and task["reason"].startswith("loop-guard:"), key
        assert task["events"].count("blocked") == 1, key


def test_a_refused_terminal_command_is_a_plain_error_and_the_task_keeps_running(observed):
    cases = refusals(observed, "terminal:")
    assert len(cases) == 8
    for key, case in cases.items():
        assert case["task"]["status"] == "running" and "blocked" not in case["task"]["events"], key


def test_one_warning_per_refusal_without_title_body_or_command(observed):
    for key, case in observed["refusals"].items():
        lines = [x for x in case["warnings"] if x.startswith("loop-guard:")]
        assert len(lines) == 1 and case["tid"] in lines[0], key
        assert not {"TITLE-TEXT", "BODY-TEXT", "X-SECRET"} & set(lines[0].split()), key
        assert "TITLE-TEXT" not in lines[0] and "X-SECRET" not in lines[0], key


def test_worker_without_a_glasses_subscription_still_fans_out(observed):
    plain = observed["plain_worker"]
    assert plain["result"]["ok"] is True and plain["tasks_created"] == 1


def test_glasses_session_may_hand_off_to_another_profile(observed):
    other = observed["session"]["other"]
    assert other["result"]["ok"] is True and other["result"]["subscribed"] is True and other["tasks"] == 1


def test_glasses_session_own_profile_is_a_plain_tool_error(observed):
    own = observed["session"]["own"]
    assert own["result"]["error"].startswith("loop-guard: kanban_create to your own profile (")
    assert own["tasks"] == 0


def test_glasses_session_profile_outside_the_dispatch_list_is_refused(observed):
    outside = observed["session"]["outside_list"]
    assert "kanban.dispatch_profiles" in outside["result"]["error"] and outside["tasks"] == 0


def test_a_session_of_another_platform_is_not_restricted(observed):
    assert observed["session"]["other_platform"]["ok"] is True


def test_dispatch_profiles_leave_a_card_for_a_third_profile_unspawned(observed):
    assert observed["dispatch"] == {"third": True, "listed": False}
