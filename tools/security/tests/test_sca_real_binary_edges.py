# SPDX-License-Identifier: Apache-2.0
"""sca.run with the real, pinned osv-scanner and the fetched database (QA T1.208d): a requirements file the scanner
reads differently from pip, a damaged database with a matching manifest hash, an osv-scanner.toml in the tree. The
database date comes from its manifest (`today` is passed in), so these tests do not age out."""

import hashlib
from datetime import timedelta
from pathlib import Path

import pytest
import real_tools
import sca

from test_sca_real import DB, config, fetched_day, make_repo

pytestmark = pytest.mark.usefixtures("real_sca_tools")  # skip, or fail under SCA_REAL_REQUIRED=1, without the tools


@pytest.fixture
def real_sca_tools() -> None:
    real_tools.require()


PLANT = "pyyaml==5.3.1"  # PYSEC-2021-142, CVSS 9.8 in the fetched database


def run(tmp: Path, text: str, name: str = "requirements.txt") -> int:
    repo = make_repo(tmp, {name: text})
    return sca.run(repo, config(tmp), fetched_day() + timedelta(days=1))


def test_an_osv_scanner_toml_in_the_tree_cannot_ignore_an_advisory(tmp_path: Path) -> None:
    toml = (
        '[[IgnoredVulns]]\nid = "PYSEC-2021-142"\nreason = "x"\n[[PackageOverrides]]\nname = "pyyaml"\nignore = true\n'
    )
    repo = make_repo(tmp_path, {"requirements.txt": PLANT + "\n", "osv-scanner.toml": toml})
    assert sca.run(repo, config(tmp_path), fetched_day() + timedelta(days=1)) == 1


@pytest.mark.parametrize(
    "text", [PLANT + "\r\n", PLANT, PLANT + " # note\n", PLANT + "\t\n", "PyYAML==5.3.1\n", "pyyaml[x]==5.3.1\n"]
)
def test_the_planted_pin_is_found_under_the_spellings_pip_accepts(tmp_path: Path, text: str) -> None:
    assert run(tmp_path, text) == 1


@pytest.mark.parametrize(
    "text",
    [
        "\ufeff" + PLANT + "\n",  # a BOM before the first pin
        PLANT + "\nrequests>=2\n",  # an unpinned line the scanner counts as a package
        "idna==3.7 \\\n    " + PLANT + "\n",  # a second pin glued to a continuation
        "pyyaml==5.3.*\n",  # QA F2: a wildcard cannot match an advisory
        "idna==3.7\npyyaml @ https://example.invalid/PyYAML-5.3.1.tar.gz\n",  # S208d-I1: a direct URL is skipped
        "idna==3.7\n-r other.txt\n",  # S208d-I1: an include is not followed
        "idna==3.7  # note\u2028" + PLANT + "\n",  # R1 H1: pip splits on U+2028, the scanner does not
    ],
)
def test_a_file_the_scanner_and_the_pin_parse_read_differently_is_exit_2_not_exit_0(tmp_path: Path, text: str) -> None:
    assert run(tmp_path, text) == 2


@pytest.mark.parametrize(
    "text",
    [
        PLANT + " ; sys_platform == 'linux'\n",  # QA F1 / REV B1: a marker holds `==`
        PLANT + "  # was pyyaml==5.3.0\n",
        "# " + PLANT + "\n" + PLANT + "\n",
        PLANT + "\n" + PLANT + "\n",  # the same pin twice is one pair
    ],
)
def test_a_legal_line_holding_a_double_equals_still_reports_the_planted_pin(tmp_path: Path, text: str) -> None:
    assert run(tmp_path, text) == 1


def test_a_pin_in_a_comment_line_is_not_a_pin(tmp_path: Path) -> None:
    assert run(tmp_path, "# " + PLANT + "\nidna==3.7\n") == 0


def damaged_db(tmp: Path, content: bytes) -> Path:
    archive = tmp / "osv-db" / "osv-scanner" / "PyPI" / "all.zip"
    archive.parent.mkdir(parents=True)
    archive.write_bytes(content)
    manifest = (DB / "manifest.txt").read_text(encoding="utf-8").split("\n")
    lines = [f"sha256={hashlib.sha256(content).hexdigest()}" if x.startswith("sha256=") else x for x in manifest]
    (tmp / "osv-db" / "manifest.txt").write_text("\n".join(lines), encoding="utf-8")
    return tmp / "osv-db"


@pytest.mark.parametrize("content", [b"", b"garbage", b"PK\x03\x04" + b"\x00" * 30])
def test_a_database_that_matches_its_manifest_but_is_not_a_zip_is_exit_2_with_a_planted_pin(
    tmp_path: Path, content: bytes
) -> None:
    repo = make_repo(tmp_path, {"requirements.txt": PLANT + "\n"})
    empty = tmp_path / "triage.toml"
    empty.write_text("", encoding="utf-8")
    db = damaged_db(tmp_path, content)
    assert sca.run(repo, sca.Config(empty, db, timeout=120), fetched_day() + timedelta(days=1)) == 2
