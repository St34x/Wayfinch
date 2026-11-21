# SPDX-License-Identifier: Apache-2.0
"""tools/codegen: gen_pixel_glyphs writes PixelGlyphs.kt from glyphs_pixel_v6.json (T1.422); the committed file is fresh
and every broken rule of the json exits 2 without writing."""

import json
import re
import shutil
from pathlib import Path

import pytest
from gen_pixel_glyphs import JSON_REL, OUT_REL, main, parse, render

ROOT = Path(__file__).resolve().parents[3]


def _scratch(base: Path, text: str | None = None) -> Path:
    """A root with the json (the committed copy, or `text`) and the committed PixelGlyphs.kt."""
    (base / JSON_REL).parent.mkdir(parents=True)
    (base / JSON_REL).write_text((ROOT / JSON_REL).read_text(encoding="utf-8") if text is None else text)
    (base / OUT_REL).parent.mkdir(parents=True)
    shutil.copyfile(ROOT / OUT_REL, base / OUT_REL)
    return base


def test_the_committed_file_is_what_the_generator_writes() -> None:
    assert main(["--root", str(ROOT), "--check"]) == 0
    text = render(parse((ROOT / JSON_REL).read_text(encoding="utf-8")))
    assert (ROOT / OUT_REL).read_text(encoding="utf-8") == text


def test_an_edit_of_the_generated_file_fails_the_check(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    root = _scratch(tmp_path)
    out = root / OUT_REL
    out.write_text(out.read_text(encoding="utf-8").replace("0198", "0199", 1), encoding="utf-8")
    assert main(["--root", str(root), "--check"]) == 1
    assert '+            off = "0000 0198' in capsys.readouterr().out
    assert main(["--root", str(root)]) == 0 and main(["--root", str(root), "--check"]) == 0


def test_a_missing_file_fails_the_check(tmp_path: Path) -> None:
    root = _scratch(tmp_path)
    (root / OUT_REL).unlink()
    assert main(["--root", str(root), "--check"]) == 1


def test_rows_are_hex_with_the_left_cell_as_the_top_bit() -> None:
    icons = {"a": {"n": 11, "off": ["#.........#"] + ["." * 11] * 10, "on": ["#" * 11] * 11}}
    [(name, off, on)] = parse(json.dumps({"box_dp": {"16": 24, "11": 16, "32": 48}, "icons": icons}))
    assert name == "a" and off.split()[0] == "401" and off.split()[1] == "000" and on.split() == ["7ff"] * 11


def test_a_32_cell_row_is_eight_hex_digits_and_keeps_the_top_bit() -> None:
    icons = {"h": {"n": 32, "off": ["#" + "." * 31] + ["." * 31 + "#"] * 31, "on": ["#" * 32] * 32}}
    [(_, off, on)] = parse(json.dumps({"box_dp": {"16": 24, "11": 16, "32": 48}, "icons": icons}))
    assert off.split()[0] == "80000000" and off.split()[1] == "00000001" and on.split() == ["ffffffff"] * 32


def test_a_32_row_form_is_split_so_no_line_passes_120_and_the_words_join_back() -> None:
    words = " ".join(f"{i:08x}" for i in range(32))
    text = render([("h", words, words)])
    assert max(len(line) for line in text.splitlines()) <= 120
    off_block = text.split("off =")[1].split("on =")[0]
    assert "".join(re.findall(r'"([0-9a-f ]+)"', off_block)) == words
    short = " ".join(["0000"] * 16)
    assert f'off = "{short}",' in render([("a", short, short)])  # a 16-row form stays on one line


def _broken(change: str) -> str:
    data = json.loads((ROOT / JSON_REL).read_text(encoding="utf-8"))
    home = data["icons"]["home"]
    if change == "box":
        data["box_dp"]["11"] = 18
    elif change == "n":
        home["n"] = 12
    elif change == "rows":
        home["off"] = home["off"][:-1]
    elif change == "cell":
        home["on"][3] = home["on"][3].replace(".", "x", 1)
    elif change == "width":
        home["on"][3] += "."
    elif change == "name":
        data["icons"]["Home"] = data["icons"].pop("home")
    return json.dumps(data)


@pytest.mark.parametrize("change", ["box", "n", "rows", "cell", "width", "name", "not json"])
def test_a_broken_json_exits_2_and_writes_nothing(tmp_path: Path, change: str) -> None:
    root = _scratch(tmp_path, "{" if change == "not json" else _broken(change))
    before = (root / OUT_REL).read_bytes()
    assert main(["--root", str(root)]) == 2
    assert (root / OUT_REL).read_bytes() == before
