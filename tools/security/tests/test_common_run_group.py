# SPDX-License-Identifier: Apache-2.0
"""A group kill: when a scanner child times out, its own children die with it, not only the child."""

import os
import sys
import time
from pathlib import Path

import common
import pytest


def test_a_timeout_kills_the_grandchildren_too(tmp_path: Path) -> None:
    marker = tmp_path / "grandchild-survived"
    grandchild = f"import time, pathlib; time.sleep(3); pathlib.Path({str(marker)!r}).write_text('x')"
    child = f"import subprocess, sys, time; subprocess.Popen([sys.executable, '-c', {grandchild!r}]); time.sleep(30)"
    started = time.monotonic()
    with pytest.raises(common.SecurityError, match="timed out"):
        common.run_tool([sys.executable, "-c", child], os.environ, 0.7)
    assert time.monotonic() - started < 2.5
    time.sleep(3.5)
    assert not marker.exists()


def test_the_child_runs_in_its_own_session() -> None:
    code = "import os; print(os.getsid(0) == os.getpid())"
    result = common.run_tool([sys.executable, "-c", code], os.environ, 30)
    assert result.stdout.strip() == "True"
