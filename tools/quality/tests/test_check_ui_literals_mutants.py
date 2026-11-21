# SPDX-License-Identifier: Apache-2.0
"""Mutant checks of the no-literal gate: with one rule or the comment stripping removed, the fixtures notice.

Each test breaks one piece of ui_literal_rules.py in memory and asserts that the matching planted violation is no
longer found (or the matching control now fails), i.e. the fixtures of test_check_ui_literals_rules.py would go red.
"""

import re

import _gate_path  # noqa: F401 - puts tools/quality on sys.path
import check_ui_literals as gate
import pytest
import ui_literal_rules as rules
from check_ui_literals import check_file
from kotlin_lexer import Span
from ui_literals_cases import CONTROLS, NEGATIVES, ROLES

ROLE_SET = rules.Roles(ROLES)
NEVER = re.compile(r"(?!x)x")


def rules_found(case: str) -> set[str]:
    path, text = next((p, t) for c, p, t, _ in NEGATIVES if c == case)
    return {f[1] for f in check_file(path, text, ROLE_SET)}


def control_findings(case: str) -> list[tuple[int, str, str]]:
    path, text = next((p, t) for c, p, t in CONTROLS if c == case)
    return check_file(path, text, ROLE_SET)


def keep_comments(text: str, spans: list[Span]) -> str:
    kept = ("code", "comment")
    return "".join(
        text[s.start : s.end] if s.kind in kept else re.sub(r"[^\n]", " ", text[s.start : s.end]) for s in spans
    )


def keep_strings(text: str, spans: list[Span]) -> str:
    kept = ("code", "string")
    return "".join(
        text[s.start : s.end] if s.kind in kept else re.sub(r"[^\n]", " ", text[s.start : s.end]) for s in spans
    )


@pytest.mark.parametrize("case", ["line-comment", "block-comment", "nested-block-comment", "kdoc"])
def test_without_comment_stripping_the_comment_controls_fail(case: str, monkeypatch: pytest.MonkeyPatch) -> None:
    assert control_findings(case) == []
    monkeypatch.setattr(rules, "code_view", keep_comments)
    assert control_findings(case) != []


@pytest.mark.parametrize("case", ["string", "raw-string", "escaped-quote"])
def test_without_string_blanking_the_string_controls_fail(case: str, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(rules, "code_view", keep_strings)
    assert control_findings(case) != []


@pytest.mark.parametrize(
    ("case", "rule", "patterns"),
    [
        ("colour-hex", "colour-literal", ("_CALL",)),
        ("colour-named", "colour-named", ("_NAMED",)),
        ("font-family", "font-literal", ("_FONT_FAMILY",)),
        ("font-size-float", "font-literal", ("_FONT_SIZE",)),
        ("padding", "dp-sp-literal", ("_NUM_UNIT", "_SUM_UNIT", "_CALL")),
        ("rounded", "radius-literal", ("_CALL",)),
        ("xml-dimen", "xml-dimen", ("_XML_DIMEN",)),
        ("xml-colour", "xml-colour", ("_XML_HEX",)),
        ("view-px", "view-literal", ("_VIEW_CALL",)),
        ("view-corner-radius", "view-literal", ("_VIEW_PROP",)),
        ("view-const-dp", "view-literal", ("_UNIT_CONST",)),
        ("colour-hex-int", "colour-int", ("_HEX_INT",)),
        ("colour-parse", "colour-int", ("_COLOUR_FN",)),
        ("kit-textview", "kit-boundary", ("_KIT_CTOR",)),
        ("kit-material3", "kit-boundary", ("_MATERIAL3",)),
        ("kit-color-phone", "kit-boundary", ("_CHAIN",)),
        ("theme-Space-Phone.S_DP", "theme-bypass", ("_CHAIN",)),
    ],
)
def test_without_its_rule_the_negative_is_not_found(
    case: str, rule: str, patterns: tuple[str, ...], monkeypatch: pytest.MonkeyPatch
) -> None:
    assert rule in rules_found(case)
    for name in patterns:
        monkeypatch.setattr(rules, name, NEVER)
    assert rule not in rules_found(case)


def test_without_the_reserved_rule_the_reserved_negatives_are_not_found(monkeypatch: pytest.MonkeyPatch) -> None:
    assert "reserved-role" in rules_found("reserved-object")
    monkeypatch.setattr(rules, "reserved_findings", lambda *_args, **_kw: [])
    assert not {r for c in ("reserved-object", "reserved-field", "reserved-key") for r in rules_found(c)} & {
        "reserved-role"
    }


def test_without_the_marker_check_a_missing_reason_passes(monkeypatch: pytest.MonkeyPatch) -> None:
    assert "marker" in rules_found("marker-no-reason")
    monkeypatch.setattr(rules, "_MARKER", NEVER)
    assert "marker" not in rules_found("marker-no-reason")


@pytest.mark.parametrize(
    ("rule", "case"),
    [
        ("view-literal", "view-px"),
        ("colour-int", "colour-hex-int"),
        ("kit-boundary", "kit-textview"),
        ("theme-bypass", "theme-Space-Phone.S_DP"),
    ],
)
def test_with_a_view_rule_switched_off_its_planted_violation_is_not_found(
    rule: str, case: str, monkeypatch: pytest.MonkeyPatch
) -> None:
    assert rule in rules_found(case)
    monkeypatch.setattr(rules, "VIEW_RULES", tuple(name for name in rules.VIEW_RULES if name != rule))
    assert rule not in rules_found(case)


@pytest.mark.parametrize(
    ("case", "target", "name", "value"),
    [
        ("view-zero", rules, "is_zero", lambda _number: False),
        ("view-layout-weight-is-no-size", rules, "_top_level_args", lambda args: [args]),
        ("theme-touch-floor", rules, "FIXED_READS", ()),
        ("theme-hud-reads", rules, "THEMEABLE_GROUPS", rules.THEMEABLE_GROUPS | {"Hud"}),
        ("kit-widgets-inside-the-kit", gate, "KIT_DIR", "android/nowhere/"),
        ("kit-mirror-renderer-CopyDrawing", gate, "MIRROR_FILES", ()),
        ("kit-nr8-enroll/EnrollActivity", gate, "NR8_SCREENS", ()),
        ("theme-in-kit-style", gate, "THEME_READERS", ()),
        ("theme-in-the-theme-loader", gate, "THEME_READERS", ()),
        ("view-outside-the-phone-ui", gate, "UI_PATHS", re.compile(r"android/.+\.kt")),
    ],
)
def test_without_its_allowed_form_the_control_has_a_finding(
    case: str, target: object, name: str, value: object, monkeypatch: pytest.MonkeyPatch
) -> None:
    assert control_findings(case) == []
    monkeypatch.setattr(target, name, value)
    assert control_findings(case) != []
