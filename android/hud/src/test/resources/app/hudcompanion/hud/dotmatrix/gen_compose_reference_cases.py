#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Write reference/compose-cases.txt for TileComposeReferenceTest from the UI designer's reference rasteriser.

The cases are NOT produced by the Kotlin code under test. A seeded random generator lays out 1 to 5 elements (text at
both size classes, icons, glances with a random gap) left to right in a tile, boxes touching or apart, boxes exactly
as wide as their piece, one px narrower or wider, and tiles of several heights. The reference (`dm_raster.place`)
draws every element; the first element whose piece is wider than its box or that does not fit the tile's height is
the refusal. Each line is

    C <w> <h> <element>;<element>... ok <first 32 hex of sha256 of the golden-format text>
    C <w> <h> <element>;<element>... wide <index>      (the piece of that element is wider than its box)
    C <w> <h> <element>;<element>... tall <index>      (the piece does not fit the tile's height)

with elements `t,<size>,<utf-8 hex>,<x>,<w>,<align>`, `i,<icon>,<x>,<w>,<align>` and
`g,<icon or ->,<utf-8 hex or ->,<gap>,<x>,<w>,<align>`.

Usage: gen_compose_reference_cases.py REFERENCE_DIR   (the folder with dm_raster.py and glyphs/; writes next to
this script)
"""

import argparse
import hashlib
import random
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SEED = 255
CASES = 500
MAX_W = 200
HEIGHTS = (18, 21, 22, 24, 25, 30, 50, 71, 100)
ALIGNS = ("left", "centre", "right")
TEXTS = {
    "s": ("Tue 20", "10:42", "G 87 %", "R 36 %", "P 64 %", "Mon 2", "12c", "--c", "100%", "07:30", "Hi", "a b", "jy"),
    "xl": ("20", "43", "12:3", "1-1", "8"),
}


def golden_digest(tile):
    rows = ["".join("0123456789abcdef"[v] for v in row) for row in tile.px]
    text = f"{tile.w} {tile.h}\n" + "\n".join(rows) + "\n"
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:32]


def random_piece(raster, glyphs, face, rnd):
    """One element's drawing and its encoded form (without the box columns)."""
    kind = rnd.choice("ttigg")
    if kind == "t":
        size = rnd.choice(("s", "s", "xl"))
        text = rnd.choice(TEXTS[size])
        return raster.text_buf(glyphs, text, size), f"t,{size},{text.encode().hex()}"
    if kind == "i":
        name = rnd.choice(sorted(glyphs["icons"]))
        return raster.icon_buf(glyphs, name), f"i,{name}"
    icon = rnd.choice(sorted(glyphs["icons"]) + [None])
    text = rnd.choice(TEXTS["s"] + (None,)) if icon else rnd.choice(TEXTS["s"])
    gap = rnd.randint(0, 9)
    shown = dict(face, glance_gap_px=gap)
    src = raster.glance_buf(glyphs, shown, raster.Glance(icon, text))
    hexed = text.encode().hex() if text else "-"
    return src, f"g,{icon or '-'},{hexed},{gap}"


def box_width(src, rnd):
    if rnd.random() < 0.8:
        return max(1, src.w + rnd.choice((-1, 0, 0, 0, 1, 2, 5)))
    return rnd.randint(1, 80)


def fits(src, box, height):
    ay = height // 2 - src.cc
    return ay >= 0 and ay + src.h <= height and src.w <= box


def build_case(raster, glyphs, face, rnd):
    """The line of one random layout, or None when it does not fit 200 px."""
    cursor, placed = 0, []
    for _ in range(rnd.randint(1, 5)):
        src, head = random_piece(raster, glyphs, face, rnd)
        x = cursor + rnd.choice((0, 0, 0, 1, 3))
        width = box_width(src, rnd)
        placed.append((src, head, x, width, rnd.choice(ALIGNS)))
        cursor = x + width
    tile_w = cursor + rnd.choice((0, 0, 1, 4))
    if tile_w > MAX_W:
        return None
    height = rnd.choice(HEIGHTS)
    elements = ";".join(f"{head},{x},{w},{align}" for _src, head, x, w, align in placed)
    prefix = f"C {tile_w} {height} {elements}"
    tile = raster.Buf(tile_w, height)
    for index, (src, _head, x, w, align) in enumerate(placed):
        if src.w > w:
            return f"{prefix} wide {index}"
        if not fits(src, w, height):
            return f"{prefix} tall {index}"
        raster.place(tile, src, {"x": x, "w": w, "align": align})
    return f"{prefix} ok {golden_digest(tile)}"


def main(argv):
    parser = argparse.ArgumentParser(description=(__doc__ or "").splitlines()[0])
    parser.add_argument("reference", type=Path)
    args = parser.parse_args(argv)
    sys.path.insert(0, str(args.reference))
    import dm_raster  # the reference implementation

    glyphs, face = dm_raster.load()
    rnd = random.Random(SEED)  # noqa: S311 - a seeded, reproducible layout generator, nothing secret
    out = []
    while len(out) < CASES:
        line = build_case(dm_raster, glyphs, face, rnd)
        if line is not None:
            out.append(line)
    (HERE / "reference").mkdir(exist_ok=True)
    (HERE / "reference" / "compose-cases.txt").write_text("\n".join(out) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
