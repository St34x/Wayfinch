# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: gen_tokens.py on a scratch root, as `make check-codegen` calls it (T1.250)."""

import json
import shutil
import subprocess
import sys
from pathlib import Path

CODEGEN = Path(__file__).resolve().parents[1]
ROOT = CODEGEN.parents[1]
TOKENS = ROOT / "android/ui-tokens/tokens.json"
COMMITTED = ROOT / "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated/Tokens.kt"
OUT_REL = "android/ui-tokens/src/main/kotlin/app/hudcompanion/uitokens/generated"


def _run(*args: str | Path) -> subprocess.CompletedProcess[str]:
    argv = [sys.executable, str(CODEGEN / "gen_tokens.py"), *map(str, args)]
    return subprocess.run(argv, capture_output=True, text=True, check=False)


def _scratch(tmp_path: Path, text: str | None = None) -> Path:
    """A root holding a copy of tokens.json (or `text`) and the committed Tokens.kt."""
    (tmp_path / "android/ui-tokens").mkdir(parents=True)
    if text is None:
        shutil.copy(TOKENS, tmp_path / "android/ui-tokens/tokens.json")
    else:
        (tmp_path / "android/ui-tokens/tokens.json").write_text(text, encoding="utf-8")
    (tmp_path / OUT_REL).mkdir(parents=True)
    shutil.copy(COMMITTED, tmp_path / OUT_REL / "Tokens.kt")
    return tmp_path


def test_unchanged_copy_reproduces_the_committed_file(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    (root / OUT_REL / "Tokens.kt").unlink()
    done = _run("--root", root)
    assert done.returncode == 0, done.stderr
    assert (root / OUT_REL / "Tokens.kt").read_bytes() == COMMITTED.read_bytes()


def test_the_real_tree_is_fresh() -> None:
    done = _run("--check")
    assert done.returncode == 0, done.stdout + done.stderr
    assert "matches the generator" in done.stdout


def test_check_passes_on_a_fresh_scratch_tree(tmp_path: Path) -> None:
    assert _run("--check", "--root", _scratch(tmp_path)).returncode == 0


def test_a_tokens_edit_without_regeneration_fails_the_check(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    data = json.loads(TOKENS.read_text(encoding="utf-8"))
    data["size"]["hud"]["icon"]["value"] = 32
    (root / "android/ui-tokens/tokens.json").write_text(json.dumps(data, indent=2), encoding="utf-8")
    done = _run("--check", "--root", root)
    assert done.returncode == 1
    assert "is stale" in done.stderr and "python3 tools/codegen/gen_tokens.py" in done.stderr
    assert "+        public const val ICON_PX: Int = 32" in done.stdout


def test_a_hand_edit_of_the_generated_file_fails_the_check(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    kt = root / OUT_REL / "Tokens.kt"
    kt.write_text(kt.read_text(encoding="utf-8").replace("0xFF00FF00", "0xFF00FE00", 1), encoding="utf-8")
    done = _run("--check", "--root", root)
    assert done.returncode == 1 and "is stale" in done.stderr


def test_a_missing_generated_file_fails_the_check(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    (root / OUT_REL / "Tokens.kt").unlink()
    done = _run("--check", "--root", root)
    assert done.returncode == 1 and "is missing" in done.stderr


def test_a_second_file_in_the_generated_directory_fails_the_check(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    (root / OUT_REL / "Extra.kt").write_text("// by hand\n", encoding="utf-8")
    done = _run("--check", "--root", root)
    assert done.returncode == 1 and "Extra.kt" in done.stderr


def test_a_symlink_in_place_of_the_file_fails_the_check_and_is_replaced_on_write(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    kt = root / OUT_REL / "Tokens.kt"
    target = tmp_path / "elsewhere.kt"
    shutil.copy(kt, target)
    kt.unlink()
    kt.symlink_to(target)
    assert _run("--check", "--root", root).returncode == 1
    target.write_text("untouched\n", encoding="utf-8")
    assert _run("--root", root).returncode == 0
    assert not kt.is_symlink() and kt.read_bytes() == COMMITTED.read_bytes()
    assert target.read_text(encoding="utf-8") == "untouched\n"


def test_a_bad_token_exits_2_with_the_key_path_in_both_modes(tmp_path: Path) -> None:
    data = json.loads(TOKENS.read_text(encoding="utf-8"))
    data["color"]["hud"]["fg"]["value"] = "#GG0000"
    root = _scratch(tmp_path, json.dumps(data))
    for mode in ([], ["--check"]):
        done = _run("--root", root, *mode)
        assert done.returncode == 2
        assert "android/ui-tokens/tokens.json: color.hud.fg.value: malformed colour" in done.stderr
    assert (root / OUT_REL / "Tokens.kt").read_bytes() == COMMITTED.read_bytes()


def test_unreadable_or_invalid_input_exits_2(tmp_path: Path) -> None:
    missing = _run("--root", tmp_path)
    assert missing.returncode == 2 and "tokens.json" in missing.stderr
    for number, text in enumerate(
        ("{", '{"$status": "a", "$status": "b"}', "[1]", '{"$status": "x", "size": {"a": NaN}}'),
    ):
        done = _run("--root", _scratch(tmp_path / str(number), text))
        assert done.returncode == 2, text
        assert done.stderr.startswith("gen_tokens: "), done.stderr


def test_check_codegen_runs_the_generator_check() -> None:
    recipe = (ROOT / "mk/codegen.mk").read_text(encoding="utf-8")
    assert "\t$(PY) tools/codegen/gen_tokens.py --check\n" in recipe
