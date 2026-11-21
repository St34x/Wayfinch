# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: the token layers of gen_tokens (T1.368a): aliases, ThemeTokens, reserved pairs, exit 2 negatives."""

import copy
import json
import re
from pathlib import Path
from typing import Any

import pytest
from gen_tokens import main, render
from protocol_model import CodegenError

ROOT = Path(__file__).resolve().parents[3]
REAL = json.loads((ROOT / "android/ui-tokens/tokens.json").read_text(encoding="utf-8"))
ROLE = {"themeable": False}


def _doc(radius: int = 12) -> dict[str, Any]:
    return {
        "$status": "placeholder",
        "space": {"phone": {"m": {"value": 16, "unit": "dp"}}},
        "shape": {"phone": {"m": {"value": radius, "unit": "dp"}}},
        "type": {"phone": {"family": {"value": "system"}}},
        "theme": {
            "color": {"surface": {"value": "#FFFFFF"}, "on_surface": {"value": "#000000"}},
            "radius": {"alias": "shape.phone.m"},
            "type": {"family": {"alias": "type.phone.family"}},
        },
        "safe_palette": {"critical": {"light": "#B3261E", "dark": "#FF8A80"}},
        "semantic": {
            "color": {"surface": {"alias": "theme.color.surface", "themeable": True}},
            "space": {"card": {"alias": "space.phone.m", **ROLE}},
            "radius": {
                "container": {"alias": "theme.radius", "themeable": True, "allowed": [0, 4, 8, 12, 16]},
                "nested": {"alias": "scale_step_below(radius.container)", "themeable": True},
            },
            "type": {"family": {"alias": "theme.type.family", "themeable": True, "allowed": ["system"]}},
            "reserved": {
                "status": {"critical": {"alias": "critical[mode]", **ROLE, "reserved": True}},
                "cue": {"listening": {"alias": "status.critical", **ROLE, "reserved": True}},
            },
        },
        "component": {"card": {"padding": {"alias": "space.card"}, "radius": {"alias": "radius.container"}}},
    }


def _fails(doc: dict[str, Any], path: str) -> str:
    with pytest.raises(CodegenError) as raised:
        render(doc)
    assert str(raised.value).startswith(path + ":"), str(raised.value)
    return str(raised.value)


def _edit(*keys: str, value: Any) -> dict[str, Any]:
    doc = _doc()
    node = doc
    for key in keys[:-1]:
        node = node[key]
    node[keys[-1]] = value
    return doc


def test_semantic_and_component_constants_carry_the_unit_of_their_primitive() -> None:
    text = render(_doc())
    assert "public const val CARD_DP: Int = 16" in text  # Space.CARD_DP next to the primitive Space.Phone
    assert re.search(r"public object Component \{\s+public object Card \{[^}]*PADDING_DP: Int = 16", text)
    assert "public const val CONTAINER_DP: Int = 12" in text
    assert 'public const val FAMILY: String = "system"' in text


@pytest.mark.parametrize(("container", "nested"), [(16, 12), (12, 8), (8, 4), (4, 0), (0, 0)])
def test_nested_radius_is_derived_from_the_container_step(container: int, nested: int) -> None:
    text = render(_doc(radius=container))
    assert f"public const val NESTED_DP: Int = {nested}" in text


def test_a_container_radius_off_the_scale_is_refused() -> None:
    _fails(_doc(radius=10), "semantic.radius.container")


def test_themeable_colours_are_theme_tokens_fields_and_never_constants() -> None:
    text = render(_doc())
    assert "public data class ThemeTokens(" in text
    assert "public val surface: Long = 0xFFFFFFFF," in text
    assert "public val radiusDp: Int = 12," in text
    assert 'public val typeFamily: String = "system",' in text
    assert "SURFACE:" not in text.replace("public val surface", "")


def test_reserved_roles_are_pairs_per_mode_and_no_theme_tokens_field() -> None:
    text = render(_doc())
    assert "public const val CRITICAL_LIGHT: Long = 0xFFB3261E" in text
    assert "public const val CRITICAL_DARK: Long = 0xFFFF8A80" in text
    assert "public const val LISTENING_LIGHT: Long = 0xFFB3261E" in text  # a cue aliases a status role
    fields = text.split("public data class ThemeTokens(")[1].split("\n)")[0]
    assert not re.search(r"(critical|listening|safe)", fields, re.IGNORECASE)


@pytest.mark.parametrize(
    ("doc", "path"),
    [
        (_edit("semantic", "space", "card", value={"alias": "space.phone.zz", **ROLE}), "semantic.space.card"),
        (_edit("component", "card", "padding", value={"alias": "space.nowhere"}), "component.card.padding"),
        (
            _edit("semantic", "reserved", "status", "critical", value={"alias": "critical[mode]x", **ROLE}),
            "semantic.reserved.status.critical",
        ),
    ],
)
def test_a_dangling_alias_names_its_key_path(doc: dict[str, Any], path: str) -> None:
    assert "dangling" in _fails(doc, path)


def test_an_alias_cycle_names_the_key_path() -> None:
    doc = _doc()
    doc["semantic"]["space"] |= {"a": {"alias": "space.b", **ROLE}, "b": {"alias": "space.a", **ROLE}}
    assert "cycle" in _fails(doc, "semantic.space.a")


def test_a_semantic_token_may_not_point_at_another_layer() -> None:
    doc = _edit("semantic", "space", "card", value={"alias": "component.card.padding", **ROLE})
    assert "layer" in _fails(doc, "semantic.space.card")
    doc = _edit("component", "card", "padding", value={"alias": "component.card.radius"})
    assert "layer" in _fails(doc, "component.card.padding")


def test_a_primitive_token_may_not_carry_an_alias() -> None:
    doc = _edit("space", "phone", "m", value={"alias": "space.phone.m", "unit": "dp"})
    _fails(doc, "space.phone.m")


def test_a_themeable_colour_with_a_value_instead_of_an_alias_is_refused() -> None:
    doc = _edit("semantic", "color", "surface", value={"value": "#123456", "themeable": True})
    assert "alias" in _fails(doc, "semantic.color.surface")


def test_a_reserved_role_in_theme_tokens_is_refused() -> None:
    doc = _edit(
        "semantic", "color", "critical", value={"alias": "theme.color.surface", "themeable": True, "reserved": True}
    )
    assert "reserved" in _fails(doc, "semantic.color.critical")


def test_a_semantic_name_that_collides_with_a_primitive_is_refused() -> None:
    doc = _edit("semantic", "space", "phone", value={"alias": "space.phone.m", **ROLE})
    assert "collides" in _fails(doc, "semantic.space.phone")


def test_exit_2_names_the_key_path_on_stderr(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    doc = copy.deepcopy(_doc())
    doc["component"]["card"]["padding"] = {"alias": "space.nowhere"}
    target = tmp_path / "android/ui-tokens/tokens.json"
    target.parent.mkdir(parents=True)
    target.write_text(json.dumps(doc), encoding="utf-8")
    assert main(["--root", str(tmp_path), "--out-dir", str(tmp_path / "out")]) == 2
    assert "component.card.padding: dangling alias" in capsys.readouterr().err


def test_the_real_tree_resolves_every_alias_and_keeps_the_decided_values() -> None:
    text = render(REAL)
    for expected in ("CONTAINER_DP: Int = 12", "NESTED_DP: Int = 8", "OVERLAY_DP: Int = 12", "MARGIN_DP: Int = 16"):
        assert f"public const val {expected}" in text
    assert "object Gutter" not in text and "X_FROM" not in text  # space.hud.gutter is removed; only gutter_gap stays
