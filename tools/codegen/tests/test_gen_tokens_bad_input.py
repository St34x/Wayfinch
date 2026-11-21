# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: gen_tokens on awkward tokens.json input - repeated keys, wrong types, bad units, name clashes,
non-ASCII and Kotlin-keyword names, very long values (QA edge cases of T1.250)."""

import re
import sys
from pathlib import Path
from typing import Any

import pytest
from gen_tokens import TOKENS, load, render
from protocol_model import CodegenError

HARD_KEYWORDS = frozenset(
    ("as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null")
    + ("object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var")
    + ("when", "while", "by", "catch", "constructor", "delegate", "dynamic", "field", "file", "finally", "get")
    + ("import", "init", "param", "property", "receiver", "set", "setparam", "where")
)


def _doc(**groups: Any) -> dict[str, Any]:
    return {"$status": "placeholder", **groups}


def _fails(data: Any, path: str) -> str:
    with pytest.raises(CodegenError) as raised:
        render(data)
    assert str(raised.value).startswith(path + ":"), str(raised.value)
    return str(raised.value)


def _load_text(tmp_path: Path, text: str) -> object:
    (tmp_path / TOKENS).parent.mkdir(parents=True, exist_ok=True)
    (tmp_path / TOKENS).write_text(text, encoding="utf-8")
    return load(tmp_path)


@pytest.mark.parametrize(
    ("text", "key"),
    [
        ('{"$status": "p", "size": {"a": {"value": 1}, "a": {"value": 2}}}', "a"),
        ('{"$status": "p", "size": {"a": {"value": {"x": 1, "x": 2}}}}', "x"),
        ('{"$status": "p", "size": {"a": {"value": 1, "value": 2}}}', "value"),
        ('{"$status": "p", "size": {"a": {"value": 1, "note": "n", "note": "m"}}}', "note"),
        ('{"$status": "p", "size": {}, "size": {}}', "size"),
    ],
)
def test_a_repeated_json_key_at_any_depth_is_refused_not_overwritten(tmp_path: Path, text: str, key: str) -> None:
    with pytest.raises(CodegenError, match=f"duplicate JSON key '{key}'"):
        _load_text(tmp_path, text)


@pytest.mark.parametrize(
    ("document", "path"),
    [
        (_doc(size=None), "size"),
        (_doc(size="text"), "size"),
        (_doc(size=3), "size"),
        (_doc(size=[]), "size"),
        (_doc(size={"flag": True}), "size.flag"),
        (_doc(size={"ratio": 1.5}), "size.ratio"),
        (_doc(size={"list": [1, 2]}), "size.list"),
        (_doc(size={"a": {"value": [1]}}), "size.a.value"),
        (_doc(size={"a": {"value": [[1]]}}), "size.a.value"),
        (_doc(size={"a": {"value": 1e400}}), "size.a.value"),
        (_doc(size={"a": {"value": {"x": 1.5}}}), "size.a.value.x"),
        (_doc(size={"a": {"value": {"x": True}}}), "size.a.value.x"),
        (_doc(size={"a": {"value": {"x": [1]}}}), "size.a.value.x"),
        (_doc(size={"a": {"value": 1, "note": ["x"]}}), "size.a.note"),
        (_doc(size={"a": {"value": 1, "source": 7}}), "size.a.source"),
        (_doc(size={"a": {"value": 1, "unit": None}}), "size.a.unit"),
        (_doc(size={"note": 5, "a": {"value": 1}}), "size.note"),
        (_doc(size={"unit": ["px"], "a": {"value": 1}}), "size.unit"),
        ({"$status": "p", "$description": 5}, "$description"),
        ({"$status": "p", "$source": ["x"]}, "$source"),
        ({"$status": None}, "$status"),
    ],
)
def test_a_value_of_the_wrong_json_type_names_its_key_path(document: Any, path: str) -> None:
    _fails(document, path)


@pytest.mark.parametrize("unit", ["", "px2", "p x", "d-p", "%", "\u0434\u043f", "dp\n", " dp", "d\u0000p"])
def test_a_unit_that_is_not_ascii_letters_is_refused_on_any_kind_of_token(unit: str) -> None:
    _fails(_doc(size={"m": {"value": 1, "unit": unit}}), "size.m.unit")
    _fails(_doc(size={"m": {"value": "#112233", "unit": unit}}), "size.m.unit")
    _fails(_doc(size={"m": {"value": "text", "unit": unit}}), "size.m.unit")
    _fails(_doc(size={"unit": unit, "m": 1}), "size.unit")


def test_a_unit_is_part_of_an_int_name_only() -> None:
    text = render(
        _doc(
            size={
                "m": {"value": 1, "unit": "dp"},
                "c": {"value": "#112233", "unit": "dp"},
                "s": {"value": "x", "unit": "dp"},
            }
        )
    )
    assert "public const val M_DP: Int = 1" in text
    assert "public const val C: Long = 0xFF112233" in text
    assert 'public const val S: String = "x"' in text


@pytest.mark.parametrize(
    ("document", "path", "name"),
    [
        (
            _doc(companion={"pose": {"a": {"value": 1}}}, companion_pose={"b": {"value": 2}}),
            "companion_pose",
            "CompanionPose",
        ),
        (
            _doc(hud={"companion": {"x": {"a": {"value": 1}}}, "companion_x": {"b": {"value": 1}}}),
            "hud.companion_x",
            "CompanionX",
        ),
        (_doc(size={"a_b": {"x": {"value": 1}}, "ab": {"value": 1}}), "size.ab", "AB"),
        (_doc(size={"m": {"value": 1, "unit": "dp"}, "m_dp": {"value": 2}}), "size.m_dp", "M_DP"),
        (_doc(size={"unit": "px", "w": 1, "W": 2}), "size.w", "W_PX"),
        (_doc(size={"a": {"value": {"x": 1, "X": 2}}}), "size.a.value.x", "X"),
        (
            _doc(size={"a_b": {"x": {"value": 1}}, "aB": {"y": {"value": 1}}, "AB": {"z": {"value": 1}}}),
            "size.aB",
            "AB",
        ),
    ],
)
def test_two_members_that_end_up_with_one_kotlin_name_are_refused(document: Any, path: str, name: str) -> None:
    assert f"Kotlin name {name} is already used" in _fails(document, path)


def test_prefixing_keeps_distinct_companion_children_apart() -> None:
    text = render(
        _doc(
            companion={"pose": {"a": {"value": 1}}, "face": {"a": {"value": 2}}},
            hud={"companion": {"deep": {"a": {"value": 3}}}},
        )
    )
    assert "public object CompanionPose {" in text and "public object CompanionFace {" in text
    assert "    public object CompanionDeep {" in text
    assert re.search(r"object Companion\b(?!\w)", text) is None


@pytest.mark.parametrize(
    "key",
    [
        "caf\u00e9",
        "\u0444",
        "a\uff11",
        "\u0661a",
        "\u00df",
        "\u212a",
        "na\u00efve",
        "a\u200bb",
        "a\n",
        "\U0001f600",
        "a\u0301",
    ],
)
def test_a_non_ascii_or_control_name_is_refused_in_every_position(key: str) -> None:
    for document in (
        _doc(**{key: {"a": {"value": 1}}}),
        _doc(size={key: {"a": {"value": 1}}}),
        _doc(size={key: {"value": 1}}),
        _doc(size={"a": {"value": {key: 1}}}),
        _doc(size={key: 1}),
        _doc(companion={key: {"a": {"value": 1}}}),
    ):
        with pytest.raises(CodegenError, match="not a valid token name"):
            render(document)


def test_non_ascii_values_are_kept_as_text_not_names() -> None:
    text = render(
        _doc(label={"a": {"value": "caf\u00e9 \U0001f600 \u0434\u0430"}, "b": {"value": 1, "note": "d\u00e9j\u00e0"}})
    )
    assert 'public const val A: String = "caf\u00e9 \U0001f600 \u0434\u0430"' in text
    assert "/** d\u00e9j\u00e0. */" in text
    assert text.encode("utf-8").decode("utf-8") == text


@pytest.mark.parametrize("word", sorted(HARD_KEYWORDS))
def test_a_kotlin_keyword_as_a_key_never_becomes_a_bare_keyword_name(word: str) -> None:
    text = render(
        _doc(**{word: {word: {"value": 1}, "g" + word: {word: {"value": "#112233"}, "n": {"value": {word: 1}}}}})
    )
    declared = re.findall(r"(?:object|val) (\w+)", text)
    assert declared and not [name for name in declared if name in HARD_KEYWORDS]
    assert f"public object {word[:1].upper() + word[1:]} {{" in text
    assert f"public const val {word.upper()}: Int = 1" in text


def test_a_very_long_string_value_and_a_very_long_name_are_kept_whole() -> None:
    value, key = "w" * 20_000, "k" * 5_000
    text = render(_doc(label={"a": {"value": value}, key: {"value": 1}}))
    assert f'public const val A: String = "{value}"' in text
    assert f"public const val {key.upper()}: Int = 1" in text


def test_a_long_note_without_spaces_cannot_break_out_of_the_comment() -> None:
    text = render(_doc(size={"a": {"value": 1, "note": "n" * 3000 + "*/" + "x" * 3000 + "/*"}}))
    assert text.count("/**") == text.count("*/") and "*/x" not in text and "/*" not in text.replace("/**", "")


def test_deeply_nested_groups_are_indented_one_level_each() -> None:
    inner: dict[str, Any] = {"leaf": {"value": 1}}
    for level in range(40):
        inner = {f"g{level}": inner}
    text = render(_doc(top=inner))
    assert "\n" + "    " * 41 + "public const val LEAF: Int = 1\n" in text
    assert text.count("public object ") == 41


def test_a_hash_string_is_always_read_as_a_colour_never_as_text() -> None:
    for text in ("#", "#hello", "#12345G", "# comment"):
        _fails(_doc(label={"a": {"value": text}}), "label.a.value")
    assert 'public const val A: String = "no #hash"' in render(_doc(label={"a": {"value": "no #hash"}}))


def test_integer_bounds_follow_the_kotlin_int_literal_rules() -> None:
    text = render(_doc(size={"hi": {"value": 2**31 - 1}, "lo": {"value": -(2**31 - 1)}, "zero": {"value": 0}}))
    top = str(2**31 - 1)
    assert f"HI: Int = {top}" in text and f"LO: Int = -{top}" in text and "ZERO: Int = 0" in text
    _fails(_doc(size={"min": {"value": -(2**31)}}), "size.min.value")  # `-2^31` is a Long literal in Kotlin


def test_empty_groups_and_empty_object_values_render_as_empty_objects() -> None:
    text = render(_doc(size={}, other={"a": {"value": {}}}))
    assert "public object Size {\n}" in text and "public object A {\n    }" in text


@pytest.mark.parametrize("name", ["int", "long", "string", "Int", "String"])
def test_a_group_named_like_a_type_of_the_generated_file_is_refused(name: str) -> None:
    for document in (_doc(**{name: {"a": {"value": 1}}}), _doc(size={name: {"a": {"value": 1}}})):
        with pytest.raises(CodegenError, match="shadow"):
            render(document)
    with pytest.raises(CodegenError, match="shadow"):  # an object value becomes an object of that name too
        render(_doc(size={name: {"value": {"x": 1}}}))


@pytest.mark.parametrize("name", ["integer", "int2", "INT", "strings", "Longer"])
def test_a_name_that_only_looks_like_a_type_is_kept(name: str) -> None:
    assert f"public object {name[:1].upper() + name[1:]} {{" in render(_doc(**{name: {"a": {"value": 1}}}))


@pytest.mark.parametrize("text", ["x" * 70_000, "é" * 40_000, "\U0001f600" * 11_000])
def test_a_string_constant_too_long_for_the_class_file_is_refused(text: str) -> None:
    _fails(_doc(label={"huge": {"value": text}}), "label.huge.value")
    _fails({"$status": text}, "$status")


def test_a_string_just_under_the_class_file_limit_renders() -> None:
    assert "x" * 59_000 in render(_doc(label={"big": {"value": "x" * 59_000}}))


def test_a_malformed_colour_echoes_only_the_start_of_the_value() -> None:
    message = _fails(_doc(color={"a": {"value": "#" + "z" * 1_000_000}}), "color.a.value")
    assert len(message) < 200


def test_a_lone_surrogate_in_a_note_is_refused_not_written() -> None:
    _fails(_doc(label={"a": {"value": 1, "note": "\ud800"}}), "<top level>")


def test_groups_nested_deeper_than_the_recursion_limit_are_refused() -> None:
    node: dict[str, Any] = {}
    for _ in range(2 * sys.getrecursionlimit()):
        node = {"g": node}
    _fails(_doc(top=node), "<top level>")


@pytest.mark.parametrize(("first", "second"), [("color", "cOLOR"), ("ab", "AB"), ("hud_x", "HUD_x")])
def test_objects_that_differ_only_in_case_are_refused(first: str, second: str) -> None:
    for data in (
        _doc(**{first: {"a": {"value": 1}}, second: {"a": {"value": 1}}}),
        _doc(grp={first: {"a": {"value": 1}}, second: {"a": {"value": 1}}}),
        _doc(grp={first: {"value": {"x": 1}}, second: {"value": {"x": 1}}}),
        _doc(grp={"companion": {first: {"a": {"value": 1}}, second: {"a": {"value": 1}}}}),
    ):
        with pytest.raises(CodegenError, match="differs only in case from a sibling"):
            render(data)


def test_a_constant_and_an_object_that_differ_only_in_case_are_kept() -> None:
    text = render(_doc(grp={"xy": 1, "Xy": {"a": {"value": 2}}}))  # a constant is no class file
    assert "public const val XY: Int = 1" in text and "public object Xy {" in text


def test_a_long_key_is_echoed_only_in_part(tmp_path: Path) -> None:
    long_key = "k" * 100_000
    assert len(_fails(_doc(**{long_key[:200]: {"a": {"value": 1}, "b": 7_000_000_000}}), long_key[:77] + "...")) < 300
    assert len(_fails(_doc(g={"a" * 90: {"b": {"value": "#zz"}}}), "g." + "a" * 75 + "...")) < 300
    with pytest.raises(CodegenError) as raised:
        _load_text(tmp_path, "{" + f'"{long_key}": 1, "{long_key}": 2' + "}")
    assert len(str(raised.value)) < 100
