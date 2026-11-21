# SPDX-License-Identifier: Apache-2.0
"""T1.332: one table of the files Hermes may open under a Hermes home, each as a special file, through the real CLI.

``config check --live`` runs the pinned Hermes (skipped without ``.local/venv314``) over a scratch home with a hard
subprocess timeout (``TIMEOUT``) and ``RLIMIT_AS`` 1 GiB (``run_live_check``): a hang fails the row, a read without
end dies in the child, neither touches the suite or the host. A row is either *refused* (one error line and the
exit code of the row) or *accepted*: Hermes never opens that path, so the check neither refuses nor hangs
(sweep of 2026-10-28; KB hermes-home-reads-special-files). Rows that other tests already pin are in ``COVERED``.
"""

from __future__ import annotations

import os
import socket
import tempfile
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path

import pytest
import yaml

from glasses import admin
from glasses.hermes_env import MAX_ENV_FILE_BYTES

import test_live_check_refuses_special_profile_config as refuses
import test_live_check_special_file_edges as qa_edges
from test_config_check_live import WORKTREE, scratch_home
from test_live_check_refuses_special_profile_config import run_live_check

TIMEOUT = 20  # seconds per row; a refusal or an accepted run takes about two
KINDS = ("fifo", "socket", "dev-zero", "directory", "oversize", "loop")
WORDS = {  # what the guard names (profile_config_guard._KINDS); a symlink is judged by its target
    "fifo": "not a regular file (FIFO)",
    "socket": "not a regular file (socket)",
    "dev-zero": "not a regular file (character device)",
    "directory": "not a regular file (directory)",
    "oversize": "larger than 1 MiB",
}
ENV_LINE = "error: allow-all gate: profile {who}: .env is not a regular file of at most " + str(MAX_ENV_FILE_BYTES)


def make_special(kind: str, path: Path) -> None:
    """Put a *kind* of file at *path* (a bound unix socket needs a short name: bind through the directory fd)."""
    if path.exists() or path.is_symlink():
        path.unlink()
    if kind == "fifo":
        os.mkfifo(path)
    elif kind == "dev-zero":
        path.symlink_to("/dev/zero")
    elif kind == "directory":
        path.mkdir()
    elif kind == "loop":
        path.symlink_to(path.name)
    elif kind == "oversize":
        with path.open("wb") as handle:
            handle.truncate(MAX_ENV_FILE_BYTES + 1)  # sparse: nothing is written, a read would be the bug
    else:
        fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            with socket.socket(socket.AF_UNIX) as sock:
                sock.bind(f"/proc/self/fd/{fd}/{path.name}")
        finally:
            os.close(fd)


@dataclass(frozen=True)
class Place:
    """A file Hermes may open: where it sits under the Hermes root, which home is launched, what a refusal says."""

    target: str  # relative to the Hermes root
    launch: str = "root"  # ``--hermes-home``: the root, or the named profile ``work``
    default_routed: bool = True  # whether a lane routes to the default profile (Hermes then needs the root config)
    refusal: Callable[[Path, str], str | None] = field(default=lambda _path, _kind: None)  # None: accepted
    code: int = admin.EXIT_ERRORS
    base: str = ""  # a file the layout needs at *target* before the kind replaces it (tombstone, marker)


def hermes_line(path: Path, kind: str) -> str | None:
    word = WORDS.get(kind)
    return None if word is None else f"error: hermes: {path}: {word}"


def root_read_line(path: Path, kind: str) -> str | None:
    """Our own bounded read of the root ``config.yaml`` (``config_read``): it names no kind, a bound socket does
    not open, a symlink loop reads as absent (QA F2 of T1.328)."""
    if kind == "loop":
        return None
    return f"error: hermes: {path}: {'cannot read (OSError)' if kind == 'socket' else WORDS[kind].split(' (')[0]}"


def bare_read_line(path: Path, kind: str) -> str | None:
    """The same read when the root is the launch home: ``admin`` opens it first and prints it without the
    ``hermes:`` prefix, a symlink loop being an error there (``ELOOP``), not an absent file."""
    if kind == "loop":
        return f"error: {path}: cannot read (OSError)"
    line = root_read_line(path, kind)
    return None if line is None else line.replace("error: hermes: ", "error: ")


def env_line(who: str) -> Callable[[Path, str], str | None]:
    return lambda _path, _kind: ENV_LINE.format(who=who)


PLACES = {
    "profile-config": Place("profiles/work/config.yaml", refusal=hermes_line),
    "gateway-json": Place("gateway.json", refusal=hermes_line),
    "gateway-json-profile-launch": Place("profiles/work/gateway.json", "work", refusal=hermes_line),
    "root-config-root-launch": Place("config.yaml", refusal=bare_read_line, code=admin.EXIT_UNREADABLE),
    "root-config-profile-launch-routed": Place("config.yaml", "work", True, root_read_line),
    "root-config-profile-launch-unrouted": Place("config.yaml", "work", False),
    "env-root": Place(".env", refusal=env_line("default")),
    "env-profile": Place("profiles/work/.env", refusal=env_line("work")),
    "env-root-profile-launch": Place(".env", "work", refusal=env_line("default")),
    "identity-marker": Place("profiles/shell/SOUL.md"),
    "tombstone": Place("profiles/.deleted/shell", base="profiles/shell/config.yaml"),
    "parked-marker": Place("profiles/work/gateway.parked"),
    "profiles-dir": Place("profiles"),
}
PROFILE_CONFIG = (refuses, "test_a_special_profile_config_is_one_error_line_and_the_error_exit_in_time")
GATEWAY_SPECIAL = (qa_edges, "test_a_special_gateway_json_in_the_launch_home_is_one_error_line_in_under_5_seconds")
GATEWAY_SIZE = (qa_edges, "test_an_oversize_gateway_json_in_the_launch_home_is_refused_by_size")
GATEWAY_PROFILE = (qa_edges, "test_a_fifo_gateway_json_in_a_named_profile_launch_home_is_refused_under_that_home")
ROOT_CONFIG = (qa_edges, "test_a_fifo_root_config_is_one_error_line_and_exit_2_in_time")
DOTENV = (qa_edges, "test_a_fifo_dotenv_is_an_allow_all_gate_error_line_not_a_hang")
COVERED = {  # (place, kind) -> (module, test): rows that an existing end-to-end test already pins
    ("profile-config", "fifo"): PROFILE_CONFIG,
    ("profile-config", "directory"): PROFILE_CONFIG,
    ("profile-config", "oversize"): PROFILE_CONFIG,
    ("gateway-json", "fifo"): GATEWAY_SPECIAL,
    ("gateway-json", "dev-zero"): GATEWAY_SPECIAL,
    ("gateway-json", "oversize"): GATEWAY_SIZE,
    ("gateway-json-profile-launch", "fifo"): GATEWAY_PROFILE,
    ("root-config-root-launch", "fifo"): ROOT_CONFIG,
    ("env-root", "fifo"): DOTENV,
    ("env-profile", "fifo"): DOTENV,
}
ROWS = [
    pytest.param(place, kind, id=f"{place}-{kind}")
    for place in PLACES
    for kind in KINDS
    if (place, kind) not in COVERED and not (place == "profiles-dir" and kind == "directory")  # a directory is normal
]


def lay_out(home: Path, place: Place, kind: str) -> None:
    """Make the scratch home carry the gateway section in the launch profile and route (or not) a lane to default."""
    config = yaml.safe_load((home / "config.yaml").read_text(encoding="utf-8"))
    extra = config["gateway"]["platforms"]["glasses"]["extra"]
    if place.launch == "work":
        extra.update(lanes=["assistant", "work"] if place.default_routed else ["work"])
        extra["home_lane"] = "assistant" if place.default_routed else "work"
        config["gateway"]["profile_routes"] = [{"platform": "glasses", "chat_id": "glasses:work", "profile": "work"}]
        text = yaml.safe_dump(config)
        (home / "config.yaml").write_text(text, encoding="utf-8")
        (home / "profiles" / "work" / "config.yaml").write_text(text, encoding="utf-8")
    if place.base:
        base = home / place.base
        base.parent.mkdir(parents=True, exist_ok=True)
        base.write_text("", encoding="utf-8")
    target = home / place.target
    target.parent.mkdir(parents=True, exist_ok=True)
    if place.target == "profiles":
        os.rename(target, home / "profiles.moved")  # ``profiles`` itself becomes a non-directory
    make_special(kind, target)


def run_row(place_name: str, kind: str) -> tuple[Path, str, str, int, float]:
    place = PLACES[place_name]
    base = WORKTREE / ".local" / "hh-t1332"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        lay_out(home, place, kind)
        launch = home / "profiles" / "work" if place.launch == "work" else None
        proc, seconds = run_live_check(home, tmp, launch)
        return home / place.target, proc.stdout, proc.stderr, proc.returncode, seconds


@pytest.fixture(autouse=True)
def hard_timeout(monkeypatch):
    monkeypatch.setattr(refuses, "TIMEOUT", TIMEOUT)


@pytest.mark.parametrize(("place_name", "kind"), ROWS)
def test_a_special_hermes_home_file_is_refused_with_one_line_or_never_opened(place_name, kind):
    place = PLACES[place_name]
    path, stdout, stderr, code, seconds = run_row(place_name, kind)
    assert "Traceback" not in stdout + stderr, stdout + stderr[-1500:]
    assert seconds < TIMEOUT
    expected = place.refusal(path, kind)
    if expected is None:  # accepted: Hermes does not open this path, so the check goes on and says nothing of it
        assert code in (admin.EXIT_OK, admin.EXIT_ERRORS), stdout + stderr[-1500:]
        assert not any(word in stdout for word in ("not a regular file", "larger than", "cannot read")), stdout
        return
    assert code == place.code, stdout + stderr[-1500:]
    lines = [line for line in stdout.splitlines() if line.startswith(expected)]
    assert len(lines) == 1, stdout


def test_every_covered_row_names_an_existing_test_of_the_same_kind_of_file():
    for (place, kind), (module, name) in COVERED.items():
        assert place in PLACES and kind in KINDS, (place, kind)
        assert callable(getattr(module, name, None)), f"{module.__name__}.{name} is gone: row {place}-{kind}"


def test_the_table_has_one_row_or_one_covering_test_per_place_and_kind():
    seen = {(p.values[0], p.values[1]) for p in ROWS} | set(COVERED) | {("profiles-dir", "directory")}
    assert seen == {(place, kind) for place in PLACES for kind in KINDS}


@pytest.mark.parametrize("kind", ["fifo", "dev-zero", "oversize", "directory"])
@pytest.mark.parametrize("name", ["config.yaml", ".env"])
def test_a_special_file_in_the_managed_scope_directory_is_refused_with_one_line(name, kind):
    """Hermes' managed scope (``$HERMES_MANAGED_DIR``) reads both files with a blocking ``read_text``: the guard
    stats them before ``hermes_cli.config`` is imported (T1.332 round 2); the row used to hang for the full timeout."""
    base = WORKTREE / ".local" / "hh-t1332"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        managed = Path(tmp) / "managed"
        managed.mkdir()
        make_special(kind, managed / name)
        proc, seconds = run_live_check(home, tmp, None, {"HERMES_MANAGED_DIR": str(managed)})
        expected = hermes_line(managed / name, kind)
    out = proc.stdout + proc.stderr[-1500:]
    assert "Traceback" not in out, out
    assert seconds < 5, out
    assert proc.returncode == admin.EXIT_ERRORS, out
    assert [line for line in proc.stdout.splitlines() if line.startswith(str(expected))] == [expected], out


def test_a_managed_scope_directory_without_the_files_or_with_regular_ones_is_not_refused():
    base = WORKTREE / ".local" / "hh-t1332"
    base.mkdir(parents=True, exist_ok=True)
    for files in ((), ("config.yaml", ".env")):
        with tempfile.TemporaryDirectory(dir=base) as tmp:
            home = scratch_home(Path(tmp))
            managed = Path(tmp) / "managed"
            managed.mkdir()
            for name in files:
                (managed / name).write_text("", encoding="utf-8")
            proc, _seconds = run_live_check(home, tmp, None, {"HERMES_MANAGED_DIR": str(managed)})
        assert proc.returncode in (admin.EXIT_OK, admin.EXIT_ERRORS), proc.stdout + proc.stderr[-1500:]
        assert "not a regular file" not in proc.stdout, proc.stdout
        assert "Traceback" not in proc.stdout + proc.stderr
