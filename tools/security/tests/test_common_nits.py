# SPDX-License-Identifier: Apache-2.0
"""Three small properties of the shared helpers: a tracked name that is not UTF-8 round-trips and is named in the
refusal (never U+FFFD), and a child that left its pipes held by a helper outside the group is still reaped."""

import os
import subprocess
import sys
import time
from pathlib import Path

import common
import pytest

from test_common_git import make_repo
from test_sast_runner import World, run

RAW = b"tools/\xff\xfe.py"
NAME = os.fsdecode(RAW)  # '\udcff\udcfe' for the two bytes: what surrogateescape gives


def test_git_files_gives_a_non_utf8_name_back_byte_for_byte(tmp_path: Path) -> None:
    top = make_repo(tmp_path, [NAME, "ok.py"])
    names = common.git_files(top, ["*.py"])
    assert names == ["ok.py", NAME]
    assert "\ufffd" not in "".join(names)
    assert names[1].encode("utf-8", "surrogateescape") == RAW


def test_sast_names_a_non_utf8_tracked_file_in_its_refusal(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path, ("tools/a.py", NAME))
    assert run(world, world.config()) == 2
    err = capsys.readouterr().err
    assert (
        "non-ASCII file name; rename 'tools/\\\\udcff\\\\udcfe.py'" in err
    )  # repr, then printable() escapes the backslash
    assert "\ufffd" not in err
    assert not world.marker.exists()


def test_a_child_whose_pipes_a_stray_helper_holds_is_waited_for_after_the_reap_timeout(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(common, "REAP_TIMEOUT_S", 0.3)
    helper = "import time; time.sleep(8)"
    code = (
        "import subprocess, sys, time; "
        f"subprocess.Popen([sys.executable, '-c', {helper!r}], start_new_session=True); time.sleep(30)"
    )
    child = subprocess.Popen(
        [sys.executable, "-c", code],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        start_new_session=True,
    )
    time.sleep(0.8)  # the helper has started and holds the pipes
    try:
        assert common._kill_group(child) is False
        assert child.returncode is not None  # reaped, not a zombie
    finally:
        child.wait()  # the helper sleeps 8 s and exits by itself
