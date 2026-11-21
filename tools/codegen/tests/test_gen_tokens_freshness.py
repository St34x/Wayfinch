# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: gen_tokens output is byte-deterministic and `--check` catches any edit of Tokens.kt (QA of T1.250)."""

import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path
from typing import Any

import pytest
from gen_kotlin import check
from gen_tokens import render

CODEGEN = Path(__file__).resolve().parents[1]
ROOT = CODEGEN.parents[1]
TOKENS = ROOT / "android/ui-tokens/tokens.json"
COMMITTED = ROOT / "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated/Tokens.kt"
OUT_REL = "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated"


def _run(*args: str | Path, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    argv = [sys.executable, str(CODEGEN / "gen_tokens.py"), *map(str, args)]
    return subprocess.run(argv, capture_output=True, text=True, check=False, env=env)


def _scratch(base: Path, tokens_text: str | None = None, kt: bytes | None = None) -> Path:
    """A root with tokens.json (a copy, or `tokens_text`) and Tokens.kt (the committed bytes, or `kt`)."""
    (base / "android/ui-tokens").mkdir(parents=True)
    text = TOKENS.read_text(encoding="utf-8") if tokens_text is None else tokens_text
    (base / "android/ui-tokens/tokens.json").write_text(text, encoding="utf-8", newline="")
    (base / OUT_REL).mkdir(parents=True)
    (base / OUT_REL / "Tokens.kt").write_bytes(COMMITTED.read_bytes() if kt is None else kt)
    return base


def _shuffled(node: Any, seed: int) -> Any:
    """The same JSON with the keys of every object in another, seed-dependent order."""
    if not isinstance(node, dict):
        return node
    keys = sorted(node, key=lambda key: hashlib.sha256(f"{seed}/{key}".encode()).digest())
    return {key: _shuffled(node[key], seed) for key in keys}


def test_two_runs_write_identical_bytes_whatever_the_hash_seed(tmp_path: Path) -> None:
    outputs = []
    for number, seed in enumerate(("0", "1", "4242", "random")):
        root = _scratch(tmp_path / str(number))
        (root / OUT_REL / "Tokens.kt").unlink()
        env = {**os.environ, "PYTHONHASHSEED": seed}
        assert _run("--root", root, env=env).returncode == 0
        outputs.append((root / OUT_REL / "Tokens.kt").read_bytes())
    assert len(set(outputs)) == 1 and outputs[0] == COMMITTED.read_bytes()


def test_a_second_write_over_the_first_changes_nothing(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    kt = root / OUT_REL / "Tokens.kt"
    assert _run("--root", root).returncode == 0
    first = kt.read_bytes()
    assert _run("--root", root).returncode == 0
    assert kt.read_bytes() == first == COMMITTED.read_bytes()


@pytest.mark.parametrize("seed", range(8))
def test_output_ignores_the_key_order_at_every_depth(seed: int) -> None:
    data = json.loads(TOKENS.read_text(encoding="utf-8"))
    assert render(_shuffled(data, seed)) == render(data) == COMMITTED.read_text(encoding="utf-8")


def test_output_ignores_the_member_order_of_object_values() -> None:
    forward = {"$status": "s", "space": {"margin": {"value": {"x": 1, "y": 2, "font": "f"}, "unit": "px"}}}
    backward = {"$status": "s", "space": {"margin": {"unit": "px", "value": {"font": "f", "y": 2, "x": 1}}}}
    assert render(forward) == render(backward)


def test_formatting_of_tokens_json_does_not_change_the_output_or_the_check(tmp_path: Path) -> None:
    data = json.loads(TOKENS.read_text(encoding="utf-8"))
    for number, text in enumerate((
        json.dumps(data, indent=4, ensure_ascii=True) + "\n",
        json.dumps(data, separators=(",", ":")),
        json.dumps(data, indent=2).replace("\n", "\r\n"),
        json.dumps(data, indent="\t", ensure_ascii=False),
        json.dumps(_shuffled(data, 7), indent=1),
    )):
        done = _run("--check", "--root", _scratch(tmp_path / str(number), text))
        assert done.returncode == 0, (number, done.stdout + done.stderr)


def _edit_first_byte(kt: bytes) -> bytes:
    return bytes([kt[0] ^ 1]) + kt[1:]


def _edit_middle_byte(kt: bytes) -> bytes:
    middle = kt.index(b"0xFF") + 4
    return kt[:middle] + bytes([kt[middle] ^ 1]) + kt[middle + 1 :]


def _edit_a_digit_of_a_size(kt: bytes) -> bytes:
    at = kt.index(b": Int = ") + len(b": Int = ")
    return kt[:at] + bytes([kt[at] ^ 1]) + kt[at + 1 :]


def _drop_the_last_newline(kt: bytes) -> bytes:
    return kt[:-1]


def _add_a_trailing_space(kt: bytes) -> bytes:
    return kt.rstrip(b"\n") + b" \n"


def _add_a_blank_line_at_the_end(kt: bytes) -> bytes:
    return kt + b"\n"


def _swap_a_space_for_a_tab(kt: bytes) -> bytes:
    return kt.replace(b"    public", b"\tpublic", 1)


def _use_crlf_line_ends(kt: bytes) -> bytes:
    return kt.replace(b"\n", b"\r\n")


def _prefix_a_byte_order_mark(kt: bytes) -> bytes:
    return b"\xef\xbb\xbf" + kt


def _delete_one_byte_inside_a_name(kt: bytes) -> bytes:
    at = kt.index(b"TOKENS_STATUS") + 3
    return kt[:at] + kt[at + 1 :]


def _truncate_to_nothing(kt: bytes) -> bytes:
    return b""


def _replace_a_letter_by_a_look_alike(kt: bytes) -> bytes:
    return kt.replace(b"public object Color", b"public object C\xd0\xbelor", 1)  # Cyrillic o, two bytes for one


def _flip_the_case_of_a_hex_digit(kt: bytes) -> bytes:
    return kt.replace(b"0xFF00FF00", b"0xFF00fF00", 1)


EDITS = [
    _flip_the_case_of_a_hex_digit,
    _edit_first_byte,
    _edit_middle_byte,
    _edit_a_digit_of_a_size,
    _drop_the_last_newline,
    _add_a_trailing_space,
    _add_a_blank_line_at_the_end,
    _swap_a_space_for_a_tab,
    _use_crlf_line_ends,
    _prefix_a_byte_order_mark,
    _delete_one_byte_inside_a_name,
    _truncate_to_nothing,
    _replace_a_letter_by_a_look_alike,
]


@pytest.mark.parametrize("edit", EDITS, ids=lambda edit: edit.__name__.lstrip("_"))
def test_check_catches_a_small_edit_of_the_generated_file_and_leaves_it_alone(tmp_path: Path, edit: Any) -> None:
    edited = edit(COMMITTED.read_bytes())
    assert edited != COMMITTED.read_bytes()
    root = _scratch(tmp_path, kt=edited)
    done = _run("--check", "--root", root)
    assert done.returncode == 1, done.stdout + done.stderr
    assert "is stale" in done.stderr and "python3 tools/codegen/gen_tokens.py" in done.stderr
    assert (root / OUT_REL / "Tokens.kt").read_bytes() == edited  # --check never writes
    assert _run("--root", root).returncode == 0  # the regenerate command it names repairs the file
    assert (root / OUT_REL / "Tokens.kt").read_bytes() == COMMITTED.read_bytes()
    assert _run("--check", "--root", root).returncode == 0


def test_a_single_byte_change_at_every_position_of_a_short_file_is_stale(tmp_path: Path, capsys: Any) -> None:
    text = render({"$status": "s", "size": {"icon": {"value": 24, "unit": "px"}}})
    good = text.encode("utf-8")
    kt = tmp_path / "Tokens.kt"
    misses = []
    for index in range(len(good)):
        for mask in (0x01, 0x20):  # 0x20 flips the case of a letter
            kt.write_bytes(good[:index] + bytes([good[index] ^ mask]) + good[index + 1 :])
            if check(kt, text, "regenerate") != 1:
                misses.append((index, mask))
    capsys.readouterr()
    kt.write_bytes(good)
    assert misses == [] and check(kt, text, "regenerate") == 0


def test_a_note_edit_in_tokens_json_makes_the_generated_file_stale(tmp_path: Path) -> None:
    data = json.loads(TOKENS.read_text(encoding="utf-8"))
    data["hud"]["canvas"]["note"] = data["hud"]["canvas"].get("note", "") + "!"
    done = _run("--check", "--root", _scratch(tmp_path, json.dumps(data)))
    assert done.returncode == 1 and "is stale" in done.stderr


def _plant(kind: str, directory: Path) -> None:
    if kind == "subdirectory":
        (directory / "sub").mkdir()
    elif kind == "hidden file":
        (directory / ".hidden").write_text("x", encoding="utf-8")
    elif kind == "dangling symlink":
        (directory / "dangling.kt").symlink_to(directory / "nowhere")
    else:
        (directory / "Tokens.kt.orig").write_bytes(b"")  # a leftover of a merge or an editor


@pytest.mark.parametrize("kind", ["subdirectory", "hidden file", "dangling symlink", "backup file"])
def test_an_entry_other_than_the_generated_file_in_its_directory_fails_the_check(tmp_path: Path, kind: str) -> None:
    root = _scratch(tmp_path)
    _plant(kind, root / OUT_REL)
    done = _run("--check", "--root", root)
    assert done.returncode == 1
    assert "not written by the generator" in done.stderr, done.stderr


def test_a_directory_in_place_of_the_generated_file_fails_the_check(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    (root / OUT_REL / "Tokens.kt").unlink()
    (root / OUT_REL / "Tokens.kt").mkdir()
    done = _run("--check", "--root", root)
    assert done.returncode == 1 and "not a regular file" in done.stderr


def test_a_failed_run_leaves_an_existing_generated_file_untouched(tmp_path: Path) -> None:
    root = _scratch(tmp_path, '{"$status": "s", "size": {"a": {"value": 1.5}}}')
    before = (root / OUT_REL / "Tokens.kt").read_bytes()
    done = _run("--root", root)
    assert done.returncode == 2 and "size.a.value" in done.stderr
    assert (root / OUT_REL / "Tokens.kt").read_bytes() == before


def test_a_string_that_cannot_be_encoded_exits_2_and_keeps_the_generated_file(tmp_path: Path) -> None:
    root = _scratch(tmp_path, '{"$status": "s", "label": {"a": {"value": "\\ud800"}}}')
    before = (root / OUT_REL / "Tokens.kt").read_bytes()
    done = _run("--root", root)
    assert done.returncode == 2, done.stderr[-300:]
    assert (root / OUT_REL / "Tokens.kt").read_bytes() == before


def test_a_pathologically_deep_tokens_file_exits_2(tmp_path: Path) -> None:
    text = '{"$status": "s", "g": ' + '{"g": ' * 20_000 + "{}" + "}" * 20_000 + "}"
    done = _run("--check", "--root", _scratch(tmp_path, text))
    assert done.returncode == 2, done.stderr[-300:]


def test_a_missing_generated_directory_fails_the_check_and_the_write_creates_it(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    (root / OUT_REL / "Tokens.kt").unlink()
    (root / OUT_REL).rmdir()
    assert _run("--check", "--root", root).returncode == 1  # the directory itself is missing
    assert _run("--root", root).returncode == 0 and (root / OUT_REL / "Tokens.kt").is_file()
