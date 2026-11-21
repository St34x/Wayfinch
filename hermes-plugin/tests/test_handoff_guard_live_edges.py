# SPDX-License-Identifier: Apache-2.0
"""T1.154 live edges: the hand-off guard in the pinned Hermes after a refusal, on other lanes and boards, with a
dropped subscription and without Hermes' private allow-list function (subprocess, venv314; skipped without it).
The driver is handoff_live_edge_driver.py; the scratch home is the one of test_handoff_guard_live.py."""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

import pytest

from test_config_check_live import hermes_python
from test_handoff_guard_live import build_home, live_env

DRIVER = Path(__file__).with_name("handoff_live_edge_driver.py")
REFUSED = "loop-guard: refused hand-off to beta (glasses tasks are one hop)"


@pytest.fixture(scope="module")
def observed(tmp_path_factory):
    python = hermes_python()
    root = tmp_path_factory.mktemp("handoff-live-edges")
    home = build_home(root)
    env = live_env(root, home)
    proc = subprocess.run([str(python), str(DRIVER)], cwd=root, env=env, capture_output=True, text=True, timeout=240)
    line = next((x for x in proc.stdout.splitlines() if x.startswith("OBSERVED ")), "")
    assert line, proc.stdout[-2000:] + proc.stderr[-3000:]
    return json.loads(line[len("OBSERVED ") :])


def test_a_second_hand_off_after_the_block_is_refused_and_blocks_nothing_twice(observed):
    case = observed["after_a_refusal"]
    assert case["first"] == case["again"] == {"error": REFUSED}
    assert case["terminal"] == {
        "error": "loop-guard: refused hand-off to hermes kanban assign (glasses tasks are one hop)"
    }
    assert case["status"] == {"status": "blocked", "kind": "needs_input"}
    assert case["blocked_events"] == 1


def test_the_blocked_worker_cannot_complete_its_task_after_the_refusal(observed):
    assert "error" in observed["after_a_refusal"]["complete"]
    assert observed["after_a_refusal"]["status"]["status"] == "blocked"


def test_repeated_refusals_log_that_the_block_was_already_done(observed):
    lines = observed["after_a_refusal"]["stop_warnings"]
    assert len(lines) == 1 and "kanban_block refused" in lines[0]  # the second tool attempt; a terminal stops nothing


def test_a_worker_of_another_glasses_lane_is_guarded(observed):
    assert observed["lanes"]["lane_doc"]["result"] == {"error": REFUSED}
    assert observed["lanes"]["lane_doc"]["tasks"] == 0


def test_a_worker_subscribed_from_another_platform_still_fans_out(observed):
    assert observed["lanes"]["telegram"]["result"]["ok"] is True and observed["lanes"]["telegram"]["tasks"] == 1


def test_a_worker_on_a_pinned_side_board_is_guarded_on_that_board(observed):
    case = observed["other_board"]
    assert case["result"] == {"error": REFUSED} and case["tasks"] == 0
    assert case["status"] == {"status": "blocked", "kind": "needs_input"}


def test_without_the_private_function_the_list_rule_is_off_with_a_warning_and_the_own_profile_rule_stays(observed):
    gone = observed["attribute_gone"]
    assert gone["glasses"]["result"]["ok"] is True
    assert gone["glasses"]["warnings"] == [
        "loop-guard: Hermes has no dispatch-profile reader; the dispatch_profiles rule is off"
    ]
    assert gone["glasses_own"]["result"]["error"].startswith("loop-guard: kanban_create to your own profile (")


def test_without_the_private_function_other_tools_still_run(observed):
    assert observed["attribute_gone"]["unrelated_tool"] is None


def test_without_the_private_function_a_session_of_another_platform_is_not_refused(observed):
    assert observed["attribute_gone"]["telegram"]["result"].get("ok") is True
    assert observed["attribute_gone"]["telegram"]["warnings"] == []


def test_a_worker_whose_glasses_subscription_was_dropped_is_still_guarded(observed):
    assert observed["dropped_subscription"]["tasks"] == 0
    assert "error" in observed["dropped_subscription"]["result"]


def test_a_worker_whose_task_is_not_on_the_board_is_refused(observed):
    assert observed["unknown_task"]["result"] == {
        "error": "loop-guard: could not verify where this call runs; hand-off refused"
    }
