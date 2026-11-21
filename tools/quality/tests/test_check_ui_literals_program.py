# SPDX-License-Identifier: Apache-2.0
"""The no-literal gate as a program: scope holes, fail-closed exits, odd files, the CLI over the real tree."""

import subprocess
import sys
from pathlib import Path

import _gate_path
import pytest
from check_ui_literals import main
from ui_literals_cases import KT

from test_check_ui_literals_tree import HEAD, make_repo, run

REPO = _gate_path.QUALITY.parents[1]
SCRIPT = _gate_path.QUALITY / "check_ui_literals.py"
MODULE_KT = "android/modules/notes/src/main/kotlin/app/x/Screen.kt"
SHELL_PKG = "android/shell/src/main/kotlin/app/hudcompanion/shell/"


def test_a_directory_that_is_not_a_git_tree_exits_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    (tmp_path / "tools/quality").mkdir(parents=True)
    (tmp_path / "tools/quality/ui-literals-baseline.txt").write_text(HEAD, encoding="utf-8")
    code, _, err = run(tmp_path, capsys)
    assert code == 2 and err.startswith("check-ui-literals: ")


def test_a_baseline_path_that_is_a_directory_exits_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = make_repo(tmp_path, {KT: "val a = 1\n"})
    assert main(["--root", str(root), "--baseline", str(root / "tools")]) == 2
    assert "cannot read" in capsys.readouterr().err


def test_an_empty_baseline_file_is_accepted_and_a_clean_tree_passes(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = make_repo(tmp_path, {KT: "val a = 1\n"}, baseline="")
    assert run(root, capsys)[0] == 0


@pytest.mark.parametrize("path", [MODULE_KT, "android/ui-tokens/src/main/kotlin/app/x/Mapper.kt", KT])
def test_every_in_scope_source_set_reports_a_literal(
    path: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = make_repo(
        tmp_path, {path: "val m = Modifier.padding(16.dp)\n", KT.replace("Screen", "Other"): "val a = 1\n"}
    )
    code, _, err = run(root, capsys)
    assert code == 1 and f"{path}:1: dp-sp-literal" in err


def test_module_resource_xml_is_scanned(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    path = "android/modules/notes/src/main/res/values/dimens.xml"
    root = make_repo(tmp_path, {KT: "val a = 1\n", path: '<resources><dimen name="x">12dp</dimen></resources>\n'})
    code, _, err = run(root, capsys)
    assert code == 1 and f"{path}:1: xml-dimen" in err


def test_a_file_that_is_not_utf8_does_not_crash_and_still_reports(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = make_repo(tmp_path, {KT: "val a = 1\n"})
    (root / (SHELL_PKG + "Bad.kt")).write_bytes(b'val s = "\xff\xfe"\nval m = 16.dp\n')
    code, _, err = run(root, capsys)
    assert code == 1 and "Bad.kt:2: dp-sp-literal" in err


def test_an_empty_source_file_and_a_file_without_final_newline_are_fine(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    root = make_repo(tmp_path, {KT: "", SHELL_PKG + "Tail.kt": "val m = 16.dp"})
    code, _, err = run(root, capsys)
    assert code == 1 and "Tail.kt:1: dp-sp-literal" in err and f"{KT}:" not in err


def test_the_safe_composable_files_may_name_a_reserved_role_but_not_use_a_literal(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    safe = SHELL_PKG + "SafeSurface.kt"
    root = make_repo(tmp_path, {KT: "val a = 1\n", safe: "val c = Reserved.Safe.SURFACE_LIGHT\nval m = 16.dp\n"})
    code, _, err = run(root, capsys)
    assert code == 1 and f"{safe}:2: dp-sp-literal" in err and "reserved-role" not in err


def test_a_same_named_file_in_another_module_is_not_a_safe_composable(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    other = "android/modules/notes/src/main/kotlin/app/x/Cue.kt"
    root = make_repo(tmp_path, {KT: "val a = 1\n", other: "val c = Reserved.Safe.SURFACE_LIGHT\n"})
    code, _, err = run(root, capsys)
    assert code == 1 and f"{other}:1: reserved-role" in err


def test_the_generated_tokens_directory_is_exempt_from_every_rule(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    generated = "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated/Tokens.kt"
    text = "val c = Color(0xFF112233)\nval r = Reserved.Safe.SURFACE_LIGHT\nval m = 16.dp\n"
    assert run(make_repo(tmp_path, {KT: "val a = 1\n", generated: text}), capsys)[0] == 0


def test_a_package_named_build_is_scanned(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    path = SHELL_PKG + "build/Info.kt"
    root = make_repo(tmp_path, {KT: "val a = 1\n", path: "val m = 16.dp\n"})
    assert run(root, capsys)[0] == 1


def test_the_command_line_over_the_real_tree_from_a_subdirectory() -> None:
    done = subprocess.run(
        [sys.executable, str(SCRIPT)], cwd=REPO / "android", capture_output=True, text=True, check=False
    )
    assert done.returncode == 0, done.stderr
    assert done.stdout.startswith("check-ui-literals: OK (")


def test_the_real_tree_has_no_reserved_role_or_marker_finding_and_no_unreasoned_marker() -> None:
    done = subprocess.run(
        [sys.executable, str(SCRIPT), "--root", str(REPO)], capture_output=True, text=True, check=False
    )
    assert done.returncode == 0 and "reserved-role" not in done.stderr and "marker" not in done.stderr
