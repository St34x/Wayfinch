# SPDX-License-Identifier: Apache-2.0
"""Tests of tools/quality/ui_literal_rules.py: every rule fails on its planted violation, every control passes."""

import _gate_path  # noqa: F401 - puts tools/quality on sys.path
import pytest
from check_ui_literals import check_file
from ui_literal_rules import Roles, kotlin_findings, xml_findings
from ui_literals_cases import CONTROLS, NEGATIVES, ROLES

ROLE_SET = Roles(ROLES)


def findings(path: str, text: str) -> list[tuple[int, str, str]]:
    return check_file(path, text, ROLE_SET)


@pytest.mark.parametrize(("case", "path", "text", "rule"), NEGATIVES, ids=[n[0] for n in NEGATIVES])
def test_planted_violation_is_found(case: str, path: str, text: str, rule: str) -> None:
    assert rule in {f[1] for f in findings(path, text)}, case


@pytest.mark.parametrize(("case", "path", "text"), CONTROLS, ids=[c[0] for c in CONTROLS])
def test_control_has_no_finding(case: str, path: str, text: str) -> None:
    assert findings(path, text) == [], case


def test_finding_carries_the_line_of_the_literal() -> None:
    text = "val a = 1\n// note\nval m = Modifier.padding(16.dp)\n"
    assert [f[0] for f in findings("android/shell/src/main/kotlin/A.kt", text)] == [3]


def test_literal_in_template_code_is_found_but_not_the_string_around_it() -> None:
    text = 'val s = "16.dp ${Modifier.padding(8.dp)} 4.dp"\n'
    assert [f[0] for f in kotlin_findings(text, ROLE_SET)] == [1]
    assert len(kotlin_findings(text, ROLE_SET)) == 1


def test_adapter_is_exempt_from_the_literal_rules_only() -> None:
    adapter = "android/shell/src/main/kotlin/app/hudcompanion/shell/TokenAdapter.kt"
    assert findings(adapter, "fun f() = Color(0xFF112233)\nval a = 16.dp\n") == []
    assert [f[1] for f in findings(adapter, "val c = Reserved.Safe.SURFACE_LIGHT\n")] == ["reserved-role"]


def test_safe_composables_may_name_reserved_roles_but_not_use_literals() -> None:
    safe = "android/shell/src/main/kotlin/app/hudcompanion/shell/SafeSurface.kt"
    cue = "android/shell/src/main/kotlin/app/hudcompanion/shell/Cue.kt"
    text = 'val c = Reserved.Safe.SURFACE_LIGHT\nval s = "safe.surface"\nval e = theme.statusCritical\n'
    assert findings(safe, text) == [] and findings(cue, text) == []
    assert [f[1] for f in findings(cue, text + "val m = 16.dp\n")] == ["dp-sp-literal"]


def test_same_names_elsewhere_are_not_safe_composables() -> None:
    text = "val c = Reserved.Safe.SURFACE_LIGHT\n"
    for path in (
        "android/modules/notes/src/main/kotlin/Cue.kt",
        "android/shell/src/main/kotlin/app/hudcompanion/shell/SafeSurfaceHelper.kt",
    ):
        assert "reserved-role" in {f[1] for f in findings(path, text)}, path


def test_a_marker_never_exempts_a_reserved_role() -> None:
    text = "val c = Reserved.Safe.SURFACE_LIGHT // ui-literal-ok: because\n"
    assert [f[1] for f in findings("android/shell/src/main/kotlin/A.kt", text)] == ["reserved-role"]


def test_xml_marker_exempts_only_its_line() -> None:
    text = '<a b="12dp"/> <!-- ui-literal-ok: legacy -->\n<a b="8dp"/>\n'
    assert [(f[0], f[1]) for f in xml_findings("android/app/src/main/res/values/d.xml", text, ROLE_SET)] == [
        (2, "xml-dimen")
    ]


def test_roles_spellings() -> None:
    assert "safesurface" in ROLE_SET.tokens and "cuelinkok" in ROLE_SET.tokens
    assert ROLE_SET.in_text.search("x safe_surface y") and not ROLE_SET.in_text.search("my.safe.surface")


def test_the_reserved_role_list_is_the_eleven_roles_of_the_design_rule() -> None:
    assert len(ROLES) == 11 and len(set(ROLES)) == 11
