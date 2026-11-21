#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Write reference/cases.txt for DotMatrixReferenceTest from the UI designer's reference rasteriser (dm_raster.py).

The cases are NOT produced by the Kotlin code under test. For every character of both size classes, every icon and a
set of strings, the reference draws the picture in several tiles (odd width and height, the 200x100 maximum, the
exact-fit tile, one px wider than exact) and decides which tiles are too narrow or too short. Each line is

    T <size> <utf-8 hex of the text> <w> <h> <align> ok <first 32 hex of sha256 of the golden-format text>
    T <size> <hex> <w> <h> <align> wide <needed> <available>      (the reference refuses: text wider than the tile)
    T <size> <hex> <w> <h> <align> tall <needed> <available>      (the reference refuses: needs a taller tile)
    I <icon name> <w> <h> <align> ok|wide|tall ...                (same, for an icon)
    M <size> <hex> <width>                                        (visible width: the reference's trim_width)

The golden format is the one of the T1.254 goldens: "<w> <h>\\n" and one row of hex digits per pixel row.

Usage: gen_reference_cases.py REFERENCE_DIR   (the folder with dm_raster.py and glyphs/; writes next to this script)
"""

import argparse
import hashlib
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
MAX_W, MAX_H = 200, 100
STRINGS = {
    "xl": ["20", "43", "12:3", "1-1", "--", "::", "111", "000", "88", "7:7", " 2", "2 ", "1 1", "   9", "10", "01"],
    "s": [
        "Tue 20", "Wed 31", "12c", "--c", "100%", "a.b!c?", "   x", "x ", " x ", "+5%", "Hello World!", "jqypg",
        "MMMMMMMMMM", "WWWWWWWWWWWWWWW", "ABCDEFGHIJKLMNO", "PQRSTUVWXYZ", "abcdefghijklmno", "pqrstuvwxyz",
        "0123456789", ":-+%!?.", "i l I1", "Mon 1", "Thu 02 Jan", "a  b",
    ],
}  # fmt: skip


def golden_text(raster, src, tile_def):
    w, h, align = tile_def
    tile = raster.Buf(w, h)
    raster.place(tile, src, {"x": 0, "w": w, "align": align})
    rows = ["".join("0123456789abcdef"[v] for v in row) for row in tile.px]
    return f"{w} {h}\n" + "\n".join(rows) + "\n"


def fits_height(src, h):
    ay = h // 2 - src.cc
    return ay >= 0 and ay + src.h <= h


def lines_for(raster, label, src):
    """The case lines of one drawing; `label` is the leading columns (kind, size, content)."""
    out = []
    width = src.w
    first = next(h for h in range(1, MAX_H + 1) if fits_height(src, h))
    if not all(fits_height(src, h) for h in range(first, MAX_H + 1)):
        raise SystemExit(f"{label}: the smallest tile height is not monotone")
    if width > MAX_W:
        return out
    tiles = [(161, 81, "centre"), (MAX_W, MAX_H, "left"), (width, first, "centre"), (width + 1, first, "centre")]
    for w, h, align in tiles:
        if w > MAX_W or h > MAX_H or w < width or not fits_height(src, h):
            continue
        digest = hashlib.sha256(golden_text(raster, src, (w, h, align)).encode("utf-8")).hexdigest()[:32]
        out.append(f"{label} {w} {h} {align} ok {digest}")
    if width > 1:
        out.append(f"{label} {width - 1} {first} centre wide {width} {width - 1}")
    if first > 1:
        out.append(f"{label} {width} {first - 1} centre tall {first} {first - 1}")
    return out


def main(argv):
    parser = argparse.ArgumentParser(description=(__doc__ or "").splitlines()[0])
    parser.add_argument("reference", type=Path)
    args = parser.parse_args(argv)
    sys.path.insert(0, str(args.reference))
    import dm_raster  # the reference implementation

    glyphs, _face = dm_raster.load()
    out = []
    for size in ("xl", "s"):
        chars = list(glyphs["sizes"][size]["charset"]) + STRINGS[size]
        for text in chars:
            src = dm_raster.text_buf(glyphs, text, size)
            hexed = text.encode("utf-8").hex()
            out.append(f"M {size} {hexed} {src.w}")
            out += lines_for(dm_raster, f"T {size} {hexed}", src)
    for name in glyphs["icons"]:
        out += lines_for(dm_raster, f"I {name}", dm_raster.icon_buf(glyphs, name))
    target = HERE / "reference"
    target.mkdir(exist_ok=True)
    (target / "cases.txt").write_text("\n".join(out) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
