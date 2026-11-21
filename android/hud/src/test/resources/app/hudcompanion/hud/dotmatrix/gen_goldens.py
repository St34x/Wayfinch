#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Write the golden tiles of T1.254 and T1.255p from the UI designer's reference rasteriser (dm_raster.py, T1.252).

The goldens are NOT produced by the Kotlin code under test: they come from the independent Python reference that the
Kotlin port must reproduce byte for byte. Format of a golden file: first line `<width> <height>`, then one line per
pixel row, one hex digit (the 4-bit grey level) per pixel.

Usage: gen_goldens.py REFERENCE_DIR   (the directory that holds dm_raster.py and its glyphs/ folder, from the
                                       designer's mockup set; writes golden/ next to this script)
"""

import argparse
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
# name, kind ("text" or "icon"), content, size ("xl"/"s", text only), tile width, tile height, align
CASES = (
    ("20", "text", "20", "xl", 160, 80, "centre"),
    ("43", "text", "43", "xl", 160, 80, "centre"),
    ("tue-20", "text", "Tue 20", "s", 100, 24, "left"),
    ("12c", "text", "12c", "s", 76, 24, "centre"),
    ("minus-minus-c", "text", "--c", "s", 76, 24, "centre"),
    ("link-on", "icon", "link-on", None, 24, 24, "centre"),
    ("link-wait", "icon", "link-wait", None, 24, 24, "centre"),
    ("link-off", "icon", "link-off", None, 24, 24, "centre"),
    ("link-on-right", "icon", "link-on", None, 60, 24, "right"),
)
# T1.255p composed tiles: name, tile width, tile height, elements (kind, content, x, w, align); kind "s" = text at
# size s, "icon", or "glance" (content = (icon or None, text or None), gap = the face's glance_gap_px). Glasses battery
# items use the GD-BAT-1 text form; no case-charge item on the glasses side (operator 2026-11-09).
COMPOSE_CASES = (
    ("compose-clock-date", 160, 24, (("s", "10:42", 0, 80, "left"), ("s", "Mon 2", 80, 80, "right"))),
    ("compose-battery-gp", 160, 24, (("s", "G 87 %", 0, 84, "left"), ("s", "P 64 %", 84, 76, "right"))),
    (
        "compose-battery-grp",
        200,
        24,
        (("s", "G 87 %", 0, 66, "left"), ("s", "R 36 %", 66, 68, "centre"), ("s", "P 64 %", 134, 66, "right")),
    ),
    (
        "compose-alarm-link",
        160,
        24,
        (("glance", ("alarm", "07:30"), 0, 100, "left"), ("icon", "link-wait", 100, 60, "right")),
    ),
)
# The face's own `top` tile (dotmatrix.face.json) compiled by the reference with these values.
FACE_TOP = ("compose-face-top", {"weekday_day": "Tue 20", "glances": {"corner": ("link-on", None)}})


def as_text(tile):
    rows = ["".join("0123456789abcdef"[v] for v in row) for row in tile.px]
    return f"{tile.w} {tile.h}\n" + "\n".join(rows) + "\n"


def piece(raster, glyphs, face, kind, content):
    if kind == "s":
        return raster.text_buf(glyphs, content, "s")
    if kind == "icon":
        return raster.icon_buf(glyphs, content)
    return raster.glance_buf(glyphs, face, raster.Glance(*content))


def composed_text(raster, glyphs, face, case):
    _name, width, height, elements = case
    tile = raster.Buf(width, height)
    for kind, content, x, w, align in elements:
        raster.place(tile, piece(raster, glyphs, face, kind, content), {"x": x, "w": w, "align": align})
    return as_text(tile)


def face_top_text(raster, glyphs, face):
    values = dict(FACE_TOP[1])
    values["glances"] = {slot: raster.Glance(*g) for slot, g in values["glances"].items()}
    top = next(t for t in face["tiles"] if t["id"] == "top")
    return as_text(raster.compile_tile(glyphs, face, top, values))


def golden_text(raster, glyphs, case):
    _name, kind, content, size, width, height, align = case
    src = raster.text_buf(glyphs, content, size) if kind == "text" else raster.icon_buf(glyphs, content)
    tile = raster.Buf(width, height)
    raster.place(tile, src, {"x": 0, "w": width, "align": align})
    return as_text(tile)


def main(argv):
    parser = argparse.ArgumentParser(description=(__doc__ or "").splitlines()[0])
    parser.add_argument("reference", type=Path)
    args = parser.parse_args(argv)
    sys.path.insert(0, str(args.reference))
    import dm_raster  # the reference implementation

    glyphs, face = dm_raster.load()
    out = HERE / "golden"
    out.mkdir(exist_ok=True)
    for case in CASES:
        (out / f"{case[0]}.txt").write_text(golden_text(dm_raster, glyphs, case), encoding="utf-8")
    for case in COMPOSE_CASES:
        (out / f"{case[0]}.txt").write_text(composed_text(dm_raster, glyphs, face, case), encoding="utf-8")
    (out / f"{FACE_TOP[0]}.txt").write_text(face_top_text(dm_raster, glyphs, face), encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
