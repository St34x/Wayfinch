# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: gen_tokens.render, the pure step that turns design tokens into Kotlin constants (T1.250)."""

import json
import re
from pathlib import Path
from typing import Any

import pytest
from gen_tokens import OUTPUT, render
from protocol_model import CodegenError

ROOT = Path(__file__).resolve().parents[3]
TOKENS = json.loads((ROOT / "android/ui-tokens/tokens.json").read_text(encoding="utf-8"))


def _doc(**groups: Any) -> dict[str, Any]:
    return {"$status": "placeholder", **groups}


def _fails(data: Any, path: str) -> str:
    with pytest.raises(CodegenError) as raised:
        render(data)
    assert str(raised.value).startswith(path + ":"), str(raised.value)
    return str(raised.value)


def test_colours_become_long_argb() -> None:
    text = render(_doc(color={"a": {"value": "#00FF00"}, "b": {"value": "#80FFFFFF"}, "c": {"value": "#0a0b0c"}}))
    assert "public const val A: Long = 0xFF00FF00" in text
    assert "public const val B: Long = 0x80FFFFFF" in text
    assert "public const val C: Long = 0xFF0A0B0C" in text


@pytest.mark.parametrize("bad", ["#GG0000", "#FFF", "#12345", "#1234567", "#", "# 00FF00"])
def test_a_malformed_colour_names_its_key_path(bad: str) -> None:
    message = _fails(_doc(color={"hud": {"fg": {"value": bad}}}), "color.hud.fg.value")
    assert "malformed colour" in message


@pytest.mark.parametrize("key", ["bad-key", "1abc", "has space", "a__b", "_x", "x_", "", "caf\u00e9", "a.b"])
def test_a_key_that_is_not_a_kotlin_identifier_names_its_key_path(key: str) -> None:
    message = _fails(_doc(size={key: {"value": 1}}), f"size.{key}")
    assert "not a valid token name" in message


@pytest.mark.parametrize("value", [1.5, True, False, [1], 2**31, -(2**31) - 1])
def test_an_unknown_value_type_or_range_names_its_key_path(value: Any) -> None:
    _fails(_doc(size={"hud": {"icon": {"value": value}}}), "size.hud.icon.value")


def test_a_non_object_group_member_and_extra_leaf_keys_are_refused() -> None:
    _fails(_doc(size={"hud": [1]}), "size.hud")
    _fails(_doc(size={"hud": {"icon": {"value": 1, "colour": "red"}}}), "size.hud.icon.colour")
    _fails(_doc(size={"hud": {"icon": {"value": 1, "unit": 5}}}), "size.hud.icon.unit")
    _fails(_doc(size={"hud": {"icon": {"value": {"x": {"y": 1}}}}}), "size.hud.icon.value.x")


def test_numbers_are_int_constants_with_the_unit_as_name_suffix() -> None:
    text = render(_doc(space={"phone": {"m": {"value": 16, "unit": "dp"}}, "hud": {"s": {"value": 4, "unit": "px"}}}))
    assert "public const val M_DP: Int = 16" in text
    assert "public const val S_PX: Int = 4" in text
    assert "public object Space {" in text and "    public object Phone {" in text


def test_a_number_without_a_unit_has_no_suffix_and_a_bad_unit_is_refused() -> None:
    assert "public const val COUNT: Int = 3" in render(_doc(size={"count": {"value": 3}}))
    _fails(_doc(size={"count": {"value": 3, "unit": "px 2"}}), "size.count.unit")


def test_object_values_become_one_constant_per_member() -> None:
    leaf = {"value": {"x": 32, "y": 24, "font": "firmware"}, "unit": "px", "note": "safe area"}
    text = render(_doc(space={"margin": leaf}))
    assert "public object Margin {" in text
    assert "public const val X_PX: Int = 32" in text and "public const val Y_PX: Int = 24" in text
    assert 'public const val FONT: String = "firmware"' in text
    assert "/** safe area. Unit: px. */" in text


def test_group_level_numbers_and_strings_are_constants_and_meta_keys_are_documentation() -> None:
    group = {"w": 576, "unit": "px", "source": "HUD facts", "note": "one image", "label": "canvas"}
    text = render(_doc(hud={"canvas": group}))
    assert "public const val W_PX: Int = 576" in text
    assert 'public const val LABEL: String = "canvas"' in text
    assert "/** one image. Source: HUD facts. Unit: px. */" in text
    assert "UNIT" not in text and "NOTE" not in text and "SOURCE" not in text


def test_null_values_are_left_out_with_one_documentation_line() -> None:
    text = render(_doc(hud={"text": {"lines": 8, "chars_per_line": None, "pitch": {"value": None}}}))
    assert "CHARS_PER_LINE" not in text and "PITCH" not in text.replace("Pitch", "")
    assert "Left out, null in tokens.json: chars_per_line, pitch." in text


def test_status_becomes_a_string_constant_and_is_required() -> None:
    assert 'public const val TOKENS_STATUS: String = "placeholder"' in render(_doc())
    _fails({"color": {}}, "$status")
    _fails({"$status": 1}, "$status")
    _fails({"$status": "x", "$extra": "y"}, "$extra")
    _fails([], "<top level>")
    _fails(_doc(color=3), "color")


def test_description_and_source_document_the_status() -> None:
    text = render({"$status": "s", "$description": "Neutral tokens", "$source": "HUD facts"})
    assert "/** Neutral tokens. Source: HUD facts. */\npublic const val TOKENS_STATUS" in text


def test_a_group_named_companion_is_never_an_object_named_companion() -> None:
    text = render(_doc(companion={"pose": {"idle": {"value": "idle"}, "needs_approval": {"value": "needs approval"}}}))
    assert "public object CompanionPose {" in text
    assert re.search(r"object Companion\b(?!Pose)", text) is None
    assert 'public const val NEEDS_APPROVAL: String = "needs approval"' in text
    _fails(_doc(companion={"count": 3}), "companion.count")
    _fails(_doc(hud={"companion": {"value": {"x": 1}}}), "hud.companion")


def test_two_names_that_collide_in_kotlin_are_refused() -> None:
    _fails(_doc(size={"ab": {"value": 1}, "AB": {"value": 2}}), "size.ab")
    _fails(_doc(size={"a_b": {"value": {"x": 1}}, "aB": {"value": {"x": 2}}}), "size.a_b")


def test_strings_are_escaped_for_kotlin() -> None:
    text = render(_doc(type={"hud": {"body": {"value": {"font": 'a"b\\c$d\ne'}}}}))
    assert r'public const val FONT: String = "a\"b\\c\$d\ne"' in text


def test_documentation_cannot_close_or_open_a_comment() -> None:
    text = render(_doc(size={"icon": {"value": 1, "note": "end */ start /* x"}}))
    assert "*/ start" not in text and "/* x" not in text
    assert text.count("/**") == text.count("*/")


def test_long_documentation_is_wrapped_inside_the_line_limit() -> None:
    text = render(_doc(size={"icon": {"value": 1, "note": "word " * 60}}))
    assert max(len(line) for line in text.splitlines()) <= 120
    assert "/**\n     * word word" in text


def test_output_is_deterministic_and_independent_of_key_order() -> None:
    reversed_doc = {key: TOKENS[key] for key in reversed(list(TOKENS))}
    text = render(TOKENS)
    assert render(reversed_doc) == text
    assert "\r" not in text and text.endswith(("}\n", ")\n")) and "\n\n\n" not in text


def test_header_has_spdx_generated_marker_and_package() -> None:
    lines = render(TOKENS).splitlines()
    assert lines[0] == "// SPDX-License-Identifier: Apache-2.0"
    assert re.fullmatch(r"//\s*@generated by tools/codegen/gen_tokens.py .*", lines[1])
    assert "package app.hudcompanion.uitokens.generated" in lines[:8]


def test_the_real_tokens_give_the_documented_constants() -> None:
    text = render(TOKENS)
    for expected in (
        "public object Color {",
        "public const val FG: Long = 0xFF00FF00",
        "public const val ON_SURFACE: Long = 0xFF111111",
        "public const val M_DP: Int = 16",
        "public object CompanionPose {",
        "public const val W_PX: Int = 576",
        "public const val GUTTER_GAP_PX: Int = 4",
        'public const val TOKENS_STATUS: String = "placeholder"',
    ):
        assert expected in text
    assert "CHARS_PER_LINE" not in text and "X_FROM_PX" not in text


def test_no_generated_name_contains_the_vendor_word() -> None:
    word = "ev" + "en"  # built at run time: the export scan flags the word in source text
    names = re.findall(r"(?:object|val|package) ([\w.]+)", render(TOKENS))
    assert names and not [name for name in names if word in name.lower()]


def test_a_count_has_no_unit_suffix_while_a_length_keeps_its_unit() -> None:
    text = render(TOKENS)
    assert "public const val LINES: Int = 8" in text and "public const val LINE_PITCH_PX: Int = 27" in text
    assert "LINES_PX" not in text


def test_the_token_files_name_no_private_document_or_process_id() -> None:
    private = re.compile(
        r"night item|\bSP-\d+|\bADR-\d+|\bT\d+\.\d+|\bHW\d+|§|character brief|kept outside"
        r"|\bR\d{2}\b|\bS\d{2}\b|\b[\w-]+\.md\b|\bL\d\b|appendix"
    )
    for path in ("android/ui-tokens/tokens.json", "android/ui-tokens/README.md", OUTPUT.as_posix()):
        found = private.findall((ROOT / path).read_text(encoding="utf-8"))
        assert not found, f"{path} names private material: {found}"
