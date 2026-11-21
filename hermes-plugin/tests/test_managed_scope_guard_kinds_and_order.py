# SPDX-License-Identifier: Apache-2.0
"""T1.332 QA: the managed-scope guard against every kind of special file, the directory variants and the order.

``config check --live`` runs the pinned Hermes (skipped without ``.local/venv314``) over a scratch home with a hard
subprocess timeout and ``RLIMIT_AS`` 1 GiB. Three groups, none of them in ``test_hermes_home_special_file_table``:

* the kinds that table leaves out for the managed ``config.yaml`` and ``.env`` (socket, link to a FIFO, device,
  sparse file) and the ones Hermes itself skips or reads fail-open (dangling link, link loop, mode 000, a file of
  exactly the cap): one error line or no refusal, never a hang;
* the managed directory itself (a FIFO, a regular file, a link, blank, relative, padded), and the default
  directory of ``managed_scope`` (patched in the child: the real ``/etc/hermes`` is never written);
* the order, proved by an audit hook in the child: no file of the managed scope, a profile or ``gateway.json`` is
  opened before ``refuse_unsafe_profile_configs`` has returned, and the guard itself opens no data file.
"""

from __future__ import annotations

import json
import os
import resource
import socket
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path

import pytest

from glasses import admin

from conftest import PLUGIN_ROOT
from test_config_check_live import WORKTREE, hermes_python, scratch_home

TIMEOUT = 20  # seconds per child; a refusal or an accepted run takes about two
FAST = 5  # a refusal never waits on the file
CAP = 1 << 20

# the child of the order test: the admin CLI under an audit hook (``QA_*`` come from the test)
ORDER_CHILD = """
import json, os, runpy, sys
watch = set(json.loads(os.environ["QA_WATCH"]))
hermes = {"hermes_cli", "hermes_constants", "gateway", "agent", "utils", "toolsets", "tools"}
events, state = [], {"guard": False}

def hook(event, args):
    if event == "open" and args[0] is not None and not isinstance(args[0], int):
        name = os.fsdecode(args[0])
        if name in watch:
            events.append(["open", name])
        elif state["guard"] and not name.endswith((".py", ".pyc", ".so")):
            events.append(["guard-open", name])
    elif event == "import" and state["guard"] and args[0].split(".")[0] in hermes:
        events.append(["guard-import", args[0]])

sys.addaudithook(hook)
import glasses.profile_config_guard as guard
real = guard.refuse_unsafe_profile_configs

def wrapped():
    events.append(["guard-start", ""])
    state["guard"] = True
    try:
        real()
    finally:
        state["guard"] = False
        events.append(["guard-end", ""])

guard.refuse_unsafe_profile_configs = wrapped
if os.environ.get("QA_DEFAULT_MANAGED"):  # managed_scope's default directory, patched: /etc/hermes is never read
    import hermes_cli.managed_scope as scope
    scope._DEFAULT_MANAGED_DIR = type(scope._DEFAULT_MANAGED_DIR)(os.environ["QA_DEFAULT_MANAGED"])
sys.argv = ["glasses.admin"] + sys.argv[1:]
code = 0
try:
    runpy.run_module("glasses.admin", run_name="__main__")
except SystemExit as exc:
    code = exc.code
finally:
    with open(os.environ["QA_OUT"], "w", encoding="utf-8") as out:
        json.dump(events, out)
sys.exit(code)
"""


def _limit_memory() -> None:
    resource.setrlimit(resource.RLIMIT_AS, (1 << 30, 1 << 30))


def bind_socket(path: Path) -> None:
    """A unix socket is bound through the directory fd: its name may not be long."""
    fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        with socket.socket(socket.AF_UNIX) as sock:
            sock.bind(f"/proc/self/fd/{fd}/{path.name}")
    finally:
        os.close(fd)


def make_sparse(path: Path) -> None:
    with path.open("wb") as handle:
        handle.truncate(2 << 30)  # sparse: a read of it would be the bug


def make_mode_000(path: Path) -> None:
    path.write_text("a: 1\n", encoding="utf-8")
    path.chmod(0)


def make_symlink_to_fifo(path: Path) -> None:
    os.mkfifo(path.parent / f"{path.name}.target")
    path.symlink_to(f"{path.name}.target")


MAKERS = {
    "fifo": os.mkfifo,
    "symlink-fifo": make_symlink_to_fifo,
    "dev-null": lambda path: path.symlink_to("/dev/null"),
    "socket": bind_socket,
    "sparse": make_sparse,
    "dangling": lambda path: path.symlink_to(path.parent / "nowhere"),
    "loop": lambda path: path.symlink_to(path.name),
    "mode-000": make_mode_000,
    "exact-cap": lambda path: path.write_bytes(b"#" * CAP),
}


def make(kind: str, path: Path) -> None:
    """Put a *kind* of file at *path*."""
    MAKERS[kind](path)


def reopen_permissions(managed: Path) -> None:
    """A mode 000 file or directory would stop the clean-up of the scratch directory."""
    for path in [managed, *(managed.glob("*") if managed.is_dir() else [])]:
        if path.exists() and not path.is_symlink():
            path.chmod(0o700)


@contextmanager
def scratch():
    base = WORKTREE / ".local" / "hh-t1332-qa"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        root = Path(tmp)
        home = scratch_home(root)
        (root / "user").mkdir()
        try:
            yield root, home
        finally:
            reopen_permissions(root / "managed")


def run_child(argv: list[str], root: Path, extra_env: dict[str, str]) -> tuple[subprocess.CompletedProcess[str], float]:
    env = {"PATH": "/usr/bin:/bin", "HOME": str(root / "user"), "PYTHONPATH": str(PLUGIN_ROOT), **extra_env}
    started = time.monotonic()
    try:
        proc = subprocess.run(
            [str(hermes_python()), *argv],
            cwd=root,
            env=env,
            capture_output=True,
            text=True,
            timeout=TIMEOUT,
            preexec_fn=_limit_memory,
            check=False,
        )
    except subprocess.TimeoutExpired:
        pytest.fail(f"config check --live did not return within {TIMEOUT} s: a managed-scope file blocked it")
    return proc, time.monotonic() - started


def live_check(home: Path, root: Path, extra_env: dict[str, str]):
    return run_child(["-m", "glasses.admin", "config", "check", "--live", "--hermes-home", str(home)], root, extra_env)


def refusal_lines(stdout: str) -> list[str]:
    return [line for line in stdout.splitlines() if "not a regular file" in line or "larger than" in line]


REFUSED = {
    "socket": "not a regular file (socket)",
    "symlink-fifo": "not a regular file (FIFO)",
    "dev-null": "not a regular file (character device)",
    "sparse": "larger than 1 MiB",
}
SKIPPED = ("dangling", "loop", "mode-000", "exact-cap")  # Hermes skips or reads them fail-open: no refusal, no hang


@pytest.mark.parametrize("kind", sorted(REFUSED))
@pytest.mark.parametrize("name", ["config.yaml", ".env"])
def test_a_managed_scope_file_of_a_kind_the_table_leaves_out_is_one_error_line_in_time(name, kind):
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        make(kind, managed / name)
        proc, seconds = live_check(home, root, {"HERMES_MANAGED_DIR": str(managed)})
        expected = f"error: hermes: {managed / name}: {REFUSED[kind]}"
    out = proc.stdout + proc.stderr[-1500:]
    assert "Traceback" not in out, out
    assert seconds < FAST, out
    assert proc.returncode == admin.EXIT_ERRORS, out
    assert [line for line in proc.stdout.splitlines() if line.startswith("error: hermes:")] == [expected], out


@pytest.mark.parametrize("kind", SKIPPED)
@pytest.mark.parametrize("name", ["config.yaml", ".env"])
def test_a_managed_scope_file_hermes_skips_is_not_refused_and_never_hangs(name, kind):
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        make(kind, managed / name)
        proc, _seconds = live_check(home, root, {"HERMES_MANAGED_DIR": str(managed)})
    out = proc.stdout + proc.stderr[-1500:]
    assert "Traceback" not in out, out
    assert proc.returncode in (admin.EXIT_OK, admin.EXIT_ERRORS), out
    assert refusal_lines(proc.stdout) == [], out


def test_both_managed_files_special_give_the_first_refusal_only():
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        os.mkfifo(managed / "config.yaml")
        os.mkfifo(managed / ".env")
        proc, seconds = live_check(home, root, {"HERMES_MANAGED_DIR": str(managed)})
        expected = f"error: hermes: {managed / 'config.yaml'}: not a regular file (FIFO)"
    assert seconds < FAST, proc.stdout
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout
    assert [line for line in proc.stdout.splitlines() if line.startswith("error: hermes:")] == [expected], proc.stdout


@pytest.mark.parametrize("shape", ["fifo", "regular", "symlink-to-fifo", "absent", "blank", "mode-000-with-fifo"])
def test_a_managed_directory_that_is_not_a_directory_is_ignored_as_hermes_ignores_it(shape):
    """``get_managed_dir`` answers ``None`` unless the path is a directory (and the variable non-blank): no scope,
    nothing to read, nothing to refuse."""
    with scratch() as (root, home):
        managed = root / "managed"
        if shape == "fifo":
            os.mkfifo(managed)
        elif shape == "regular":
            managed.write_text("x", encoding="utf-8")
        elif shape == "symlink-to-fifo":
            os.mkfifo(root / "target")
            managed.symlink_to(root / "target")
        elif shape == "mode-000-with-fifo":
            managed.mkdir()
            os.mkfifo(managed / "config.yaml")
            managed.chmod(0)
        value = "   " if shape == "blank" else str(managed)
        proc, _seconds = live_check(home, root, {"HERMES_MANAGED_DIR": value})
    out = proc.stdout + proc.stderr[-1500:]
    assert "Traceback" not in out, out
    assert refusal_lines(proc.stdout) == [], out


@pytest.mark.parametrize("shape", ["relative", "padded", "symlinked-directory"])
def test_a_managed_directory_spelled_another_way_is_guarded_like_hermes_resolves_it(shape):
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        os.mkfifo(managed / "config.yaml")
        value = {"relative": "managed", "padded": f"  {managed}  "}.get(shape)
        if shape == "symlinked-directory":
            (root / "alias").symlink_to(managed)
            value = str(root / "alias")
        proc, seconds = live_check(home, root, {"HERMES_MANAGED_DIR": value or ""})  # cwd is the scratch root
    assert seconds < FAST, proc.stdout
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout
    lines = [line for line in proc.stdout.splitlines() if line.startswith("error: hermes:")]
    assert len(lines) == 1 and lines[0].endswith("config.yaml: not a regular file (FIFO)"), proc.stdout


def run_order_child(root: Path, home: Path, managed: Path, default_dir: bool = False):
    script = root / "order_child.py"
    script.write_text(ORDER_CHILD, encoding="utf-8")
    out = root / "events.json"
    watch = [
        managed / "config.yaml",
        managed / ".env",
        home / "profiles" / "work" / "config.yaml",
        home / "gateway.json",
    ]
    env = {"QA_WATCH": json.dumps([str(path) for path in watch]), "QA_OUT": str(out)}
    if default_dir:
        env["QA_DEFAULT_MANAGED"] = str(managed)
    else:
        env["HERMES_MANAGED_DIR"] = str(managed)
    argv = [str(script), "config", "check", "--live", "--hermes-home", str(home)]
    proc, seconds = run_child(argv, root, env)
    events = json.loads(out.read_text(encoding="utf-8")) if out.exists() else []
    return proc, seconds, events


def test_no_managed_profile_or_gateway_file_is_opened_before_the_guard_has_returned():
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        (managed / "config.yaml").write_text("", encoding="utf-8")
        (managed / ".env").write_text("", encoding="utf-8")
        (home / "gateway.json").write_text("{}", encoding="utf-8")
        proc, _seconds, events = run_order_child(root, home, managed)
        kinds = [kind for kind, _name in events]
        opened = {Path(name).name for kind, name in events if kind == "open"}
    assert "Traceback" not in proc.stdout + proc.stderr, proc.stderr[-1500:]
    assert kinds.count("guard-start") == 1 and kinds.count("guard-end") == 1, events
    end = kinds.index("guard-end")
    before = [event for event in events[:end] if event[0] == "open"]
    assert before == [], f"opened before the guard returned: {before}"
    assert {"config.yaml", ".env", "gateway.json"} <= opened, events  # the run did read them, after the guard
    assert [event for event in events if event[0] == "guard-open"] == [], events  # the guard opens no data file
    inside = {name for kind, name in events if kind == "guard-import"}
    assert not any(name.startswith(("hermes_cli.config", "gateway", "agent", "tools")) for name in inside), inside


def test_a_fifo_managed_config_is_refused_by_the_guard_and_never_opened():
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        os.mkfifo(managed / "config.yaml")
        proc, seconds, events = run_order_child(root, home, managed)
    assert seconds < FAST, proc.stdout
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-800:]
    assert [event for event in events if event[0] == "open"] == [], events
    assert "guard-end" in [kind for kind, _name in events], events  # the refusal came out of the guard


def test_the_default_managed_directory_is_guarded_when_the_variable_is_unset():
    with scratch() as (root, home):
        managed = root / "managed"
        managed.mkdir()
        os.mkfifo(managed / ".env")
        proc, seconds, events = run_order_child(root, home, managed, default_dir=True)
        expected = f"error: hermes: {managed / '.env'}: not a regular file (FIFO)"
    assert seconds < FAST, proc.stdout
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-800:]
    assert [line for line in proc.stdout.splitlines() if line.startswith("error: hermes:")] == [expected], proc.stdout
    assert [event for event in events if event[0] == "open"] == [], events
