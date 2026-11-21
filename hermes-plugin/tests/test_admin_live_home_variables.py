# SPDX-License-Identifier: Apache-2.0
"""T1.331: ``config check --live`` refuses a Hermes home that holds ``$NAME`` or ``${...}`` (any text up to a closing
brace) by the text alone, whatever the environment holds. Pinned Hermes expands ``HERMES_HOME`` with
``expandvars``; a name that is unset in this process may be set by the home's own ``.env`` (which the check overlays
only later) or by the environment Hermes starts with, so a test that asks ``expandvars`` would let a home through
that Hermes reads elsewhere."""

from __future__ import annotations

import os
import posixpath
import subprocess
import sys
from pathlib import Path

import pytest

from glasses.hermes_env import VARIABLE_REFERENCE, home_text_problem

from conftest import PLUGIN_ROOT
from test_admin_live_home_text_forms import run_cli, under
from test_config_check_live_fakes import write_home

NAME = "GLXT1331_TABLE"
REFERENCES = ["$GLXT1331_TABLE", "a/$GLXT1331_TABLE/b", "/${GLXT1331_TABLE}", "/x${GLXT1331_TABLE}y", "/x${a b}y"]
NOT_REFERENCES = ["/srv/hx$", "/srv/$-x", "/srv/${GLXT1331_TABLE", "/srv/$\u00e9", "/srv/hx$ /y", "/srv/hx"]
REFUSAL = "error: --live: Hermes would read the Hermes home "


def run_live(tmp_path, home, timeout):
    return subprocess.run(
        [sys.executable, "-m", "glasses.admin", "config", "check", "--live", "--hermes-home", str(home)],
        cwd=PLUGIN_ROOT,
        env={"PATH": "/usr/bin:/bin", "HOME": str(tmp_path)},  # none of the names used here is in the environment
        capture_output=True,
        text=True,
        timeout=timeout,
        check=False,
    )


@pytest.mark.parametrize("is_set", [False, True], ids=["name-unset", "name-set"])
@pytest.mark.parametrize("text", REFERENCES)
def test_a_variable_reference_is_refused_whether_or_not_the_name_is_set(monkeypatch, text, is_set):
    if is_set:
        monkeypatch.setenv(NAME, "value")
    else:
        monkeypatch.delenv(NAME, raising=False)
    assert home_text_problem(Path(text)) is not None


@pytest.mark.parametrize("text", NOT_REFERENCES)
def test_a_text_without_a_variable_reference_is_not_refused(monkeypatch, text):
    monkeypatch.delenv(NAME, raising=False)
    assert home_text_problem(Path(text)) is None


@pytest.mark.parametrize("text", REFERENCES)
def test_every_table_text_that_posixpath_expandvars_changes_is_refused(monkeypatch, text):
    monkeypatch.setenv(NAME, "value")
    monkeypatch.setenv("a b", "value")  # an environment name can hold a space; Hermes expands ${a b} then
    assert posixpath.expandvars(text) != text  # the row is one that Hermes would change
    assert VARIABLE_REFERENCE.search(text) is not None


@pytest.mark.parametrize("text", NOT_REFERENCES)
def test_a_table_text_that_is_not_refused_is_left_alone_by_posixpath_expandvars(monkeypatch, text):
    monkeypatch.setenv(NAME, "value")
    monkeypatch.setenv("a b", "value")
    assert posixpath.expandvars(text) == text


@pytest.mark.parametrize("name", ["hx$GLXT1331_UNSET", "hx${GLXT1331_UNSET}"], ids=["variable", "braced-variable"])
def test_a_home_with_an_unset_variable_is_refused_with_one_line_and_exit_2(tmp_path, name):
    home = tmp_path / name
    write_home(home)
    proc = run_live(tmp_path, home, 60)
    assert proc.returncode == 2, proc.stdout
    assert proc.stdout.startswith(REFUSAL)
    assert len(proc.stdout.splitlines()) == 1
    assert "Traceback" not in proc.stderr


def test_a_variable_set_only_by_the_homes_env_file_is_refused_and_no_file_under_the_sub_home_is_opened(tmp_path):
    """``<T>/hd$NAME`` with NAME unset in the environment but set in the home's ``.env`` to ``sub``: Hermes would
    expand it to ``<T>/hdsub``, another install (here with a FIFO as a profile's config file, so a read could block).
    The check must refuse by the text and open no file under ``<T>`` (an ``open`` audit hook records every open)."""
    home = tmp_path / "hd$GLXT1331_NAME"
    write_home(home)
    (home / ".env").write_text("GLXT1331_NAME=sub\n", encoding="utf-8")
    fifo_dir = tmp_path / "hdsub" / "profiles" / "other"
    fifo_dir.mkdir(parents=True)
    os.mkfifo(fifo_dir / "config.yaml")
    proc, events = run_cli(tmp_path, str(home), "flag")
    out = proc.stdout.decode("utf-8")
    assert proc.returncode == 2, out
    assert out.startswith(REFUSAL)
    assert len(out.splitlines()) == 1
    assert under(tmp_path, events, "open") == []  # neither the home, nor hdsub, nor any config.yaml


def test_the_open_audit_hook_sees_a_file_opened_under_the_sub_home(tmp_path):
    """Control for the row above: the same run on the sub-home itself opens its config, and the hook records it."""
    sub = tmp_path / "hdsub"
    write_home(sub)
    _, events = run_cli(tmp_path, str(sub), "flag")
    assert any("hdsub" in e for e in under(tmp_path, events, "open")), events[-5:]
