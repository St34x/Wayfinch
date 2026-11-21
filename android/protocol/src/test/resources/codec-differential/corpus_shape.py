# SPDX-License-Identifier: Apache-2.0
"""Corpus groups about the shape of a frame: fixtures, generic mutation, depth, duplicate keys, unknown fields, seq."""

from __future__ import annotations

import copy
import json

from corpus_core import FIX, MSG_IN, Recipe, add, all_fixtures, dump, fixture, raw, render, set_at, with_body

import glasses.envelope_rules as R


# ------------------------------------------------------------------------------------------------------- 1 fixtures
def fixtures_group() -> None:
    for kind, stem, text in all_fixtures():
        add("fixture", f"{kind}/{stem}", text)


# ------------------------------------------------------------------------------------------------ 2 generic mutation
INT_VALUES = ["-1", "-0", "1.0", "1e0", "9007199254740992", "null", "01"]
STRING_MUTANTS = [
    lambda s: "",
    lambda s: s + "\n",
    lambda s: s + "\u2028",
    lambda s: s + "\u202e",
    lambda s: "\ud800",
    lambda s: s + "\U0001f600",
    lambda s: s + "\x00",
    lambda s: s.upper() if s.upper() != s else s + "A",
]


def leaves(node, path=()):
    if isinstance(node, dict):
        for key, value in node.items():
            yield from leaves(value, path + (key,))
    elif isinstance(node, list):
        for index, value in enumerate(node):
            yield from leaves(value, path + (index,))
    else:
        yield path, node


OPEN_PREFIXES = (("body", "args"), ("body", "output"), ("body", "skills"))


def mutations_group() -> None:
    bases = []
    for kind in ("valid",):
        for path in sorted((FIX / kind).glob("*.json")):
            bases.append((kind, path.stem, json.loads(path.read_text(encoding="utf-8"))))
    for kind, stem, base in bases:
        tag = f"{kind}/{stem}"
        mutate_envelope(tag, base)
        mutate_seq(tag, base)
        mutate_leaves(tag, base)
        mutate_wrong_types(tag, base)


def mutate_envelope(tag: str, base: dict) -> None:
    for key in list(base):
        mutated = copy.deepcopy(base)
        mutated.pop(key)
        add("shape", f"{tag}/drop-{key}", dump(mutated))
    for key in list(base["body"]):
        mutated = copy.deepcopy(base)
        mutated["body"].pop(key)
        add("shape", f"{tag}/drop-body.{key}", dump(mutated))
    for where in ("top", "body"):
        mutated = copy.deepcopy(base)
        (mutated if where == "top" else mutated["body"])["extra"] = 1
        add("unknown", f"{tag}/{where}-extra", dump(mutated))
    for other in ("welcome", "msg.in", "ping", "error", "skill.call"):
        mutated = copy.deepcopy(base)
        mutated["type"] = other
        add("direction", f"{tag}/as-{other}", dump(mutated))


def mutate_seq(tag: str, base: dict) -> None:
    seq_values = ["1", "0", "9007199254740991", "9007199254740992", "1.0", '"1"']
    for value in seq_values:
        mutated = copy.deepcopy(base)
        mutated["seq"] = raw(value)
        add("seq", f"{tag}/seq={value}", render(mutated))
    mutated = copy.deepcopy(base)
    mutated.pop("seq", None)
    add("seq", f"{tag}/seq-absent", dump(mutated))


def mutate_leaves(tag: str, base: dict) -> None:
    for path, value in leaves(base):
        if path == ("type",) or path == ("seq",):
            continue
        in_open = any(path[: len(p)] == p and len(path) > len(p) for p in OPEN_PREFIXES)
        if isinstance(value, bool):
            continue
        if isinstance(value, int):
            mutate_int_leaf(tag, base, path)
        elif isinstance(value, str) and not in_open:
            mutate_string_leaf(tag, base, path, value)


def _label(path: tuple) -> str:
    return ".".join(str(step) for step in path)


def mutate_int_leaf(tag: str, base: dict, path: tuple) -> None:
    label = _label(path)
    for literal in INT_VALUES:
        mutated = copy.deepcopy(base)
        set_at(mutated, path, raw(literal))
        add("int", f"{tag}/{label}={literal}", render(mutated))


def mutate_string_leaf(tag: str, base: dict, path: tuple, value: str) -> None:
    label = _label(path)
    for number, mutant in enumerate(STRING_MUTANTS):
        mutated = copy.deepcopy(base)
        set_at(mutated, path, mutant(value))
        add("string", f"{tag}/{label}/m{number}", dump(mutated, ascii_only=True))


def mutate_wrong_types(tag: str, base: dict) -> None:
    # null / wrong types for each body field
    for key in list(base["body"]):
        for wrong in (None, "x", []):
            mutated = copy.deepcopy(base)
            mutated["body"][key] = wrong
            add("type", f"{tag}/body.{key}={dump(wrong)}", dump(mutated))


# ------------------------------------------------------------------------------------------------------ 3 depth
def nested(levels: int, shape: str) -> object:
    """A value that nests `levels` objects/arrays (itself = level 1); `shape` o = objects, a = arrays, m = mixed."""
    value: object = {"k": 1}
    for level in range(levels - 1):
        wrap_obj = shape == "o" or (shape == "m" and level % 2 == 0)
        value = {"k": value} if wrap_obj else [value]
    return value


def depth_group() -> None:
    call = fixture("valid", "skill.call")
    result = fixture("valid", "skill.result")
    manifest = fixture("valid", "skill.manifest")
    for levels in (1, 2, 30, 31, 32, 33, 34, 35, 36, 40, 200):
        for shape in ("o", "a", "m"):
            add("depth", f"call-args-{levels}{shape}", dump(with_body(call, args=nested(levels, shape))))
            add("depth", f"result-output-{levels}{shape}", dump(with_body(result, output=nested(levels, shape))))
            item = {"name": "device.status", "extra": nested(levels - 1, shape)} if levels > 1 else {"name": "d.s"}
            add("depth", f"manifest-item-{levels}{shape}", dump(with_body(manifest, skills=[item])))
    # second item deep, first shallow
    add(
        "depth",
        "manifest-second-item-33",
        dump(with_body(manifest, skills=[{"name": "a.b"}, {"name": "c.d", "x": nested(32, "o")}])),
    )
    add(
        "depth",
        "manifest-second-item-32",
        dump(with_body(manifest, skills=[{"name": "a.b"}, {"name": "c.d", "x": nested(31, "o")}])),
    )
    # brackets inside strings do not count
    add("depth", "brackets-in-string", dump(with_body(call, args={"k": "[" * 500 + "{" * 500})))
    add("depth", "escaped-quote-then-brackets", dump(with_body(call, args={"k": '\\"' + "[" * 100})))
    add("depth", "string-ends-in-backslash-then-bracket", dump(with_body(call, args={"k": "a\\"})))
    # envelope-level deep nest hiding in unknown keys
    deep = dump({
        "v": 1,
        "id": MSG_IN["id"],
        "type": "msg.in",
        "ts": MSG_IN["ts"],
        "body": MSG_IN["body"],
        "extra": nested(34, "a"),
    })
    add("depth", "raw-34-in-unknown-top-key", deep)
    for count in (35, 36, 37):
        add("depth", f"top-array-of-{count}-brackets", "[" * count + "]" * count)
    add("depth", "cap-brackets-65536", Recipe("", "[", 65536))
    add("depth", "cap+1-brackets-65537", Recipe("", "[", 65537))
    add("depth", "cap-braces-key-65536", Recipe("", '{"a":', 13107))
    add("depth", "cap-closers-only", Recipe("", "]", 65536))
    add("depth", "deep-after-close-brackets", "]]]]" + "[" * 40)
    add("depth", "unterminated-string-then-brackets", '{"a":"' + "[" * 100)
    add("depth", "35-open-then-closed-then-reopened", "[" * 35 + "]" * 35 + "[" * 35)
    add("depth", "36-total-but-not-nested", "[]" * 100)
    add("depth", "escaped-bracket-token-in-key", '{"[[[[":' + "1}")


# ------------------------------------------------------------------------------------------------ 7 duplicate keys
def duplicates_group() -> None:
    base = dump(MSG_IN)
    add("dup", "top-level-same-value", base[:-1] + ',"v":1}')
    add("dup", "top-level-other-value", base[:-1] + ',"v":2}')
    add("dup", "top-level-first-bad", '{"v":2,' + base[1:])
    add("dup", "body-text-twice", base.replace('"origin"', '"text":"b","origin"'))
    add("dup", "type-twice-same", base.replace('"type":"msg.in"', '"type":"msg.in","type":"msg.in"'))
    add("dup", "type-twice-different", base.replace('"type":"msg.in"', '"type":"msg.in","type":"msg.out"'))
    add("dup", "key-escaped-twin", base[:-1] + ',"\\u0076":1}')
    add("dup", "key-escaped-twin-id", base[:-1] + ',"\\u0069d":"01JABCDEFGHJKMNPQRSTVWXYZ0"}')
    call = fixture("valid", "skill.call")
    add("dup", "open-object-twice", dump(with_body(call, args={"@@A@@": 1})).replace('{"@@A@@":1}', '{"a":1,"a":2}'))
    add(
        "dup",
        "open-object-nested-twice",
        dump(with_body(call, args={"@@A@@": 1})).replace('{"@@A@@":1}', '{"x":{"a":1,"a":1}}'),
    )
    add(
        "dup",
        "open-object-in-array-twice",
        dump(with_body(call, args={"@@A@@": 1})).replace('{"@@A@@":1}', '{"x":[{"a":1,"a":1}]}'),
    )
    add(
        "dup",
        "open-object-twin-escaped",
        dump(with_body(call, args={"@@A@@": 1})).replace('{"@@A@@":1}', '{"a":1,"\\u0061":2}'),
    )
    add(
        "dup",
        "open-object-twin-surrogate-pair",
        dump(with_body(call, args={"@@A@@": 1})).replace('{"@@A@@":1}', '{"\\ud83d\\ude00":1,"\U0001f600":2}'),
    )
    add("dup", "open-object-twin-different-case", dump(with_body(call, args={"a": 1, "A": 2})))
    add(
        "dup",
        "open-object-empty-key-twice",
        dump(with_body(call, args={"@@A@@": 1})).replace('{"@@A@@":1}', '{"":1,"":2}'),
    )
    add("dup", "seq-twice", dump(fixture("valid", "msg.out"))[:-1] + ',"seq":8}')
    add("dup", "body-twice", base[:-1] + ',"body":{"text":"x","origin":"ptt"}}')
    add("dup", "after-a-nul-key", base[:-1] + ',"\\u0000":1,"\\u0000":2}')


# ------------------------------------------------------------------------------------------------ 9 seq / direction
def seq_group() -> None:
    types = sorted(R.S2D_ONLY | R.BOTH_WAYS | R.D2S_ONLY)
    by_fixture = {}
    for path in sorted((FIX / "valid").glob("*.json")):
        frame = json.loads(path.read_text(encoding="utf-8"))
        by_fixture.setdefault(frame["type"], frame)
    for frame_type in types:
        base = by_fixture.get(frame_type)
        if base is None:
            continue
        for seq in (None, 1, 7, 9007199254740991, 0, 9007199254740992):
            mutated = copy.deepcopy(base)
            mutated.pop("seq", None)
            if seq is not None:
                mutated["seq"] = seq
            add("seq", f"{frame_type}-seq={seq}", dump(mutated))
    # a numbered error from each side, a welcome with and without seq
    for name in ("error", "error-s2d-with-seq"):
        base = fixture("valid", name)
        for seq in (None, 1, 5):
            mutated = copy.deepcopy(base)
            mutated.pop("seq", None)
            if seq is not None:
                mutated["seq"] = seq
            add("seq", f"{name}-seq={seq}", dump(mutated))


# ------------------------------------------------------------------------------------------- 12 unknown / nested fields
def unknown_group() -> None:
    hello = fixture("valid", "hello")
    longref = fixture("valid", "msg.out-long-ref")
    notice = fixture("valid", "msg.out-notice")
    changed = copy.deepcopy(hello)
    changed["body"]["glasses"]["extra"] = 1
    add("unknown", "hello.glasses.extra", dump(changed))
    changed = copy.deepcopy(longref)
    changed["body"]["longRef"]["extra"] = 1
    add("unknown", "longRef.extra", dump(changed))
    changed = copy.deepcopy(notice)
    changed["body"]["notice"]["extra"] = 1
    add("unknown", "notice.extra", dump(changed))
    changed = copy.deepcopy(fixture("valid", "welcome"))
    changed["body"]["limits"]["extra"] = 1
    add("unknown", "welcome.limits.extra", dump(changed))
    add("unknown", "key-case-differs", dump(MSG_IN).replace('"text"', '"Text"'))
    add("unknown", "key-with-space", dump(MSG_IN).replace('"text"', '"text "'))
    add("unknown", "key-empty", dump(MSG_IN)[:-2] + ',"":1}}')
    add("unknown", "key-proto", dump(MSG_IN)[:-2] + ',"__proto__":1}}')
    add("unknown", "key-constructor-top", dump(MSG_IN)[:-1] + ',"constructor":{}}')
    add("unknown", "type-case", dump(MSG_IN).replace('"msg.in"', '"Msg.in"'))
    add("unknown", "type-space", dump(MSG_IN).replace('"msg.in"', '"msg.in "'))
    add("unknown", "type-empty", dump(MSG_IN).replace('"msg.in"', '""'))
    add("unknown", "type-unknown", dump(MSG_IN).replace('"msg.in"', '"msg.nope"'))
    add("unknown", "type-null", dump(MSG_IN).replace('"msg.in"', "null"))
    add("unknown", "type-array", dump(MSG_IN).replace('"msg.in"', '["msg.in"]'))
    add("unknown", "enum-origin-unknown", dump(MSG_IN).replace('"ptt"', '"voice"'))
    add("unknown", "enum-origin-case", dump(MSG_IN).replace('"ptt"', '"PTT"'))
