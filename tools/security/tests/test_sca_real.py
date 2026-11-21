# SPDX-License-Identifier: Apache-2.0
"""sca.run with the real, pinned osv-scanner and the fetched database (from .local/tools): a planted pin with a known
CRITICAL advisory, a hash-pinned file with a clean pin, and the real tree. The database date is read from its manifest,
so these tests do not age out; the age rules are tested with a stub in test_sca_db.py."""

import re
import subprocess
from datetime import date, timedelta
from pathlib import Path

import common
import pytest
import real_tools
import sca

pytestmark = pytest.mark.usefixtures("real_sca_tools")  # skip, or fail under SCA_REAL_REQUIRED=1, without the tools


@pytest.fixture
def real_sca_tools() -> None:
    real_tools.require()


DB = common.tools_dir(common.REPO) / "osv-db"


def fetched_day() -> date:
    text = (DB / "manifest.txt").read_text(encoding="utf-8")
    return date.fromisoformat(re.search(r"^fetched_utc=(\d{4}-\d\d-\d\d)", text, re.M).group(1))  # type: ignore[union-attr]


def make_repo(tmp: Path, files: dict[str, str]) -> Path:
    repo = tmp / "repo"
    repo.mkdir()
    subprocess.run(["git", "-C", str(repo), "init", "-q"], check=True)
    for name, text in files.items():
        (repo / name).write_text(text, encoding="utf-8")
    subprocess.run(["git", "-C", str(repo), "add", "-A"], check=True)
    return repo


def config(tmp: Path) -> sca.Config:
    empty = tmp / "triage.toml"
    empty.write_text("", encoding="utf-8")
    return sca.Config(empty, DB, timeout=120)


def test_a_pin_with_a_known_critical_advisory_exits_1_and_names_it(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    repo = make_repo(tmp_path, {"requirements.txt": "pyyaml==5.3.1 \\\n    --hash=sha256:" + "ab" * 32 + "\n"})
    assert sca.run(repo, config(tmp_path), fetched_day() + timedelta(days=1)) == 1
    out = capsys.readouterr().out
    assert "FAIL 9.8 PYSEC-2021-142 pyyaml==5.3.1 requirements.txt" in out
    assert 'package = "pyyaml==5.3.1"' in out


def test_a_clean_pin_is_exit_0_with_the_package_counted(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    repo = make_repo(tmp_path, {"requirements.txt": "pyyaml==6.0.3\n", "notes.txt": "x\n"})
    assert sca.run(repo, config(tmp_path), fetched_day() + timedelta(days=1)) == 0
    assert "1 package(s)" in capsys.readouterr().out


def test_the_real_tree_is_scanned_with_every_pin_counted(capsys: pytest.CaptureFixture[str]) -> None:
    pins = len(
        re.findall(
            r"^[A-Za-z0-9][A-Za-z0-9._-]*==", (common.REPO / "requirements-dev.txt").read_text(encoding="utf-8"), re.M
        )
    )
    code = sca.run(common.REPO, sca.Config(sca.HERE / "triage.toml", DB), fetched_day() + timedelta(days=1))
    out = capsys.readouterr().out
    assert code in (0, 1), out
    assert f"requirements-dev.txt: {pins} package(s)" in out
