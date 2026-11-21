# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: every phone token group is themeable (schema of the real tokens.json), the fixed tokens are not, the
two tokens.json copies agree, and the generator refuses planted faults with the key path."""

import copy
import json
import re
from pathlib import Path
from typing import Any

import pytest
from gen_tokens import OUTPUT, TOKENS, main, render
from protocol_model import CodegenError
from token_layers import FIXED_TOKENS

_ROOT = Path(__file__).resolve().parents[3]
_REAL: dict[str, Any] = json.loads((_ROOT / TOKENS).read_text(encoding="utf-8"))
_TEAM_COPY = _ROOT / ("." + "team") / "ui" / "tokens.json"  # the private design copy; absent in an export
_PROSE = ("note", "source", "$description", "$source")
_FIELD = re.compile(r"^    public val (\w+): (Long|Int|String) = (.+),$", re.MULTILINE)
_TOKENS_KT = (_ROOT / OUTPUT).read_text(encoding="utf-8")
Path_ = tuple[str, ...]
Leaves = list[tuple[Path_, dict[str, Any]]]


def _leaves(node: Any, path: Path_) -> Leaves:
    if "alias" in node or "value" in node:
        return [(path, node)]
    return [leaf for key, child in sorted(node.items()) for leaf in _leaves(child, (*path, key))]


def _phone_leaves() -> Leaves:
    return [
        leaf
        for layer in ("semantic", "component")
        for leaf in _leaves(_REAL[layer], (layer,))
        if leaf[0][:2] not in (("semantic", "hud"), ("semantic", "reserved")) and not leaf[1].get("reserved")
    ]


def _fields() -> dict[str, tuple[str, str]]:
    block = _TOKENS_KT.split("public data class ThemeTokens(")[1]
    return {name: (kind, literal) for name, kind, literal in _FIELD.findall(block)}


def _strip(node: Any) -> Any:
    if isinstance(node, dict):
        return {key: _strip(child) for key, child in node.items() if key not in _PROSE}
    return node


def _at(doc: dict[str, Any], dotted: str) -> Any:
    node: Any = doc
    for key in dotted.split("."):
        node = node[key]
    return node


def _plant(tmp_path: Path, *edits: tuple[str, Any]) -> int:
    doc = copy.deepcopy(_REAL)
    for dotted, value in edits:
        parent, _, last = dotted.rpartition(".")
        _at(doc, parent)[last] = value
    target = tmp_path / TOKENS
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(doc), encoding="utf-8")
    return main(["--root", str(tmp_path), "--out-dir", str(tmp_path / "out")])


def _refused(tmp_path: Path, capsys: pytest.CaptureFixture[str], path: str, word: str, *edits: tuple[str, Any]) -> None:
    code = _plant(tmp_path, *edits)
    err = capsys.readouterr().err
    assert code == 2, err
    assert err.startswith(f"gen_tokens: {TOKENS.as_posix()}: {path}: "), err
    assert word in err, err
    assert not (tmp_path / "out").exists()


def test_every_phone_leaf_is_themeable_with_a_bound_or_fixed() -> None:
    leaves = _phone_leaves()
    assert len(leaves) > 80
    for path, leaf in leaves:
        dotted = ".".join(path)
        if path in FIXED_TOKENS:
            assert "themeable" not in leaf, dotted
        else:
            assert leaf.get("themeable") is True, dotted
            assert "allowed" in leaf, dotted


def test_the_fixed_tokens_are_the_touch_floor_and_the_safe_surface_corner_and_outline() -> None:
    assert FIXED_TOKENS == (
        ("semantic", "size", "touch_min"),
        ("semantic", "radius", "safe"),
        ("semantic", "stroke", "safe"),
    )
    hud = _leaves(_REAL["semantic"]["hud"], ("semantic", "hud"))
    reserved = _leaves(_REAL["semantic"]["reserved"], ("semantic", "reserved"))
    assert len(hud) == 5 and len(reserved) == 11
    assert all("themeable" not in leaf for _path, leaf in hud + reserved)


def test_theme_tokens_has_one_field_per_themeable_leaf_with_todays_value_as_default() -> None:
    themeable = [path for path, leaf in _phone_leaves() if leaf.get("themeable") is True]
    fields = _fields()
    assert len(fields) == len(themeable) == 86
    assert fields["iconSetId"] == ("String", '"pixel_v6"')
    assert fields["radiusDp"] == ("Int", "12")
    assert fields["typeFamily"] == ("String", '"system"')
    assert fields["surface"] == ("Long", "0xFFFFFFFF")


@pytest.mark.parametrize(
    "name",
    [
        "surface",
        "sliderFill",
        "spaceCardDp",
        "sizeIconDp",
        "radiusNestedDp",
        "strokeFocusDp",
        "typeTitleSp",
        "typeBodyLineSp",
        "typeWeightMedium",
        "typeFamily",
        "elevationDialogDp",
        "opacityDisabledPercent",
        "motionSnackbarMs",
        "iconSetId",
        "componentButtonHeightDp",
        "componentTileColumnMinDp",
        "componentBubbleMaxSharePercent",
        "componentSwitchTrackWDp",
    ],
)
def test_every_phone_group_has_a_theme_field(name: str) -> None:
    assert name in _fields()


def test_no_fixed_token_has_a_theme_field() -> None:
    names = " ".join(_fields())
    for banned in ("touch", "Safe", "hud", "Hud", "ink", "status", "critical", "warning", "listening"):
        assert banned not in names, banned


def test_the_new_literals_became_tokens_with_todays_values() -> None:
    size = _REAL["size"]["phone"]
    assert size["column_min"]["value"] == 156
    assert _REAL["component"]["tile"]["column_min"]["alias"] == "size.phone.column_min"
    assert size["bubble_max_share"]["value"] == 80
    assert _REAL["component"]["bubble"]["max_share"]["alias"] == "size.phone.bubble_max_share"
    for name, value in (
        ("switch_track_w", 52),
        ("switch_track_h", 32),
        ("switch_thumb_on", 24),
        ("switch_thumb_off", 16),
    ):
        assert size[name]["value"] == value
    assert _REAL["type"]["phone"]["weight_regular"]["value"] == 400
    assert _REAL["type"]["phone"]["weight_medium"]["value"] == 500
    for expected in ("COLUMN_MIN_DP: Int = 156", "MAX_SHARE_PERCENT: Int = 80", "WEIGHT_MEDIUM: Int = 500"):
        assert f"public const val {expected}" in _TOKENS_KT


def test_the_tile_switch_and_the_mirror_aspect_get_no_token() -> None:
    names = " ".join(".".join(path) for path, _leaf in _phone_leaves())
    assert "tile_switch" not in names and "switch.tile" not in names and "mini" not in names
    assert "aspect" not in json.dumps(_REAL).lower()


def test_both_tokens_json_copies_carry_the_same_keys_values_and_units() -> None:
    if not _TEAM_COPY.is_file():
        pytest.skip("the private design copy of tokens.json is not in this tree")
    assert _strip(json.loads(_TEAM_COPY.read_text(encoding="utf-8"))) == _strip(_REAL)


def test_the_real_tree_regenerates_and_is_fresh() -> None:
    assert main(["--root", str(_ROOT), "--check"]) == 0


@pytest.mark.parametrize(
    ("path", "word"),
    [
        ("semantic.hud.ink", "fixed token cannot be themeable"),
        ("semantic.reserved.safe.surface", "reserved token cannot be themeable"),
        ("semantic.size.touch_min", "fixed token cannot be themeable"),
        ("semantic.radius.safe", "fixed token cannot be themeable"),
        ("semantic.stroke.safe", "fixed token cannot be themeable"),
    ],
)
def test_a_planted_themeable_on_a_fixed_token_exits_2_with_its_key_path(
    path: str, word: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    _refused(tmp_path, capsys, path, word, (path, {**_at(_REAL, path), "themeable": True}))


def test_a_themeable_false_on_a_fixed_token_is_refused_by_the_real_file_rule(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    leaf = {**_REAL["semantic"]["size"]["touch_min"], "themeable": False}
    _refused(tmp_path, capsys, "semantic.size.touch_min", "no themeable key", ("semantic.size.touch_min", leaf))


def test_a_phone_leaf_without_themeable_is_refused(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    _refused(
        tmp_path,
        capsys,
        "component.card.padding",
        "must carry themeable",
        ("component.card.padding", {"alias": "space.card"}),
    )


def test_a_themeable_leaf_without_a_bound_is_refused(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    leaf = {"alias": "space.card", "themeable": True}
    _refused(tmp_path, capsys, "component.card.padding", "needs an allowed bound", ("component.card.padding", leaf))


def test_a_value_outside_its_range_is_refused_with_the_key_path(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    _refused(
        tmp_path,
        capsys,
        "component.tile.column_min",
        "outside the allowed range 120..240",
        ("size.phone.column_min", {"value": 100, "unit": "dp"}),
    )


def test_a_colour_bound_refuses_a_value_that_is_no_colour(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    leaf = {**_REAL["component"]["card"]["padding"], "allowed": "colour"}
    _refused(tmp_path, capsys, "component.card.padding", "not an allowed colour", ("component.card.padding", leaf))


@pytest.mark.parametrize(
    "bound",
    [5, "fast", {"min": 1}, {"min": 5, "max": 1}, {"min": 1, "max": 2, "step": 1}, {"min": True, "max": 2}],
)
def test_a_malformed_allowed_bound_is_refused_with_a_key_path(
    bound: Any, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    leaf = {**_REAL["component"]["card"]["padding"], "allowed": bound}
    code = _plant(tmp_path, ("component.card.padding", leaf))
    err = capsys.readouterr().err
    assert code == 2 and "component.card.padding" in err and "Traceback" not in err, err


def test_a_themeable_flag_that_is_not_a_boolean_is_refused(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    leaf = {**_REAL["component"]["card"]["padding"], "themeable": "yes"}
    _refused(tmp_path, capsys, "component.card.padding.themeable", "true or false", ("component.card.padding", leaf))


def test_two_themeable_tokens_may_not_share_a_field_name() -> None:
    doc = copy.deepcopy(_REAL)
    doc["semantic"]["type_title"] = {"alias": "type.phone.title", "themeable": True, "allowed": {"min": 16, "max": 40}}
    with pytest.raises(CodegenError) as raised:
        render(doc)
    assert str(raised.value).startswith("semantic.type_title: ") and "already taken" in str(raised.value)


def test_a_component_leaf_is_a_field_named_after_its_path_only_while_it_is_themeable() -> None:
    doc = copy.deepcopy(_REAL)
    assert "componentCardPaddingDp" in render(doc)
    doc["component"]["card"]["padding"]["themeable"] = False
    assert "componentCardPaddingDp" not in render(doc)
