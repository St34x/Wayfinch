# SPDX-License-Identifier: Apache-2.0
"""The security-scanner section of docs/dependencies.md against tools/security/pins.txt (check_ledger.py, T1.208e):
every planted drift exits 1 with a `file:line:` finding, a missing section exits 2, and a tree without pins.txt keeps
the gitleaks-only gate unchanged."""

import re
import subprocess
import sys
from pathlib import Path

import pytest

from test_check_ledger import LEDGER, REQS, SCAN, plant, replaced, run

OG_X, OG_A, OSV_X, OSV_A = "1" * 64, "2" * 64, "3" * 64, "4" * 64
PINS = f"""\
# SPDX-License-Identifier: Apache-2.0
# comment line, then one asset per line: tool version platform asset sha256
opengrep v1.2.3 linux_x64 og_x86 {OG_X}
opengrep v1.2.3 linux_arm64 og_arm {OG_A}
#
osv-scanner v4.5.6 linux_x64 osv_amd64 {OSV_X}
osv-scanner v4.5.6 linux_arm64 osv_arm64 {OSV_A}
"""
SECTION = f"""
## Security scanners

Downloaded by `make security-fetch`, not redistributed.

| Name | Version | Licence | Scope | Why | Alternative rejected |
|---|---|---|---|---|---|
| opengrep | v1.2.3 | LGPL-2.1 | dev | SAST | semgrep |
| osv-scanner | v4.5.6 | Apache-2.0 | dev | SCA | pip-audit |

| Tool | Platform | Asset | SHA-256 |
|---|---|---|---|
| opengrep | linux_x64 | `og_x86` | `{OG_X}` |
| opengrep | linux_arm64 | `og_arm` | `{OG_A}` |
| osv-scanner | linux_x64 | `osv_amd64` | `{OSV_X}` |
| osv-scanner | linux_arm64 | `osv_arm64` | `{OSV_A}` |
"""
WITH_SECTION = replaced(LEDGER, "\n## Licence exceptions", SECTION + "\n## Licence exceptions")


def planted(tmp_path: Path, *, pins: str = PINS, ledger: str = WITH_SECTION) -> Path:
    root = plant(tmp_path, REQS, ledger, SCAN)
    (root / "tools" / "security").mkdir()
    (root / "tools" / "security" / "pins.txt").write_text(pins, encoding="utf-8")
    return root


def test_a_ledger_equal_to_the_pins_passes_and_the_summary_names_the_scanners(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    rc, out, err = run(planted(tmp_path), capsys)
    assert (rc, err) == (0, "")
    assert "gitleaks 8.30.1 + 2 digests" in out
    assert "opengrep v1.2.3, osv-scanner v4.5.6 + 4 digests" in out


def test_a_tree_without_pins_txt_keeps_the_gitleaks_only_gate(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    rc, out, err = run(plant(tmp_path), capsys)
    assert (rc, err) == (0, "")
    assert "opengrep" not in out


@pytest.mark.parametrize(
    ("old", "new", "message"),
    [
        (
            "| opengrep | v1.2.3 | LGPL",
            "| opengrep | v1.2.4 | LGPL",
            "opengrep: version v1.2.4 in the ledger, v1.2.3 in tools/security/pins.txt:3",
        ),
        (f"`{OG_A}`", f"`{OSV_A}`", "opengrep linux_arm64: digest differs from tools/security/pins.txt:4"),
        (
            "`og_x86`",
            "`og_other`",
            "opengrep linux_x64: asset og_other in the ledger, og_x86 in tools/security/pins.txt:3",
        ),
    ],
)
def test_drift_between_the_section_and_pins_txt_fails_with_a_line(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], old: str, new: str, message: str
) -> None:
    rc, _, err = run(planted(tmp_path, ledger=replaced(WITH_SECTION, old, new)), capsys)
    assert rc == 1
    assert "docs/dependencies.md:" in err and message in err


def test_a_pinned_tool_without_a_row_fails(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    ledger = replaced(WITH_SECTION, "| osv-scanner | v4.5.6 | Apache-2.0 | dev | SCA | pip-audit |\n", "")
    rc, _, err = run(planted(tmp_path, ledger=ledger), capsys)
    assert rc == 1
    assert "tools/security/pins.txt:6: osv-scanner: no row in docs/dependencies.md (## Security scanners)" in err


def test_a_row_for_a_tool_that_is_not_pinned_fails(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    row = "| opengrep | v1.2.3 | LGPL-2.1 | dev | SAST | semgrep |\n"
    ledger = replaced(WITH_SECTION, row, row + "| trivy | v0.1 | Apache-2.0 | dev | x | y |\n")
    rc, _, err = run(planted(tmp_path, ledger=ledger), capsys)
    assert rc == 1 and "trivy: row without a pin in tools/security/pins.txt" in err


def test_a_pin_without_a_digest_row_fails_and_a_digest_row_without_a_pin_fails(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    row = f"| osv-scanner | linux_arm64 | `osv_arm64` | `{OSV_A}` |\n"
    rc, _, err = run(planted(tmp_path, ledger=replaced(WITH_SECTION, row, "")), capsys)
    assert (
        rc == 1
        and "tools/security/pins.txt:7: osv-scanner linux_arm64: digest missing from docs/dependencies.md" in err
    )
    extra = row.replace("linux_arm64", "darwin_arm64")
    (tmp_path / "b").mkdir()
    rc, _, err = run(planted(tmp_path / "b", ledger=replaced(WITH_SECTION, row, row + extra)), capsys)
    assert rc == 1 and "osv-scanner darwin_arm64: platform not pinned in tools/security/pins.txt" in err


def test_a_duplicate_row_fails(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    row = "| opengrep | v1.2.3 | LGPL-2.1 | dev | SAST | semgrep |\n"
    rc, _, err = run(planted(tmp_path, ledger=replaced(WITH_SECTION, row, row + row)), capsys)
    assert rc == 1 and "opengrep: duplicate row (first at line" in err


def test_two_versions_of_one_tool_in_pins_txt_fail(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    pins = replaced(PINS, "opengrep v1.2.3 linux_arm64", "opengrep v1.2.9 linux_arm64")
    rc, _, err = run(planted(tmp_path, pins=pins), capsys)
    assert rc == 1 and "tools/security/pins.txt:4: opengrep: version v1.2.9 differs from v1.2.3 on line 3" in err


@pytest.mark.parametrize(
    "pins",
    ["opengrep v1.2.3 linux_x64 only_four_fields\n", PINS + "opengrep v1.2.3 linux_x64 og_x86 " + OG_X + "\n", ""],
)
def test_an_unreadable_pins_txt_cannot_be_checked(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], pins: str
) -> None:
    rc, _, err = run(planted(tmp_path, pins=pins), capsys)
    assert rc == 2 and "cannot check" in err and "tools/security/pins.txt" in err


def test_pins_txt_without_a_section_cannot_be_checked(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    rc, _, err = run(planted(tmp_path, ledger=LEDGER), capsys)
    assert rc == 2 and "section '## Security scanners' not found" in err


def test_the_real_ledger_section_states_what_the_dependency_audit_does_not_scan() -> None:
    text = (Path(__file__).resolve().parents[3] / "docs" / "dependencies.md").read_text(encoding="utf-8")
    section = text.split("## Security scanners", 1)[1].split("\n## ", 1)[0]
    assert "constraints-bf0203a.txt" in section and "gradle.lockfile" in section and "not scanned" in section


def test_the_real_ledger_section_equals_the_real_pins() -> None:
    root = Path(__file__).resolve().parents[3]
    result = subprocess.run(
        [sys.executable, str(root / "tools" / "quality" / "check_ledger.py"), "--root", str(root)],
        capture_output=True,
        text=True,
        check=False,
    )
    assert (result.returncode, result.stderr) == (0, "")
    assert re.search(r"scanners opengrep v[\d.]+, osv-scanner v[\d.]+ \+ 4 digests", result.stdout), result.stdout
