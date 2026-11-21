# SPDX-License-Identifier: Apache-2.0
"""Rule (e) of tools/quality/check_hygiene.py: no release signing value in a tracked file (T1.59).

A `RELEASE_STORE...` / `RELEASE_KEY...` name followed by `=` or `:` and a value fails in any tracked text file outside
the private team folder; in the build's tracked `android/gradle.properties` the names may only appear in comments.
Names and values are assembled at run time (random throwaway values), so this file holds no assignment itself.
"""

import importlib.util
import os
import secrets
import subprocess
import sys
from pathlib import Path
from types import ModuleType

import pytest

SCRIPT = Path(__file__).resolve().parents[1] / "check_hygiene.py"


def _load() -> ModuleType:
    spec = importlib.util.spec_from_file_location("check_hygiene_signing_mod", SCRIPT)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


hy = _load()
REL = "RELEASE" + "_"
STORE_FILE = REL + "STORE_FILE"
STORE_PASSWORD = REL + "STORE_PASSWORD"
KEY_ALIAS = REL + "KEY_ALIAS"
KEY_PASSWORD = REL + "KEY_PASSWORD"
NAMES_ONLY = "android/gradle.properties"
VALUE = "throwaway-" + secrets.token_hex(8)

PLANTED = [
    ("android/app/gradle.properties", f"{KEY_PASSWORD}={VALUE}", KEY_PASSWORD),
    ("android/app/gradle.properties", f"{STORE_PASSWORD} : {VALUE}", STORE_PASSWORD),
    ("tools/sign.sh", f"export {STORE_PASSWORD}='{VALUE}'", STORE_PASSWORD),
    ("tools/sign.sh", f"{KEY_ALIAS}=upload ./gradlew assembleRelease", KEY_ALIAS),
    ("android/app/build.gradle.kts", f'val x = "{KEY_PASSWORD} = {VALUE}"', KEY_PASSWORD),
    ("ci/release.yml", f"  {STORE_FILE}: /k/{VALUE}.jks", STORE_FILE),
    ("docs/building-android.md", f"    {KEY_PASSWORD}={VALUE}", KEY_PASSWORD),
    ("tools/sign.py", f"# {STORE_PASSWORD}={VALUE}", STORE_PASSWORD),
    ("tools/sign.sh", f'{KEY_PASSWORD}="$PASS"', KEY_PASSWORD),
    (NAMES_ONLY, f"{KEY_PASSWORD}={VALUE}", KEY_PASSWORD),
    (NAMES_ONLY, f"# {KEY_PASSWORD}={VALUE}", KEY_PASSWORD),
    (NAMES_ONLY, f"{KEY_PASSWORD}=", KEY_PASSWORD),
    (NAMES_ONLY, f"  {STORE_FILE}", STORE_FILE),
]


@pytest.mark.parametrize(("path", "line", "name"), PLANTED)
def test_planted_signing_value_fails_without_showing_it(path: str, line: str, name: str) -> None:
    findings = hy.signing_value_findings(path, f"ok=1\n{line}\n")
    assert len(findings) == 1, findings
    assert findings[0].startswith(f"{path}:2: sets {name} "), findings
    assert VALUE not in findings[0] and "upload" not in findings[0]


def test_two_assignments_on_one_line_are_two_findings() -> None:
    line = f"{STORE_PASSWORD}={VALUE} {KEY_PASSWORD}={VALUE}"
    findings = hy.signing_value_findings("tools/sign.sh", line + "\n")
    assert [f.split(" ")[2] for f in findings] == [STORE_PASSWORD, KEY_PASSWORD], findings


@pytest.mark.parametrize(
    ("path", "line"),
    [
        ("docs/building-android.md", f"Four names, all or none: `{STORE_FILE}` (the key file), `{KEY_ALIAS}`."),
        ("docs/building-android.md", "In your own `~/.gradle/gradle.properties`, one `NAME=value` line each."),
        ("android/gradle/release-signing.gradle.kts", f'    listOf("{STORE_FILE}", "{STORE_PASSWORD}")'),
        ("tools/sign.sh", f"{KEY_PASSWORD}="),
        ("tools/sign.sh", f'gradle -Pa="${KEY_PASSWORD}" {REL}NOTES=x {REL}STORE'),
        ("Makefile", f"\t@echo signed only with all four {REL}* values"),
        (NAMES_ONLY, f"# Release signing: {STORE_FILE}, {STORE_PASSWORD}, {KEY_ALIAS} and {KEY_PASSWORD}"),
        (NAMES_ONLY, f"! {KEY_ALIAS} only in ~/.gradle/gradle.properties"),
        (NAMES_ONLY, "appId=app.example.id"),
    ],
)
def test_names_without_a_value_pass(path: str, line: str) -> None:
    assert hy.signing_value_findings(path, line + "\n") == []


def _git(repo: Path, *args: str) -> None:
    env = dict(
        os.environ, GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull, GIT_CEILING_DIRECTORIES=str(repo.parent)
    )
    subprocess.run(["git", *args], cwd=repo, env=env, check=True)


def _write(repo: Path, path: str, text: str) -> None:
    (repo / path).parent.mkdir(parents=True, exist_ok=True)
    (repo / path).write_text(text, encoding="utf-8")


def test_cli_flags_tracked_values_and_skips_the_team_folder(tmp_path: Path) -> None:
    repo = tmp_path / "repo"
    _write(repo, "docs/glossary.md", "# G\n\n| Term | Meaning |\n|---|---|\n| **a** | b |\n")
    _write(repo, NAMES_ONLY, f"# {KEY_PASSWORD} in ~/.gradle/gradle.properties only\nappId=a.b\n")
    _write(repo, "android/app/gradle.properties", f"{KEY_PASSWORD}={VALUE}\n")
    _write(repo, "tools/sign.sh", f"export {STORE_PASSWORD}={VALUE}\n")
    _write(repo, hy.PRIVATE_DIR + "notes.md", f"planted {KEY_ALIAS}={VALUE}\n")
    _write(repo, "untracked.sh", f"{KEY_ALIAS}={VALUE}\n")
    _git(repo, "init", "-q")
    _git(repo, "add", "docs", "android", "tools", hy.PRIVATE_DIR)
    done = subprocess.run([sys.executable, str(SCRIPT)], cwd=repo, capture_output=True, text=True, check=False)
    assert done.returncode == 1, (done.stdout, done.stderr)
    assert f"android/app/gradle.properties:1: sets {KEY_PASSWORD} " in done.stderr
    assert f"tools/sign.sh:1: sets {STORE_PASSWORD} " in done.stderr
    assert "2 finding(s)" in done.stderr and VALUE not in done.stderr + done.stdout


def test_the_real_tree_sets_no_signing_value() -> None:
    top = SCRIPT.parents[2]
    listed = subprocess.run(["git", "-C", str(top), "ls-files", "-z"], capture_output=True, text=True, check=True)
    names = [n for n in listed.stdout.split("\0") if n and not n.startswith(hy.PRIVATE_DIR)]
    assert NAMES_ONLY in names
    findings: list[str] = []
    for name in names:
        text = hy._read_text(top / name)  # the gate's own reader (skips symlinks and binary files)
        findings += [] if text is None else hy.signing_value_findings(name, text)
    assert findings == []
