# SPDX-License-Identifier: Apache-2.0
"""More shapes of rule (e) of tools/quality/check_hygiene.py: a release signing value set in a tracked file (T1.59).

Names and values are assembled at run time (random throwaway values), so this file holds no assignment itself.
"""

import importlib.util
import secrets
from pathlib import Path
from types import ModuleType

import pytest

SCRIPT = Path(__file__).resolve().parents[1] / "check_hygiene.py"


def _load() -> ModuleType:
    spec = importlib.util.spec_from_file_location("check_hygiene_signing_forms_mod", SCRIPT)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


hy = _load()
REL = "RELEASE" + "_"
STORE_PASSWORD = REL + "STORE_PASSWORD"
KEY_PASSWORD = REL + "KEY_PASSWORD"
NAMES_ONLY = "android/gradle.properties"
VALUE = "throwaway-" + secrets.token_hex(8)


@pytest.mark.parametrize(
    ("path", "line", "name"),
    [
        ("tools/ci.sh", f"./gradlew -P{KEY_PASSWORD}={VALUE} assembleRelease", KEY_PASSWORD),
        ("tools/ci.sh", f"ORG_GRADLE_PROJECT_{STORE_PASSWORD}={VALUE} ./gradlew assembleRelease", STORE_PASSWORD),
        ("deploy/app.env", f'{KEY_PASSWORD}="{VALUE}"', KEY_PASSWORD),
        ("tools/sign.cmd", f"set {STORE_PASSWORD}={VALUE}", STORE_PASSWORD),
        ("android/app/gradle.properties", f"{KEY_PASSWORD}={VALUE}\r", KEY_PASSWORD),
        ("android/app/gradle.properties", f"{STORE_PASSWORD}=\\", STORE_PASSWORD),
        ("tools/sign.sh", f"{KEY_PASSWORD}:{VALUE}", KEY_PASSWORD),
    ],
)
def test_other_shapes_of_a_set_signing_value_fail_without_showing_it(path: str, line: str, name: str) -> None:
    findings = hy.signing_value_findings(path, f"ok=1\n{line}\n")
    assert len(findings) == 1, findings
    assert findings[0].startswith(f"{path}:2: sets {name} "), findings
    assert VALUE not in findings[0]


def test_a_value_set_in_a_build_script_is_a_finding_on_its_own_line() -> None:
    text = f'plugins {{ }}\nval a = 1\nval b = "{KEY_PASSWORD}={VALUE}"\n'
    findings = hy.signing_value_findings("android/app/build.gradle.kts", text)
    assert [f.split(":")[1] for f in findings] == ["3"], findings


@pytest.mark.xfail(
    strict=True, reason="rule (e) wants NAME then = or : directly: a quoted name (review I-1) is not seen"
)
@pytest.mark.parametrize(
    "line",
    [
        f'extra["x"] = mapOf("{KEY_PASSWORD}" to "{VALUE}")',
        f'    environment("{STORE_PASSWORD}", "{VALUE}")',
        f'System.setProperty("{KEY_PASSWORD}", "{VALUE}")',
    ],
)
def test_a_quoted_name_with_its_value_in_a_build_script_is_flagged(line: str) -> None:
    assert hy.signing_value_findings("android/app/build.gradle.kts", line + "\n") != []


def test_the_names_only_file_refuses_a_name_after_an_indented_comment_marker_only() -> None:
    commented = f"   # {KEY_PASSWORD} is read from ~/.gradle/gradle.properties\n"
    assert hy.signing_value_findings(NAMES_ONLY, commented) == []
    uncommented = f"appId=a.b # {KEY_PASSWORD}\n"
    assert len(hy.signing_value_findings(NAMES_ONLY, uncommented)) == 1


@pytest.mark.xfail(strict=True, reason="rule (e) reads one line at a time: a value on the next line is not seen")
def test_a_value_on_the_line_after_the_name_is_flagged() -> None:
    text = f"{KEY_PASSWORD}:\n  {VALUE}\n"
    assert hy.signing_value_findings("ci/release.yml", text) != []
