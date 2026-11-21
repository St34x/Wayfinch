# SPDX-License-Identifier: Apache-2.0
"""T1.154: sentences of the public hand-off guard docs that name what the terminal rule reads or refuses are checked
against the code that decides it. Text and policy checks, no Hermes."""

from __future__ import annotations

from pathlib import Path

import pytest

from glasses import handoff_policy as hp

ROOT = Path(__file__).resolve().parents[2]
ARCHITECTURE = ROOT / "docs" / "handoff-guard.md"
TROUBLESHOOTING = ROOT / "docs" / "troubleshooting" / "hermes-handoff-refused-loop-guard.md"
EXAMPLE_CONFIG = ROOT / "deploy" / "examples" / "config.example.yaml"
WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")


def flat(path: Path) -> str:
    return " ".join(path.read_text(encoding="utf-8").split())


def refused(command: str, ctx: hp.Context) -> bool:
    return hp.decide("terminal", {"command": command}, ctx).refuse


def test_the_architecture_names_every_action_a_glasses_session_refuses():
    sentence = (
        flat(ARCHITECTURE).split("a terminal command with `hermes kanban create`", 1)[1].split(" (the other", 1)[0]
    )
    for action in hp.HAND_OFF_ACTIONS:
        assert f"`{action}`" in sentence or action == "create", action
        assert refused(f"hermes kanban {action} t_1", SESSION), action


@pytest.mark.parametrize("action", ["notify-unsubscribe", "notify-list", "claim", "boards", "dispatch"])
def test_the_other_board_actions_pass_in_a_session_and_not_in_a_worker(action):
    assert not refused(f"hermes kanban {action} t_1", SESSION)
    assert refused(f"hermes kanban {action} t_1", WORKER)


@pytest.mark.parametrize("flag", ["--b", "--bo", "--boa", "--boar", "--board"])
def test_every_prefix_of_board_is_read_as_the_flag_with_a_value(flag):
    assert refused(f"hermes kanban {flag} b create x", SESSION)
    assert not refused(f"hermes kanban {flag} b show t_1", WORKER)


def test_the_policy_docstring_and_both_docs_name_the_same_unguarded_routes():
    doc = " ".join((hp.__doc__ or "").split())
    for route in ("execute_code", "process_manage", "cronjob_manage", "hermes cron"):
        assert route in doc and route in flat(ARCHITECTURE) and route in flat(TROUBLESHOOTING), route
    for tool in ("execute_code", "process_manage", "cronjob_manage"):
        assert hp.handoff_target(tool, {"command": "hermes kanban create x"}) is None


def test_the_docs_say_a_comma_separated_origin_setting_is_refused():
    assert "comma-separated" in flat(TROUBLESHOOTING)
    assert "comma-separated" in " ".join(EXAMPLE_CONFIG.read_text(encoding="utf-8").split())
