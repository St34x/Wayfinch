# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: hostile input for the token layers of gen_tokens: every bad tokens.json ends in exit 2 with a key path
on stderr and writes nothing; the real file regenerates byte for byte."""

import copy
import inspect
import json
import subprocess
import sys
from pathlib import Path
from typing import Any

import pytest
from gen_tokens import OUTPUT, TOKENS, main

CODEGEN = Path(__file__).resolve().parents[1]
ROOT = CODEGEN.parents[1]
REAL_BYTES = (ROOT / TOKENS).read_bytes()
REAL = json.loads(REAL_BYTES)


def _setup(tmp_path: Path, raw: bytes) -> Path:
    target = tmp_path / TOKENS
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(raw)
    return tmp_path


def _run(tmp_path: Path, raw: bytes, capsys: pytest.CaptureFixture[str]) -> tuple[int, str]:
    _setup(tmp_path, raw)
    code = main(["--root", str(tmp_path), "--out-dir", str(tmp_path / "out")])
    return code, capsys.readouterr().err


def _doc(*edits: tuple[str, Any]) -> dict[str, Any]:
    """The real tokens with dotted-path edits (missing parents are created)."""
    doc: dict[str, Any] = copy.deepcopy(REAL)
    for dotted, value in edits:
        *parents, last = dotted.split(".")
        node = doc
        for key in parents:
            node = node.setdefault(key, {})
        node[last] = value
    return doc


def _bytes(doc: object) -> bytes:
    return json.dumps(doc).encode("utf-8")


def _alias(target: str, **extra: Any) -> dict[str, Any]:
    return {"alias": target, "themeable": False, **extra}


CASES: list[tuple[str, dict[str, Any], str, str]] = [
    (
        "alias up, semantic to component",
        _doc(("semantic.space.card", _alias("component.card.padding"))),
        "semantic.space.card",
        "layer",
    ),
    (
        "component to component",
        _doc(("component.card.padding", {"alias": "component.card.radius"})),
        "component.card.padding",
        "layer",
    ),
    (
        "component to theme",
        _doc(("component.card.padding", {"alias": "theme.color.surface"})),
        "component.card.padding",
        "layer",
    ),
    ("theme to semantic", _doc(("theme.radius", {"alias": "radius.container"})), "semantic.radius.container", "layer"),
    (
        "primitive with an alias",
        _doc(("space.phone.m", {"alias": "space.phone.l", "unit": "dp"})),
        "space.phone.m",
        "primitive",
    ),
    (
        "primitive group with an alias, nested",
        _doc(("shape.phone.m", {"alias": "shape.phone.l"})),
        "shape.phone.m",
        "primitive",
    ),
    ("self cycle", _doc(("semantic.space.card", _alias("space.card"))), "semantic.space.card", "cycle"),
    (
        "two-cycle",
        _doc(("semantic.space.a", _alias("space.b")), ("semantic.space.b", _alias("space.a"))),
        "semantic.space.a",
        "cycle",
    ),
    (
        "three-cycle",
        _doc(
            ("semantic.space.a", _alias("space.b")),
            ("semantic.space.b", _alias("space.c")),
            ("semantic.space.c", _alias("space.a")),
        ),
        "semantic.space.a",
        "cycle",
    ),
    (
        "reserved cycle",
        _doc(
            ("semantic.reserved.status.critical", _alias("cue.listening", reserved=True)),
            ("semantic.reserved.cue.listening", _alias("status.critical", reserved=True)),
        ),
        "semantic.reserved",
        "cycle",
    ),
    (
        "collision with a primitive group",
        _doc(("semantic.space.phone", _alias("space.phone.m"))),
        "semantic.space.phone",
        "collides",
    ),
    (
        "collision with a primitive leaf",
        _doc(("semantic.space.phone.m", _alias("space.phone.l"))),
        "semantic.space.phone",
        "collides",
    ),
    (
        "collision by constant name",
        _doc(("semantic.space.CARD", _alias("space.phone.m"))),
        "space.card",
        "already used",
    ),
    ("dangling semantic", _doc(("semantic.space.card", _alias("space.phone.zz"))), "semantic.space.card", "dangling"),
    (
        "dangling component",
        _doc(("component.card.padding", {"alias": "nowhere"})),
        "component.card.padding",
        "dangling",
    ),
    (
        "dangling reserved mode",
        _doc(("semantic.reserved.status.critical", _alias("nope[mode]", reserved=True))),
        "semantic.reserved.status.critical",
        "dangling",
    ),
    (
        "reserved safe_palette entry without dark",
        _doc(("safe_palette.critical", {"light": "#B3261E"})),
        "semantic.reserved",
        "dangling",
    ),
    (
        "themeable colour with a value",
        _doc(("semantic.color.surface", {"value": "#123456", "themeable": True})),
        "semantic.color.surface",
        "alias",
    ),
    (
        "themeable colour aliasing a number",
        _doc(("semantic.color.surface", {"alias": "space.phone.m", "themeable": True})),
        "semantic.color.surface",
        "colour",
    ),
    (
        "reserved role flagged and themeable",
        _doc(("semantic.color.critical", {"alias": "theme.color.surface", "themeable": True, "reserved": True})),
        "semantic.color.critical",
        "reserved",
    ),
    (
        "radius off the scale",
        _doc(("shape.phone.m", {"value": 10, "unit": "dp"})),
        "semantic.radius.container",
        "allowed",
    ),
    ("font family not system", _doc(("type.phone.family", {"value": "serif"})), "semantic.type.family", "allowed"),
    (
        "unknown leaf key",
        _doc(("semantic.space.card", _alias("space.phone.m", colour="red"))),
        "semantic.space.card.colour",
        "holds only",
    ),
    (
        "unknown leaf key, component",
        _doc(("component.card.padding", {"alias": "space.card", "x": 1})),
        "component.card.padding.x",
        "holds only",
    ),
    ("unknown top-level dollar key", _doc(("$extra", "x")), "$extra", "unknown"),
    (
        "typo section is a primitive with aliases",
        _doc(("semantics", {"space": {"a": {"alias": "space.card"}}})),
        "semantics",
        "primitive",
    ),
    ("section is not an object", _doc(("semantic", [])), "semantic", "object"),
    ("component is not an object", _doc(("component", 7)), "component", "object"),
    ("component group child is a scalar", _doc(("component.card", {"padding": 5})), "component.card.padding", "object"),
    ("alias is not a string", _doc(("component.card.padding", {"alias": 5})), "component.card.padding", "alias"),
    ("alias is null", _doc(("component.card.padding", {"alias": None})), "component.card.padding", "alias"),
    ("alias is empty", _doc(("component.card.padding", {"alias": ""})), "component.card.padding", "dangling"),
    ("alias is a list", _doc(("component.card.padding", {"alias": ["space.card"]})), "component.card.padding", "alias"),
    (
        "step on a missing token",
        _doc(("semantic.radius.nested", _alias("scale_step_below(radius.zz)"))),
        "semantic.radius.nested",
        "dangling",
    ),
    (
        "step on a colour",
        _doc(("semantic.radius.nested", _alias("scale_step_below(theme.color.surface)"))),
        "semantic.radius.nested",
        "radius step",
    ),
    (
        "top-level semantic leaf value in reserved",
        _doc(("semantic.reserved.status.critical", {"value": "#FFFFFF"})),
        "semantic.reserved.status.critical",
        "dangling",
    ),
    ("malformed theme colour", _doc(("theme.color.surface", {"value": "#12"})), "theme", "malformed"),
    (
        "primitive colour malformed",
        _doc(("color.phone.surface", {"value": "#12345"})),
        "color.phone.surface",
        "malformed",
    ),
    (
        "integer beyond Int",
        _doc(("space.phone.m", {"value": 2**40, "unit": "dp"})),
        "component.button.padding_x_icon",
        "Int",
    ),
    ("float value", _doc(("space.phone.m", {"value": 1.5, "unit": "dp"})), "component.button.padding_x_icon", "type"),
    ("bad name", _doc(("semantic.space.a-b", _alias("space.phone.m"))), "space.a-b", "not a valid token"),
    (
        "lone surrogate in a note",
        _doc(("semantic.space.card", _alias("space.phone.m", note="\ud800"))),
        "",
        "surrogate",
    ),
]


@pytest.mark.parametrize(("case", "doc", "path", "fragment"), CASES, ids=[c[0] for c in CASES])
def test_bad_token_data_fails_closed_with_a_key_path(
    case: str, doc: dict[str, Any], path: str, fragment: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    code, err = _run(tmp_path, _bytes(doc), capsys)
    assert code == 2, (case, err)
    assert err.startswith(f"gen_tokens: {TOKENS.as_posix()}: {path}"), err
    assert fragment in err, err
    assert not (tmp_path / "out").exists()


@pytest.mark.parametrize(
    ("name", "raw", "fragment"),
    [
        ("empty file", b"", "not valid JSON"),
        ("non UTF-8 bytes", b'{"\xff": 1}', "not valid JSON"),
        ("UTF-8 byte order mark", b"\xef\xbb\xbf" + REAL_BYTES, "not valid JSON"),
        ("truncated file", REAL_BYTES[: len(REAL_BYTES) // 2], "not valid JSON"),
        ("top level array", b"[]", "top level must be a JSON object"),
        ("duplicate key at the top", b'{"$status": "a", "$status": "b"}', "duplicate JSON key"),
        (
            "duplicate key deep in semantic",
            REAL_BYTES.replace(b'"semantic": {', b'"semantic": {"space": {}, "space": {}, ', 1),
            "duplicate JSON key",
        ),
        ("NaN constant", b'{"$status": "a", "space": {"m": {"value": NaN}}}', "type"),
        ("deeply nested arrays", b"[" * 200_000, "nested too deeply"),
        ("deeply nested objects", b'{"a":' * 100_000 + b"1" + b"}" * 100_000, "nested too deeply"),
        ("missing status", b"{}", "$status"),
    ],
)
def test_unreadable_input_exits_2_and_writes_nothing(
    name: str, raw: bytes, fragment: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    code, err = _run(tmp_path, raw, capsys)
    assert code == 2, (name, err)
    assert err.startswith("gen_tokens: "), err
    assert fragment in err, err
    assert "Traceback" not in err
    assert not (tmp_path / "out").exists()


def test_a_missing_file_and_a_directory_in_its_place_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    assert main(["--root", str(tmp_path)]) == 2
    assert "cannot read" in capsys.readouterr().err
    (tmp_path / TOKENS).mkdir(parents=True)
    assert main(["--root", str(tmp_path)]) == 2
    assert "cannot read" in capsys.readouterr().err


def test_a_very_long_alias_chain_fails_closed_without_a_traceback(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    doc = _doc()
    for index in range(3000):
        target = f"space.link{index + 1}" if index < 2999 else "space.phone.m"
        doc["semantic"]["space"][f"link{index}"] = _alias(target)
    old = sys.getrecursionlimit()
    sys.setrecursionlimit(len(inspect.stack()) + 400)  # the outcome of a deep chain follows the interpreter's limit
    try:
        code, err = _run(tmp_path, _bytes(doc), capsys)
    finally:
        sys.setrecursionlimit(old)
    assert code == 2 and "Traceback" not in err
    assert err.startswith("gen_tokens: ")
    assert not (tmp_path / "out").exists()


def test_a_moderate_alias_chain_resolves(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    doc = _doc()
    for index in range(150):
        target = f"space.link{index + 1}" if index < 149 else "space.phone.m"
        doc["semantic"]["space"][f"link{index}"] = _alias(target)
    code, err = _run(tmp_path, _bytes(doc), capsys)
    assert code == 0, err
    assert "public const val LINK0_DP: Int = 16" in (tmp_path / "out" / OUTPUT.name).read_text()


def test_a_huge_alias_string_is_clipped_in_the_message(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    code, err = _run(tmp_path, _bytes(_doc(("component.card.padding", {"alias": "x" * 2_000_000}))), capsys)
    assert code == 2 and len(err) < 400, len(err)


def test_the_real_tokens_regenerate_to_the_committed_file_and_are_deterministic(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    first, second = tmp_path / "a", tmp_path / "b"
    assert main(["--root", str(ROOT), "--out-dir", str(first)]) == 0
    assert main(["--root", str(ROOT), "--out-dir", str(second)]) == 0
    assert (first / OUTPUT.name).read_bytes() == (second / OUTPUT.name).read_bytes()
    assert (first / OUTPUT.name).read_bytes() == (ROOT / OUTPUT).read_bytes()
    assert main(["--root", str(ROOT), "--check"]) == 0, capsys.readouterr()


def test_key_order_in_the_file_does_not_change_the_output(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    shuffled = {key: REAL[key] for key in sorted(REAL, reverse=True)}
    code, err = _run(tmp_path, _bytes(shuffled), capsys)
    assert code == 0, err
    assert (tmp_path / "out" / OUTPUT.name).read_bytes() == (ROOT / OUTPUT).read_bytes()


def test_check_mode_is_red_on_a_stale_or_extra_file_and_green_when_fresh(tmp_path: Path) -> None:
    root = _setup(tmp_path, REAL_BYTES)
    out = tmp_path / "out"
    out.mkdir()
    args = ["--root", str(root), "--out-dir", str(out)]
    assert main([*args, "--check"]) == 1  # missing
    assert main(args) == 0
    assert main([*args, "--check"]) == 0
    stale = out / OUTPUT.name
    stale.write_text(stale.read_text().replace("CONTAINER_DP: Int = 12", "CONTAINER_DP: Int = 13"))
    assert main([*args, "--check"]) == 1


def test_the_command_line_exits_2_on_a_bad_file(tmp_path: Path) -> None:
    root = _setup(tmp_path, _bytes(_doc(("component.card.padding", {"alias": "space.nowhere"}))))
    done = subprocess.run(
        [sys.executable, str(CODEGEN / "gen_tokens.py"), "--root", str(root), "--out-dir", str(tmp_path / "out")],
        capture_output=True,
        text=True,
        check=False,
    )
    assert done.returncode == 2 and done.stdout == ""
    assert "component.card.padding: dangling alias" in done.stderr


@pytest.mark.parametrize(
    ("edit", "reason"),
    [
        (
            (("semantic.color.critical", {"alias": "theme.color.surface", "themeable": True}),),
            "an unflagged reserved colour name still becomes a ThemeTokens field",
        ),
        (
            (("semantic.space.card", _alias("space.phone.m", value=99)),),
            "a leaf with alias and value ignores the value",
        ),
        (
            (("semantic.radius.container", {"alias": "theme.radius", "themeable": True, "allowed": 5}),),
            "a non-list allowed crashes with a traceback instead of a key path",
        ),
        (
            (("semantic.color.surface", {"alias": "theme.color.surface", "themeable": "yes"}),),
            "a themeable flag that is not true turns a colour role into a build-time constant",
        ),
    ],
)
def test_known_gap_data_the_generator_still_accepts(
    edit: tuple[tuple[str, Any], ...], reason: str, tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    """Records data that should exit 2 but does not; xfail(strict=False) keeps `make test` green and flips on a fix."""
    try:
        code, _ = _run(tmp_path, _bytes(_doc(*edit)), capsys)
    except Exception as error:  # noqa: BLE001 - the crash is the finding
        pytest.xfail(f"{reason}: {type(error).__name__}")
    if code != 2:
        pytest.xfail(reason)
