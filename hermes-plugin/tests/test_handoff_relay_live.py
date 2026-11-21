# SPDX-License-Identifier: Apache-2.0
"""T1.236 QA: the relay board reads against a board written by the pinned Hermes (subprocess, venv314; skipped
without it). The driver is handoff_relay_live_driver.py; the scratch home is the one of test_handoff_guard_live.py."""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

import pytest

from test_config_check_live import hermes_python
from test_handoff_guard_live import build_home, live_env

DRIVER = Path(__file__).with_name("handoff_relay_live_driver.py")


@pytest.fixture(scope="module")
def observed(tmp_path_factory):
    root = tmp_path_factory.mktemp("handoff-relay-live")
    env = live_env(root, build_home(root))
    proc = subprocess.run(
        [str(hermes_python()), str(DRIVER)], cwd=root, env=env, capture_output=True, text=True, timeout=240
    )
    line = next((x for x in proc.stdout.splitlines() if x.startswith("OBSERVED ")), "")
    assert line, proc.stdout[-2000:] + proc.stderr[-3000:]
    return json.loads(line[len("OBSERVED ") :])


def test_the_steps_and_the_tree_of_cards_made_by_the_tool_are_read(observed):
    assert observed["chain"]["w1"]["depth"] == 2 and observed["chain"]["w2"]["depth"] == 3
    assert observed["chain"]["w3"] == {"depth": 4, "request": 4, "minute": 4, "tree": 4}


def test_an_auto_split_piece_is_one_step_below_its_root_and_counted_in_the_tree(observed):
    """front -> w1 -> triage card -> piece: step 4; the tree holds the chain, the triage card and its 3 pieces."""
    assert observed["split"]["piece"]["depth"] == 4
    assert observed["split"]["w3"]["request"] == 4 + 1 + 3 == observed["split"]["piece"]["request"]


def test_a_review_hand_off_counts_in_the_request_and_the_minute(observed):
    assert observed["reviewed"] is True
    assert observed["after_review"]["request"] == observed["split"]["w3"]["request"] + 1
    assert observed["after_review"]["minute"] == observed["split"]["w3"]["minute"] + 1


def test_hermes_writes_integer_stamps_and_the_session_minute_count_reads_the_front_desk_cards(observed):
    assert observed["stamps"] == {"tasks": ["integer"], "events": ["integer"]}
    assert observed["session_minute"] == 1 and "assistant" in observed["created_by"]
