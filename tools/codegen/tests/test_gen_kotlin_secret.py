# SPDX-License-Identifier: Apache-2.0
"""Secret fields (`x-secret` in the protocol schema): the generated Kotlin `toString` never shows their value."""

import json
from pathlib import Path

import pytest
from gen_protocol import load_model
from kotlin_emitter import emit_kotlin
from protocol_model import (
    Alias,
    CodegenError,
    Field,
    Frame,
    ListOf,
    Literals,
    Named,
    ProtocolModel,
    Scalar,
    Struct,
    TypeBuilder,
)

ROOT = Path(__file__).resolve().parents[3]
TEXT = emit_kotlin(load_model(ROOT))
SECRET_STR = Scalar("str", secret=True)


def _class(text: str, name: str) -> str:
    """The text of `data class <name>` up to the next top-level declaration."""
    start = text.index(f"public data class {name}(")
    end = text.find("\n@Serializable", start)
    return text[start : end if end >= 0 else len(text)]


def _model(fields: tuple[Field, ...], extra: tuple[Struct, ...] = ()) -> ProtocolModel:
    frame = Frame("probe.type", "ProbeBody", "both", "optional")
    header = (Field("v", Literals((1,)), True),)
    aliases = (Alias("Key", SECRET_STR),)
    structs = (*extra, Struct("ProbeBody", fields))
    return ProtocolModel(("probe.type",), aliases, structs, header, Scalar("int"), (frame,))


def _secret_defs() -> list[str]:
    schema = json.loads((ROOT / "protocol/envelope.schema.json").read_text(encoding="utf-8"))
    return [name for name, node in schema["$defs"].items() if node.get("x-secret") is True]


def test_the_schema_marks_the_voice_token_as_secret() -> None:
    assert _secret_defs() == ["sttToken"]


def test_the_voice_token_grant_prints_the_token_redacted_and_the_other_fields() -> None:
    grant = _class(TEXT, "VoiceTokenGrant")
    assert "override fun toString(): String =" in grant
    assert '"token=<redacted>, " +' in grant
    assert "${token}" not in grant and "$token" not in grant
    for name in ("provider", "endpoint", "expiresAt", "sessionCapS", "config"):
        assert f"{name}=${{{name}}}" in grant


def test_only_classes_holding_a_secret_override_to_string() -> None:
    assert TEXT.count("override fun toString()") == 1


def test_a_secret_through_an_alias_or_a_list_is_redacted() -> None:
    inner = Struct("ProbeInner", (Field("keys", ListOf(Named("Key")), True), Field("n", Scalar("int"), False)))
    text = emit_kotlin(_model((Field("inner", Named("ProbeInner"), True),), (inner,)))
    assert '"keys=<redacted>, " +' in _class(text, "ProbeInner")
    assert '"n=${n})"' in _class(text, "ProbeInner")
    assert "toString" not in _class(text, "ProbeBody")


def test_a_frame_body_holding_a_secret_keeps_its_frame_type_and_redacts() -> None:
    fields = (Field("key", Named("Key"), True), Field("in", Scalar("str"), False))
    body = _class(emit_kotlin(_model(fields)), "ProbeBody")
    assert ") : Body {\n    override val frameType: String\n" in body
    assert '"key=<redacted>, " +' in body
    assert '"in=${`in`})"\n}\n' in body  # the toString closes the one block of the class


@pytest.mark.parametrize(
    ("node", "message"),
    [
        ({"type": "string", "x-secret": False}, "only the value true"),
        ({"type": "string", "x-secret": "yes"}, "only the value true"),
        ({"type": "integer", "x-secret": True}, "only a plain string"),
        ({"type": "string", "enum": ["a", "b"], "x-secret": True}, "only a plain string"),
        ({"$ref": "#/$defs/other", "x-secret": True}, "only a plain string"),
    ],
)
def test_a_wrong_secret_marker_is_an_error(node: dict[str, object], message: str) -> None:
    with pytest.raises(CodegenError, match=message):
        TypeBuilder({"other": {"type": "string"}}).type_of(node, "#/$defs/probe", "Probe")


def test_a_secret_string_keeps_its_narrowing_checks() -> None:
    node = {"type": "string", "x-secret": True, "not": {"unknown": 1}}
    with pytest.raises(CodegenError, match="unsupported keyword"):
        TypeBuilder({}).type_of(node, "#/$defs/probe", "Probe")
    assert TypeBuilder({}).type_of({"type": "string", "x-secret": True}, "#", "P") == SECRET_STR
