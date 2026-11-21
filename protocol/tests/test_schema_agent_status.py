# SPDX-License-Identifier: Apache-2.0
"""T1.351a: the `agent.status` body has no free string field (threat delta GS-02).

Every string in the body is closed (an `enum`) or a `pattern`; every object has `additionalProperties: false`; the
generated Python body type names no field beyond `chatId`, `state` and `step`. A schema edit that adds a free string
(a label, path, argument or text) fails here.
"""

import json
import re
from pathlib import Path

PROTO = Path(__file__).resolve().parent.parent
SCHEMA = json.loads((PROTO / "envelope.schema.json").read_text(encoding="utf-8"))
BODY = SCHEMA["$defs"]["body.agent.status"]
TYPES = PROTO.parent / "hermes-plugin" / "glasses" / "generated" / "protocol_types.py"


def _objects(node, path="body"):
    yield path, node
    for name, child in node.get("properties", {}).items():
        if child.get("type") == "object":
            yield from _objects(child, f"{path}.{name}")


def _leaves(node, path="body"):
    for name, child in node.get("properties", {}).items():
        if child.get("type") == "object":
            yield from _leaves(child, f"{path}.{name}")
        else:
            yield f"{path}.{name}", child


def test_every_object_is_closed():
    for path, node in _objects(BODY):
        assert node.get("additionalProperties") is False, path


def test_no_free_string_field():
    for path, leaf in _leaves(BODY):
        closed = "enum" in leaf or "const" in leaf
        bounded_int = leaf.get("type") == "integer" and "minimum" in leaf and "maximum" in leaf
        patterned = leaf.get("type") == "string" and "pattern" in leaf and "maxLength" in leaf
        assert closed or bounded_int or patterned, path


def test_exactly_the_designed_fields():
    assert sorted(BODY["properties"]) == ["chatId", "state", "step"]
    assert sorted(BODY["properties"]["step"]["properties"]) == ["n", "of"]
    assert BODY["required"] == ["chatId", "state"]


def test_seq_is_forbidden_on_agent_status():
    forbid = [rule for rule in SCHEMA["allOf"] if "not" in rule.get("then", {})]
    assert any("agent.status" in rule["if"]["properties"]["type"].get("enum", []) for rule in forbid)


def test_generated_python_body_has_no_extra_field():
    source = TYPES.read_text(encoding="utf-8")
    start = source.index("class AgentStatusBody(TypedDict):")
    block = source[start : source.index("\n\n\n", start)]
    fields = [line.split(":")[0].strip() for line in block.splitlines()[1:] if line.strip()]
    assert fields == ["chatId", "state", "step"]
    assert re.search(r"\bstr\b", block.split("state:")[1]) is None  # state and step are closed types
