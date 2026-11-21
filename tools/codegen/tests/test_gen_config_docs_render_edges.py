# SPDX-License-Identifier: Apache-2.0
"""Rendering edge cases of tools/codegen/gen_config_docs.py: list items that are mappings or lists without a
`type` word fail closed; a mapping key whose values have a schema (`additionalProperties: {...}`) shows the value type
and an `each value:` limits cell, and values that are mappings or lists fail closed.
"""

import copy
import json
from pathlib import Path
from typing import Any

import gen_config_docs as gen
import pytest
from protocol_model import CodegenError

ROOT = Path(__file__).resolve().parents[3]
SCHEMA: Any = json.loads((ROOT / gen.SCHEMA).read_text(encoding="utf-8"))


def _render_with(name: str, node: dict[str, Any]) -> str:
    schema = copy.deepcopy(SCHEMA)
    schema["properties"][name] = node
    return gen.render(schema)


@pytest.mark.parametrize(
    "items",
    [
        {"properties": {"lane": {"type": "string", "maxLength": 3}}},
        {"items": {"maxLength": 3}},
        {"additionalProperties": {"type": "string", "maxLength": 3}},
    ],
    ids=["properties-without-type", "items-without-type", "value-schema-without-type"],
)
def test_nested_items_without_a_type_word_fail_closed(items: dict[str, Any]) -> None:
    with pytest.raises(CodegenError, match=r"#/properties/planted/items: list items that are mappings or lists"):
        _render_with("planted", {"type": "array", "items": items})


def _row(text: str, path: str) -> str:
    return next(line for line in text.splitlines() if line.startswith(f"| `{path}` |"))


def test_a_mapping_value_schema_shows_its_type_and_limits() -> None:
    values = {"type": "string", "maxLength": 3, "pattern": "^[a-z]*$"}
    row = _row(_render_with("planted", {"type": "object", "additionalProperties": values, "default": {}}), "planted")
    assert "| `planted` | mapping of string | `{}` | each value: length ≤ 3; pattern `^[a-z]*$` |" in row


def test_a_mapping_value_schema_without_limits_adds_no_each_value_cell() -> None:
    row = _row(_render_with("planted", {"type": "object", "additionalProperties": {"type": "string"}}), "planted")
    assert "| mapping of string | — | — |" in row and "each value" not in row


@pytest.mark.parametrize(
    "values",
    [{"type": "object"}, {"type": ["array", "null"]}, {"items": {}}, {"properties": {}}, {"additionalProperties": {}}],
    ids=["object", "array-or-null", "items-word", "properties-word", "nested-value-schema"],
)
def test_mapping_values_that_are_mappings_or_lists_fail_closed(values: dict[str, Any]) -> None:
    pattern = r"#/properties/planted/additionalProperties: mapping values that are mappings or lists"
    with pytest.raises(CodegenError, match=pattern):
        _render_with("planted", {"type": "object", "additionalProperties": values})


def _value_schema_keys(node: Any, prefix: str = "") -> list[str]:
    found = []
    for name, child in node.get("properties", {}).items():
        if isinstance(child.get("additionalProperties"), dict) and "properties" not in child:
            found.append(prefix + name)
        found += _value_schema_keys(child, f"{prefix}{name}.")
    return found


def test_every_mapping_value_schema_of_todays_schema_is_shown() -> None:
    """The real schema's mapping keys with a value schema (voice.mint.child_env, ...) show its limits in their row."""
    keys = _value_schema_keys(SCHEMA)
    assert keys, "the real schema has no mapping key with a value schema: this test checks nothing"
    text = gen.render(SCHEMA)
    for path in keys:
        assert "| mapping of string | " in _row(text, path) and "each value: " in _row(text, path), path
