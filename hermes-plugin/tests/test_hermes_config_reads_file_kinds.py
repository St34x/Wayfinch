# SPDX-License-Identifier: Apache-2.0
"""The two Hermes-side config reads of ``config check --live`` are bounded (T1.328, the flaw of T1.325 in the readers
of a routed profile): ``hermes_refs.read_raw_yaml`` and ``hermes_facts.merged_profile_config`` read
``<home>/config.yaml`` through the one helper ``glasses.config_read.read_config_text``, so a FIFO, a directory, a
device or a file over 1 MiB is a ``ConfigFileError`` within seconds - never a hang - and ``merged_profile_config``
refuses before it imports anything from Hermes. Every refusal case runs as a subprocess with a hard timeout, so a
regression fails the test and never hangs the suite.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path
from types import ModuleType, SimpleNamespace

import pytest

from glasses import admin, admin_common, config_read, hermes_facts, hermes_refs

from conftest import PLUGIN_ROOT
from test_config_check_live import WORKTREE, hermes_python, scratch_home

SECRET = "SECRET-must-not-show-9c4e"
CAP = admin_common.CONFIG_CAP
HEAD = "gateway:\n  multiplex_profiles: true\n"
CHILD = """\
import json, sys
from pathlib import Path
from glasses import hermes_facts, hermes_refs

reads = {"raw": hermes_refs.read_raw_yaml, "merged": hermes_facts.merged_profile_config}
try:
    reads[sys.argv[1]](Path(sys.argv[2]))
    error = None
except Exception as exc:
    error = [type(exc).__name__, str(exc)]
hermes = ("hermes_cli", "hermes_constants", "gateway", "agent", "tools", "run_agent")
print(json.dumps({"error": error, "hermes": sorted(m for m in sys.modules if m.split(".")[0] in hermes)}))
"""


def make_kind(kind: str, config: Path) -> None:
    if kind == "fifo":
        os.mkfifo(config)
    elif kind == "directory":
        config.mkdir()
    elif kind == "dev-null":
        config.symlink_to(os.devnull)
    elif kind == "symlink-to-fifo":
        os.mkfifo(config.parent / "fifo")
        config.symlink_to(config.parent / "fifo")
    else:
        config.write_text("#" * (CAP + 1))


def run_read(read: str, home: Path, tmp_path: Path) -> dict:
    """``read(home)`` in a child python; at most 5 s, then the test fails."""
    script = tmp_path / "child_read.py"
    script.write_text(CHILD)
    env = {"PATH": "/usr/bin:/bin", "HOME": str(tmp_path), "PYTHONPATH": str(PLUGIN_ROOT)}
    try:
        proc = subprocess.run(
            [sys.executable, str(script), read, str(home)], env=env, capture_output=True, text=True, timeout=5
        )
    except subprocess.TimeoutExpired:
        pytest.fail(f"{read} over {home.name}/config.yaml did not return within 5 s")
    assert proc.returncode == 0, proc.stderr[-2000:]
    result: dict = json.loads(proc.stdout.splitlines()[-1])
    return result


@pytest.mark.parametrize("kind", ["fifo", "directory", "dev-null", "symlink-to-fifo", "oversize"])
@pytest.mark.parametrize("read", ["raw", "merged"])
def test_a_config_that_is_not_a_small_regular_file_is_refused_in_time(tmp_path, read, kind):
    home = tmp_path / "home"
    home.mkdir()
    make_kind(kind, home / "config.yaml")
    result = run_read(read, home, tmp_path)
    name, text = result["error"]
    refusal = "larger than 1 MiB" if kind == "oversize" else "not a regular file"
    assert name == "ConfigFileError" and text == f"{home}/config.yaml: {refusal}", result
    assert result["hermes"] == [], "the read must come before any Hermes import"


@pytest.mark.parametrize("kind", ["fifo", "directory", "oversize"])
@pytest.mark.parametrize("read", ["raw", "merged"])
def test_a_home_path_that_may_hold_credentials_is_not_printed(tmp_path, read, kind):
    home = tmp_path / f"user@{SECRET}"
    home.mkdir()
    make_kind(kind, home / "config.yaml")
    result = run_read(read, home, tmp_path)
    name, text = result["error"]
    assert name == "ConfigFileError" and SECRET not in text, result
    assert text.startswith("<path not shown: it contains '@' or '://'>: "), text


def test_the_helper_and_its_names_are_the_ones_admin_common_re_exports():
    assert admin_common.ConfigFileError is config_read.ConfigFileError
    assert admin_common.CONFIG_CAP is config_read.CONFIG_CAP and CAP == 1 << 20
    assert admin_common.shown_path is config_read.shown_path
    assert config_read.shown_path(f"/a/b@{SECRET}") == "<path not shown: it contains '@' or '://'>"
    assert config_read.shown_path("/a/b") == "/a/b"


@pytest.fixture
def fake_hermes_config():
    """A ``hermes_cli.config`` with the three names ``merged_profile_config`` imports (the dev venv has no Hermes)."""
    config = SimpleNamespace(
        DEFAULT_CONFIG={"agent": {"x": 1}, "keep": True},
        _deep_merge=lambda base, over: {**base, **over},
        _canonicalize_config=lambda merged: merged,
    )
    package = ModuleType("hermes_cli")
    package.config = config  # type: ignore[attr-defined]
    with pytest.MonkeyPatch.context() as mp:  # undone before the autouse no-Hermes-imports check looks
        mp.setitem(sys.modules, "hermes_cli", package)
        mp.setitem(sys.modules, "hermes_cli.config", config)  # type: ignore[arg-type]
        yield


def config_of_size(path: Path, size: int) -> Path:
    """A valid config of exactly *size* bytes (a YAML comment pads it)."""
    path.write_text(HEAD + "#" * (size - len(HEAD) - 1) + "\n")
    assert path.stat().st_size == size
    return path


def test_an_absent_config_is_empty_for_both_reads(tmp_path, fake_hermes_config):
    assert hermes_refs.read_home_yaml(tmp_path) is None
    assert hermes_refs.read_raw_yaml(tmp_path) == {}
    assert hermes_facts.merged_profile_config(tmp_path) == {"agent": {"x": 1}, "keep": True}


def test_a_config_of_exactly_the_cap_is_read_by_both(tmp_path, fake_hermes_config):
    config_of_size(tmp_path / "config.yaml", CAP)
    assert hermes_refs.read_raw_yaml(tmp_path) == {"gateway": {"multiplex_profiles": True}}
    assert hermes_facts.merged_profile_config(tmp_path)["gateway"] == {"multiplex_profiles": True}


def test_a_bom_file_and_a_symlink_to_a_valid_file_read_as_before(tmp_path, fake_hermes_config):
    real = tmp_path / "real.yaml"
    real.write_bytes(b"\xef\xbb\xbf" + b"agent:\n  y: 2\n")
    (tmp_path / "config.yaml").symlink_to(real)
    assert hermes_refs.read_raw_yaml(tmp_path) == {"agent": {"y": 2}}
    assert hermes_facts.merged_profile_config(tmp_path) == {"agent": {"y": 2}, "keep": True}


def test_a_config_that_is_not_a_mapping_keeps_its_behaviour(tmp_path, fake_hermes_config):
    (tmp_path / "config.yaml").write_text("- a\n- b\n")
    assert hermes_refs.read_raw_yaml(tmp_path) == {}
    with pytest.raises(hermes_facts.HermesContractError, match="a Hermes config.yaml is a list"):
        hermes_facts.merged_profile_config(tmp_path)


def test_a_config_that_is_not_utf8_is_a_config_file_error(tmp_path):
    (tmp_path / "config.yaml").write_bytes(b"\xff\xfe\x00")
    with pytest.raises(config_read.ConfigFileError, match=r"config.yaml: cannot read \(UnicodeDecodeError\)$"):
        hermes_refs.read_raw_yaml(tmp_path)


def test_the_read_opens_the_file_once_without_blocking(tmp_path, monkeypatch):
    (tmp_path / "config.yaml").write_text(HEAD)
    seen: list[int] = []
    real_open = os.open

    def spy(path, flags, *rest, **kw):
        if Path(path).name == "config.yaml":
            seen.append(flags)
        return real_open(path, flags, *rest, **kw)

    monkeypatch.setattr(os, "open", spy)
    assert hermes_refs.read_raw_yaml(tmp_path) == {"gateway": {"multiplex_profiles": True}}
    assert len(seen) == 1 and seen[0] & os.O_NONBLOCK and seen[0] & os.O_CLOEXEC


def test_a_refused_profile_config_is_one_hermes_error_line_and_no_traceback():
    shown = config_read.shown_path("/h/profiles/work/config.yaml")
    refusal = config_read.ConfigFileError(f"{shown}: not a regular file")

    def raising(_cfg):
        raise refusal

    from glasses import config as gcfg

    cfg = gcfg.load({"public_url": "wss://glasses.example.com/ws", "lanes": ["assistant", "work"]})
    probes = admin.Probes(port_free=lambda _h, _p: True, resolves=lambda _h: True, hermes=raising)
    report = admin.live_problems(cfg, Path("/nonexistent-home"), probes)
    assert report.errors[-1] == "hermes: /h/profiles/work/config.yaml: not a regular file", report.errors
    assert not any("venv" in line for line in report.errors)


def test_a_refused_profile_config_with_a_credential_path_shows_the_fixed_text_only():
    shown = config_read.shown_path(f"/h/user@{SECRET}/config.yaml")
    assert admin._hermes_error(config_read.ConfigFileError(f"{shown}: larger than 1 MiB")) == (
        "hermes: <path not shown: it contains '@' or '://'>: larger than 1 MiB"
    )


@pytest.mark.parametrize("kind", ["oversize", "directory", "dev-null"])
def test_live_check_over_a_routed_profile_with_a_refused_config_is_one_error_line(kind):
    """Against the pinned Hermes (skipped without ``.local/venv314``): exit 1 with the one ``hermes:`` line, no
    traceback. The FIFO rows are in test_live_check_refuses_special_profile_config.py (T1.328 pre-check)."""
    python = hermes_python()
    base = WORKTREE / ".local" / "hh-t1328"
    base.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        home = scratch_home(Path(tmp))
        (home / "profiles" / "work" / "config.yaml").unlink()
        make_kind(kind, home / "profiles" / "work" / "config.yaml")
        user_home = Path(tmp) / "user"
        user_home.mkdir()
        env = {"PATH": "/usr/bin:/bin", "HOME": str(user_home), "PYTHONPATH": str(PLUGIN_ROOT)}
        argv = [str(python), "-m", "glasses.admin", "config", "check", "--live", "--hermes-home", str(home)]
        proc = subprocess.run(argv, cwd=tmp, env=env, capture_output=True, text=True, timeout=120)
        shown = f"{home}/profiles/work/config.yaml"
    refusal = "larger than 1 MiB" if kind == "oversize" else "not a regular file"  # the guard adds the kind in ( )
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    assert any(line.startswith(f"error: hermes: {shown}: {refusal}") for line in proc.stdout.splitlines()), proc.stdout
    assert "Traceback" not in proc.stdout + proc.stderr and "venv" not in proc.stdout
