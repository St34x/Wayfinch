# SPDX-License-Identifier: Apache-2.0
"""A test seam for "no repository above this directory". common._git drops every GIT_* variable, so a test cannot set
GIT_CEILING_DIRECTORIES in its own environment any more; it swaps in a git wrapper that sets the ceiling itself."""

import shlex
import shutil
import stat
from pathlib import Path

import common
import pytest


def ceiling_git(tmp_path: Path, monkeypatch: pytest.MonkeyPatch, ceiling: Path) -> None:
    """Make common run git with GIT_CEILING_DIRECTORIES=<ceiling>: no repository at or above `ceiling` answers."""
    real = shutil.which("git", path=common.SAFE_PATH)
    assert real is not None
    wrapper = tmp_path / "ceiling-bin" / "git"
    wrapper.parent.mkdir(exist_ok=True)
    text = f'#!/bin/sh\nGIT_CEILING_DIRECTORIES={shlex.quote(str(ceiling))} exec {shlex.quote(real)} "$@"\n'
    wrapper.write_text(text, encoding="utf-8")
    wrapper.chmod(stat.S_IRWXU)
    monkeypatch.setattr(common, "_git_program", lambda: str(wrapper))
