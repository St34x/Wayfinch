# SPDX-License-Identifier: Apache-2.0
"""Tests of tools/quality/check_ui_literals.py as a program: scope, baseline ratchet, exit codes, the real tree."""

import json
import shutil
import subprocess
from pathlib import Path

import _gate_path
import pytest
from check_ui_literals import TOKENS, load_roles, main
from ui_literals_cases import KT, ROLES

REPO = _gate_path.QUALITY.parents[1]
GIT = shutil.which("git") or "git"
HEAD = "# SPDX-License-Identifier: Apache-2.0\n"


def make_repo(tmp_path: Path, files: dict[str, str], baseline: str = HEAD, roles: bool = True) -> Path:
    subprocess.run([GIT, "init", "-q", str(tmp_path)], check=True)
    if roles:
        groups: dict[str, dict[str, dict[str, bool]]] = {}
        for role in ROLES:
            group, name = role.split(".")
            groups.setdefault(group, {})[name] = {"reserved": True}
        files = {**files, TOKENS: json.dumps({"semantic": {"reserved": groups}})}
    files = {**files, "tools/quality/ui-literals-baseline.txt": baseline}
    for name, text in files.items():
        path = tmp_path / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    return tmp_path


def run(root: Path, capsys: pytest.CaptureFixture[str]) -> tuple[int, str, str]:
    code = main(["--root", str(root)])
    out = capsys.readouterr()
    return code, out.out, out.err


def test_clean_tree_passes(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    code, out, _ = run(make_repo(tmp_path, {KT: "val a = Modifier.padding(0.dp)\n"}), capsys)
    assert code == 0 and out.startswith("check-ui-literals: OK (1 files")


def test_finding_fails_with_path_line_and_rule(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    code, _, err = run(make_repo(tmp_path, {KT: "val a = 1\nval m = Modifier.padding(16.dp)\n"}), capsys)
    assert code == 1 and f"{KT}:2: dp-sp-literal:" in err and "FAILED (1 error(s))" in err


def test_new_untracked_files_are_scanned(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = make_repo(tmp_path, {KT: "val a = 1\n"})
    (root / "android/modules/notes/src/main/kotlin").mkdir(parents=True)
    (root / "android/modules/notes/src/main/kotlin/N.kt").write_text("val c = Color.Red\n", encoding="utf-8")
    code, _, err = run(root, capsys)
    assert code == 1 and "android/modules/notes/src/main/kotlin/N.kt:1: colour-named" in err


@pytest.mark.parametrize(
    "path",
    [
        "android/third_party/g2/src/main/kotlin/G.kt",
        "android/ui-tokens/src/main/kotlin/app/x/generated/Tokens.kt",
        "android/shell/src/test/kotlin/T.kt",
        "android/shell/src/androidTest/kotlin/T.kt",
        "android/shell/build/generated/B.kt",
        "tools/other/Screen.kt",
        "android/app/src/debug/test/kotlin/T.kt",
    ],
)
def test_out_of_scope_files_are_not_scanned(path: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = make_repo(tmp_path, {KT: "val a = 1\n", path: "val c = Color.Red\nval m = 16.dp\n"})
    assert run(root, capsys)[0] == 0


def test_baseline_allows_the_counted_findings_only(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    baseline = f"{HEAD}\n# T9.9\n{KT}::dp-sp-literal:2 # T9.9\n"
    two = "val a = 1.dp\nval b = 2.dp\n"
    assert run(make_repo(tmp_path / "ok", {KT: two}, baseline), capsys)[0] == 0
    grown = run(make_repo(tmp_path / "grown", {KT: two + "val c = 3.dp\n"}, baseline), capsys)
    assert grown[0] == 1 and "3 findings, baseline allows 2 (grew)" in grown[2]
    shrunk = run(make_repo(tmp_path / "shrunk", {KT: "val a = 1.dp\n"}, baseline), capsys)
    assert shrunk[0] == 1 and "lower the entry to 1" in shrunk[2]
    stale = run(make_repo(tmp_path / "stale", {KT: "val a = 1\n"}, baseline), capsys)
    assert stale[0] == 1 and "stale baseline entry" in stale[2]


def test_a_new_rule_in_a_baselined_file_is_a_finding(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    baseline = f"{HEAD}\n# T9.9\n{KT}::dp-sp-literal:1 # T9.9\n"
    code, _, err = run(make_repo(tmp_path, {KT: "val a = 1.dp\nval c = Color.Red\n"}, baseline), capsys)
    assert code == 1 and "colour-named" in err and "dp-sp-literal" not in err


@pytest.mark.parametrize("rule", ["reserved-role", "marker"])
def test_reserved_roles_and_markers_cannot_be_baselined(
    rule: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    source = "val c = Reserved.Safe.SURFACE_LIGHT\nval m = 1 // ui-literal-ok\n"
    baseline = f"{HEAD}\n# T9.9\n{KT}::{rule}:1 # T9.9\n"
    code, _, err = run(make_repo(tmp_path, {KT: source}, baseline), capsys)
    assert code == 1 and f"{rule}:" in err and "cannot be baselined" in err


@pytest.mark.parametrize("what", ["no-sources", "no-tokens", "no-roles", "bad-baseline", "no-baseline"])
def test_cannot_check_exits_2(what: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    files = {} if what == "no-sources" else {KT: "val a = 1\n"}
    root = make_repo(
        tmp_path, files, baseline="garbage line\n" if what == "bad-baseline" else HEAD, roles=what != "no-tokens"
    )
    if what == "no-roles":
        (root / TOKENS).write_text('{"semantic": {"reserved": {}}}', encoding="utf-8")
    if what == "no-baseline":
        (root / "tools/quality/ui-literals-baseline.txt").unlink()
    code, _, err = run(root, capsys)
    assert code == 2 and err.startswith("check-ui-literals: ")


def test_the_real_tree_passes_and_reads_the_real_scope(capsys: pytest.CaptureFixture[str]) -> None:
    code, out, err = run(REPO, capsys)
    assert code == 0, err
    scanned = int(out.split("(")[1].split(" files")[0])
    assert scanned > 50  # the phone sources and the resource XML, not an empty glob


def test_the_real_tree_roles_are_the_eleven_reserved_roles() -> None:
    assert set(load_roles(REPO).dotted) == set(ROLES)
