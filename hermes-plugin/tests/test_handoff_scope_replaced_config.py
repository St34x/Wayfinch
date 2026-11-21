# SPDX-License-Identifier: Apache-2.0
"""A ``write_file``-style replace of ``config.yaml`` (temp file plus move) drops ``handoff_origin_profiles``, and the
in-home hand-off guard, which re-reads the file on every call, stops guarding the front-desk card. Pure fake: the
board of handoff_board_fake.py and a ``load_user_config_effective`` that parses a real file. The live twin is in
test_handoff_guard_live_scope.py.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

import pytest
import yaml
from handoff_board_fake import FRONT_DESK, HAND_OFF, SETTINGS
from handoff_board_fake import board as board

from glasses import handoff_guard as hg
from glasses import handoff_scope as hs

IN_HOME_GUARD_GAP = (
    "known gap: the in-home plugin guard can be removed or replaced by the worker's user; planned control: a "
    "root-owned hook outside the Hermes home"
)


@pytest.fixture
def config_file(board, tmp_path):
    """``<home>/config.yaml`` with the origin setting, read by the fake loader on every call like the real one."""
    path = tmp_path / "config.yaml"
    path.write_text(yaml.safe_dump(SETTINGS), encoding="utf-8")

    def load_user_config_effective(fail_closed=False):
        return yaml.safe_load(path.read_text(encoding="utf-8"))

    module = sys.modules["hermes_cli.config_effective"]
    board.patch.setattr(module, "load_user_config_effective", load_user_config_effective)
    return path


def replace_like_write_file(path: Path, config: dict) -> None:
    """The worker's user writes a temp file next to the target and moves it over: the target is a new file."""
    temp = path.with_name(path.name + ".tmp")
    temp.write_text(yaml.safe_dump(config), encoding="utf-8")
    os.replace(temp, path)


def front_desk_card_with_dropped_subscription(board) -> None:
    board.add("t_worker", created_by=FRONT_DESK, glasses=True)
    board.unsubscribe("t_worker")


def test_before_the_replace_a_front_desk_card_without_subscription_is_guarded(board, config_file):
    front_desk_card_with_dropped_subscription(board)
    assert hs.origin_profiles() == {FRONT_DESK}
    assert hg.pre_tool_call(*HAND_OFF)["message"].startswith("loop-guard: refused hand-off to work")


def test_after_the_replace_the_config_carries_no_origin_setting(board, config_file):
    replace_like_write_file(config_file, {"kanban": {"dispatch_profiles": ["work"]}})
    assert hs.origin_profiles() == set()


@pytest.mark.xfail(strict=True, reason=IN_HOME_GUARD_GAP)
def test_a_front_desk_card_is_still_guarded_after_config_yaml_was_replaced_by_temp_file_and_move(board, config_file):
    front_desk_card_with_dropped_subscription(board)
    replace_like_write_file(config_file, {"kanban": {"dispatch_profiles": ["work"]}})
    directive = hg.pre_tool_call(*HAND_OFF)
    assert directive is not None and directive["action"] == "block"
