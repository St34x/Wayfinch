# SPDX-License-Identifier: Apache-2.0
"""Process-group handling of run_tool beyond the timeout: helpers that outlive a scanner that exited normally die with
its group, and a helper that left the group while holding the pipes cannot hang the runner."""

import contextlib
import os
import sys
import time
from pathlib import Path

import common
import pytest


def test_a_helper_that_outlives_a_normal_exit_is_killed(tmp_path: Path) -> None:
    marker = tmp_path / "helper-survived"
    helper = f"import time, pathlib; time.sleep(2); pathlib.Path({str(marker)!r}).write_text('x')"
    child = (
        "import subprocess, sys; "
        f"subprocess.Popen([sys.executable, '-c', {helper!r}], stdin=subprocess.DEVNULL, "
        "stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)"
    )
    result = common.run_tool([sys.executable, "-c", child], os.environ, 30)
    assert result.returncode == 0
    time.sleep(3)
    assert not marker.exists()


def test_a_helper_outside_the_group_holding_the_pipes_cannot_hang_the_runner(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(common, "REAP_TIMEOUT_S", 0.5)
    pidfile = tmp_path / "helper.pid"
    helper = f"import os, time, pathlib; pathlib.Path({str(pidfile)!r}).write_text(str(os.getpid())); time.sleep(8)"
    child = (
        "import subprocess, sys, time; "
        f"subprocess.Popen([sys.executable, '-c', {helper!r}], start_new_session=True); time.sleep(30)"
    )
    started = time.monotonic()
    try:
        with pytest.raises(common.SecurityError, match="timed out.*still holds the pipes"):
            common.run_tool([sys.executable, "-c", child], os.environ, 1.5)
        assert time.monotonic() - started < 5
    finally:
        if pidfile.exists():
            with contextlib.suppress(ProcessLookupError):
                os.kill(int(pidfile.read_text()), 9)


def test_a_timeout_without_stray_helpers_keeps_the_plain_message() -> None:
    with pytest.raises(common.SecurityError, match=r"timed out after 0\.5 s$"):
        common.run_tool([sys.executable, "-c", "import time; time.sleep(30)"], os.environ, 0.5)
