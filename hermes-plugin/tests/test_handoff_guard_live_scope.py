# SPDX-License-Identifier: Apache-2.0
"""T1.154 live scope: the scope a worker cannot switch, the command-line path and the routed session home, in the
pinned Hermes (subprocess, venv314; skipped without it). The driver is handoff_live_scope_driver.py; the scratch home
is the one of test_handoff_guard_live.py (``handoff_origin_profiles: [assistant]``).
"""

from __future__ import annotations

import json
import subprocess
from pathlib import Path

import pytest
import yaml

from conftest import PLUGIN_ROOT
from test_config_check_live import hermes_python
from test_handoff_guard_live import build_home, live_env

DRIVER = Path(__file__).with_name("handoff_live_scope_driver.py")
REFUSED = "loop-guard: refused hand-off to beta (glasses tasks are one hop)"


def run_driver(root: Path, home: Path, mode: str) -> dict:
    env = live_env(root, home)
    proc = subprocess.run(
        [str(hermes_python()), str(DRIVER), mode], cwd=root, env=env, capture_output=True, text=True, timeout=240
    )
    line = next((x for x in proc.stdout.splitlines() if x.startswith("OBSERVED ")), "")
    assert line, proc.stdout[-2000:] + proc.stderr[-3000:]
    return json.loads(line[len("OBSERVED ") :])


@pytest.fixture(scope="module")
def observed(tmp_path_factory):
    root = tmp_path_factory.mktemp("handoff-live-scope")
    return run_driver(root, build_home(root), "worker")


@pytest.fixture(scope="module")
def routed(tmp_path_factory):
    """A routed front-desk profile home: the plugin is enabled there and no ``kanban.dispatch_profiles`` is set."""
    root = tmp_path_factory.mktemp("handoff-live-routed")
    home = build_home(root) / "profiles" / "assistant"
    (home / "plugins").mkdir(parents=True)
    (home / "plugins" / "glasses").symlink_to(PLUGIN_ROOT / "glasses", target_is_directory=True)
    (home / "config.yaml").write_text(yaml.safe_dump({"plugins": {"enabled": ["glasses"]}}), encoding="utf-8")
    return run_driver(root, home, "profile")["routed_session"]


# --------------------------------------------------------------------------------------------
# 9: the scope a worker cannot switch
# --------------------------------------------------------------------------------------------


def test_a_worker_that_removed_its_glasses_subscription_with_the_real_command_is_still_guarded(observed):
    case = observed["listed_creator"]
    assert case["unsubscribe"]["rc"] == 0 and case["subscriptions"] == 0  # the real command did drop the row
    assert case["result"] == {"error": REFUSED} and case["tasks"] == 0
    assert case["status"] == "blocked"


def test_a_card_made_by_the_tool_of_a_guarded_worker_has_a_guarded_worker(observed):
    case = observed["chain"]
    assert case["made"] is True and case["event"]["creator_task_id"] == case["parent"]
    assert case["result"] == {"error": REFUSED} and case["tasks"] == 0 and case["status"] == "blocked"


@pytest.mark.xfail(
    strict=True,
    reason="known gap: a lane card (no listed creator, no chain) loses its guard with its subscription, however it "
    "is dropped (a script, a command the text match does not read, Hermes' own purge, a failed auto-subscribe)",
)
def test_a_lane_card_whose_worker_removed_the_subscription_is_still_guarded(observed):
    assert observed["lane_card"]["tasks"] == 0


# --------------------------------------------------------------------------------------------
# 18: the command-line path leaves no creator chain
# --------------------------------------------------------------------------------------------


def test_the_terminal_env_of_a_worker_carries_the_fence_marker_and_no_task_id(observed):
    assert observed["command_line"]["marker"] is True and observed["command_line"]["task_in_env"] is False


def test_cli_create_from_a_worker_terminal_is_refused_by_hermes_or_records_no_creator_chain(observed):
    fenced = observed["command_line"]["fenced"]
    assert (fenced["rc"] != 0 and fenced["tasks"] == 0) or fenced["event"]["creator_task_id"] is None


def test_cli_created_card_has_no_creator_chain(observed):
    """Known gap, pinned: with the marker unset the card is created, with no chain and the creator as passed."""
    card = observed["command_line"]["marker_unset"]
    assert card["rc"] == 0 and card["tasks"] == 1, card["out"]
    assert card["event"] == {"creator_task_id": None, "created_by": "forged-profile"}


# --------------------------------------------------------------------------------------------
# 19a: the chain of a tool call; 15: the routed session home
# --------------------------------------------------------------------------------------------


def test_a_tool_call_of_a_worker_records_its_task_as_creator_and_its_profile_as_author(observed):
    case = observed["worker_tool_call"]
    assert case["result"]["ok"] is True
    assert case["event"] == {"creator_task_id": case["tid"], "created_by": case["profile"]}


def test_in_a_routed_home_without_dispatch_profiles_the_list_rule_is_inert_and_the_own_profile_rule_works(routed):
    assert routed["profile"] == "assistant"
    assert routed["other"]["result"]["ok"] is True and routed["other"]["tasks"] == 1
    assert routed["unlisted"]["result"]["ok"] is True  # no list, no rule
    assert routed["own"]["result"]["error"].startswith("loop-guard: kanban_create to your own profile (assistant)")
    assert routed["own"]["tasks"] == 0


def test_a_front_desk_session_stores_its_profile_as_creator(routed):
    assert routed["created_by"] == "assistant"


# --------------------------------------------------------------------------------------------
# the in-home guard is not a barrier against the worker's own user (strict known gaps)
# --------------------------------------------------------------------------------------------

IN_HOME_GUARD_GAP = (
    "known gap: the in-home plugin guard can be removed or replaced by the worker's user; planned control: a "
    "root-owned hook outside the Hermes home"
)


@pytest.fixture
def config_replaced(tmp_path):
    """The front-desk card's worker drops its subscription after ``config.yaml`` was moved and a new one written."""
    return run_driver(tmp_path, build_home(tmp_path), "listed_replaced_config")["listed_creator"]


@pytest.fixture
def plugins_moved(tmp_path):
    """The same card in a Hermes that started after ``plugins/`` was renamed: no hook is registered."""
    home = build_home(tmp_path)
    (home / "plugins").rename(home / "plugins-moved")
    return run_driver(tmp_path, home, "listed")["listed_creator"]


def test_the_replaced_config_has_no_origin_setting_while_the_hook_is_still_loaded(config_replaced):
    case = config_replaced
    assert case["hooks"] == 1 and case["origin_setting"] is None
    assert case["unsubscribe"]["rc"] == 0 and case["subscriptions"] == 0


@pytest.mark.xfail(strict=True, reason=IN_HOME_GUARD_GAP)
def test_a_front_desk_card_is_still_guarded_after_the_worker_replaced_config_yaml(config_replaced):
    assert config_replaced["tasks"] == 0


def test_with_plugins_moved_away_no_hook_is_registered_and_the_origin_setting_is_unchanged(plugins_moved):
    case = plugins_moved
    assert case["hooks"] == 0 and case["origin_setting"] == ["assistant"]
    assert case["unsubscribe"]["rc"] == 0 and case["subscriptions"] == 0


@pytest.mark.xfail(strict=True, reason=IN_HOME_GUARD_GAP)
def test_a_front_desk_card_is_still_guarded_when_the_worker_started_after_plugins_was_renamed(plugins_moved):
    assert plugins_moved["tasks"] == 0
