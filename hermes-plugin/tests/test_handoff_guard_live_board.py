# SPDX-License-Identifier: Apache-2.0
"""T1.154 live board states: pruned and deleted ancestors, and a writer holding the board, in the pinned Hermes
(subprocess, venv314; skipped without it). The driver is handoff_live_board_driver.py; the scratch home is the one
of test_handoff_guard_live.py.
"""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

import pytest

from test_config_check_live import hermes_python
from test_handoff_guard_live import build_home, live_env

DRIVER = Path(__file__).with_name("handoff_live_board_driver.py")
REFUSED = {"error": "loop-guard: refused hand-off to beta (glasses tasks are one hop)"}
UNVERIFIED = {"error": "loop-guard: could not verify where this call runs; hand-off refused"}


@pytest.fixture(scope="module")
def observed(tmp_path_factory):
    root = tmp_path_factory.mktemp("handoff-live-board")
    env = live_env(root, build_home(root))
    proc = subprocess.run(
        [str(hermes_python()), str(DRIVER)], cwd=root, env=env, capture_output=True, text=True, timeout=240
    )
    line = next((x for x in proc.stdout.splitlines() if x.startswith("OBSERVED ")), "")
    assert line, proc.stdout[-2000:] + proc.stderr[-3000:]
    return json.loads(line[len("OBSERVED ") :])


def test_a_chain_to_a_glasses_ancestor_is_guarded_while_its_events_exist(observed):
    case = observed["pruned_ancestor"]["before_gc"]
    assert case["result"] == REFUSED and case["tasks"] == 0 and case["status"] == "blocked"


def test_an_ancestor_whose_created_event_gc_pruned_refuses_the_hand_off_as_unverified(observed):
    """Fail closed, as documented: the glasses ancestor is above the pruned one, so the chain cannot be read."""
    case = observed["pruned_ancestor"]
    assert case["pruned"] >= 1
    assert case["after_gc"]["result"] == UNVERIFIED and case["after_gc"]["tasks"] == 0
    assert (
        case["after_gc"]["status"] == "running"
    )  # an unverified refusal is a plain tool error: the task is not blocked


def test_an_ancestor_removed_from_the_board_refuses_the_hand_off_as_unverified(observed):
    case = observed["deleted_ancestor"]["after_delete"]
    assert case["result"] == UNVERIFIED and case["tasks"] == 0


def test_a_writer_holding_the_board_does_not_change_the_verdict(observed):
    """The guard reads the WAL board while a writer holds it; only the block of the task waits for the writer."""
    case = observed["writer_holds_board"]
    assert case["result"] == REFUSED and case["tasks"] == 0 and case["status"] == "blocked"
    assert case["seconds"] < 25


def test_an_unreadable_config_refuses_the_hand_off_instead_of_dropping_the_origin_setting(observed):
    """With the setting lost, a card of the listed creator would fan out: the loader must raise, not fall back."""
    case = observed["broken_config"]
    assert case["good"]["result"] == REFUSED and case["good"]["status"] == "blocked"
    assert case["broken"]["result"] == UNVERIFIED and case["broken"]["tasks"] == 0
