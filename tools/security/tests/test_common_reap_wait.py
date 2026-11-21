# SPDX-License-Identifier: Apache-2.0
"""The reap-timeout path of run_tool/_kill_group: the SIGKILLed leader is waited for with a bound, a leader that never
exits cannot hang the runner, and the group kill after a normal exit does not wait."""

import contextlib
import os
import signal
import subprocess
import sys
import time
from pathlib import Path

import common
import pytest


class StuckChild:
    """A Popen stand-in whose pipes stay held and whose process never exits (a leader stuck in the kernel)."""

    pid = 424242

    def __init__(self) -> None:
        self.closed: list[str] = []
        self.waits: list[float | None] = []
        self.communicates = 0
        self.stdout = Pipe("stdout", self.closed)
        self.stderr = Pipe("stderr", self.closed)

    def communicate(self, timeout: float | None = None) -> tuple[str, str]:
        self.communicates += 1
        raise subprocess.TimeoutExpired("stuck", timeout or 0)

    def wait(self, timeout: float | None = None) -> int:
        self.waits.append(timeout)
        raise subprocess.TimeoutExpired("stuck", timeout or 0)


class Pipe:
    def __init__(self, name: str, closed: list[str]) -> None:
        self.name, self.closed = name, closed

    def close(self) -> None:
        self.closed.append(self.name)


@pytest.fixture
def killed(monkeypatch: pytest.MonkeyPatch) -> list[tuple[int, int]]:
    calls: list[tuple[int, int]] = []
    monkeypatch.setattr(os, "killpg", lambda pid, sig: calls.append((pid, sig)))
    return calls


def test_a_leader_that_never_exits_is_waited_for_with_a_bound_and_cannot_hang_the_runner(
    killed: list[tuple[int, int]],
) -> None:
    child = StuckChild()
    started = time.monotonic()
    assert common._kill_group(child) is False  # type: ignore[arg-type]
    assert time.monotonic() - started < 2
    assert killed == [(child.pid, signal.SIGKILL)]
    assert sorted(child.closed) == ["stderr", "stdout"]
    assert len(child.waits) == 1
    assert child.waits[0] is not None and 0 < child.waits[0] <= 5


def test_the_wait_comes_after_the_pipes_are_closed(killed: list[tuple[int, int]]) -> None:
    child = StuckChild()
    seen: list[list[str]] = []
    original = child.wait

    def wait(timeout: float | None = None) -> int:
        seen.append(sorted(child.closed))
        return original(timeout)

    child.wait = wait  # type: ignore[method-assign]
    common._kill_group(child)  # type: ignore[arg-type]
    assert seen == [["stderr", "stdout"]]


def test_the_group_kill_after_a_normal_exit_neither_waits_nor_reads(killed: list[tuple[int, int]]) -> None:
    child = StuckChild()
    assert common._kill_group(child, reap=False) is True  # type: ignore[arg-type]
    assert killed == [(child.pid, signal.SIGKILL)]
    assert (child.waits, child.communicates, child.closed) == ([], 0, [])


def test_an_empty_group_after_the_reap_is_not_an_error(monkeypatch: pytest.MonkeyPatch) -> None:
    def gone(pid: int, sig: int) -> None:
        raise ProcessLookupError

    monkeypatch.setattr(os, "killpg", gone)
    assert common._kill_group(StuckChild(), reap=False) is True  # type: ignore[arg-type]
    result = common.run_tool([sys.executable, "-c", "print('done')"], os.environ, 30)
    assert result.stdout.strip() == "done"  # the real path on a group that is already empty


def test_run_tool_leaves_no_zombie_when_a_stray_helper_holds_the_pipes_past_the_reap_timeout(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(common, "REAP_TIMEOUT_S", 0.3)
    pidfile = tmp_path / "helper.pid"
    helper = f"import os, time, pathlib; pathlib.Path({str(pidfile)!r}).write_text(str(os.getpid())); time.sleep(6)"
    code = (
        "import subprocess, sys, time; "
        f"subprocess.Popen([sys.executable, '-c', {helper!r}], start_new_session=True); time.sleep(30)"
    )
    spawned: list[subprocess.Popen[str]] = []
    real = subprocess.Popen

    def spy(*args: object, **kwargs: object) -> subprocess.Popen[str]:
        child = real(*args, **kwargs)  # type: ignore[call-overload]
        spawned.append(child)
        return child  # type: ignore[no-any-return]

    monkeypatch.setattr(subprocess, "Popen", spy)
    try:
        with pytest.raises(common.SecurityError, match="timed out.*still holds the pipes"):
            common.run_tool([sys.executable, "-c", code], os.environ, 1.5)
        (leader,) = spawned
        assert leader.returncode == -signal.SIGKILL  # waited for, with the signal that ended it
        assert not Path(f"/proc/{leader.pid}").exists()  # gone from the process table, not a zombie
    finally:
        if pidfile.exists():
            with contextlib.suppress(ProcessLookupError):
                os.kill(int(pidfile.read_text()), signal.SIGKILL)
