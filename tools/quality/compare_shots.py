#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Screenshot comparison (stdlib only: `zlib` and `struct`, no Pillow).

Usage: compare_shots.py [--tolerance N] BEFORE AFTER

BEFORE and AFTER are two PNG files, or two directories. A file is read when it is an 8-bit RGB or RGBA PNG without
interlacing (all five scanline filters); palette, grayscale, 16-bit and interlaced files are refused. An RGB image is
compared as RGBA with full alpha. A pixel differs when any channel differs by more than `--tolerance` (default 0, so
any change counts). Output: the number of differing pixels and their bounding box (inclusive pixel coordinates).

Directories: every `*.png` below each directory is paired by its relative path. A name present on one side only is
listed as a difference. Two directories without any `*.png` file are an error (nothing was compared).

Exit: 0 identical, 1 at least one difference, 2 an unreadable or unsupported file, a size mismatch, a file paired with
a directory, or a bad option.
"""

import argparse
import struct
import sys
import zlib
from collections.abc import Iterator, Sequence
from dataclasses import dataclass
from pathlib import Path

_SIGNATURE = b"\x89PNG\r\n\x1a\n"
_CHANNELS = {2: 3, 6: 4}  # PNG colour type -> bytes per pixel at 8 bits
_COLOUR_NAMES = {0: "grayscale", 2: "RGB", 3: "palette", 4: "grayscale with alpha", 6: "RGBA"}
_SAME, _DIFFER, _ERROR = 0, 1, 2


class _ShotError(Exception):
    """A file cannot be compared: unreadable, damaged or of a kind this tool does not read (exit 2)."""


@dataclass(frozen=True)
class _Image:
    width: int
    height: int
    channels: int
    rows: list[bytes]


@dataclass(frozen=True)
class _Result:
    code: int
    text: str


def _chunks(data: bytes) -> Iterator[tuple[bytes, bytes]]:
    """(type, body) of each chunk after the signature; a truncated chunk or a wrong CRC raises."""
    pos = len(_SIGNATURE)
    while pos < len(data):
        if pos + 8 > len(data):
            raise _ShotError("truncated PNG (chunk header)")
        (length,) = struct.unpack(">I", data[pos : pos + 4])
        kind = data[pos + 4 : pos + 8]
        end = pos + 8 + length
        if end + 4 > len(data):
            raise _ShotError(f"truncated PNG ({kind.decode('latin-1')} chunk)")
        body = data[pos + 8 : end]
        if struct.unpack(">I", data[end : end + 4])[0] != zlib.crc32(kind + body):
            raise _ShotError(f"damaged PNG (CRC of {kind.decode('latin-1')} chunk)")
        yield kind, body
        pos = end + 4


def _header(body: bytes) -> tuple[int, int, int]:
    """(width, height, channels) of an IHDR body this tool can read; anything else raises."""
    if len(body) != 13:
        raise _ShotError("damaged PNG (IHDR size)")
    width, height, depth, colour, _compression, _filter, interlace = struct.unpack(">IIBBBBB", body)
    kind = _COLOUR_NAMES.get(colour, f"colour type {colour}")
    if colour not in _CHANNELS or depth != 8 or interlace != 0:
        raise _ShotError(
            f"unsupported PNG ({kind}, {depth}-bit, {'interlaced' if interlace else 'not interlaced'}); "
            "only 8-bit RGB or RGBA without interlacing is read"
        )
    if width == 0 or height == 0:
        raise _ShotError("damaged PNG (zero size)")
    return width, height, _CHANNELS[colour]


def _paeth(left: int, up: int, corner: int) -> int:
    base = left + up - corner
    d_left, d_up, d_corner = abs(base - left), abs(base - up), abs(base - corner)
    if d_left <= d_up and d_left <= d_corner:
        return left
    return up if d_up <= d_corner else corner


def _unfilter(kind: int, line: bytes, prev: bytes, bpp: int) -> bytes:
    """One scanline with its filter (0 None, 1 Sub, 2 Up, 3 Average, 4 Paeth) undone, `prev` = the line above."""
    if kind == 0:
        return line
    if kind == 2:
        return bytes((cur + up) & 255 for cur, up in zip(line, prev, strict=True))
    out = bytearray(line)
    for i in range(len(out)):
        left = out[i - bpp] if i >= bpp else 0
        if kind == 1:
            add = left
        elif kind == 3:
            add = (left + prev[i]) >> 1
        elif kind == 4:
            add = _paeth(left, prev[i], prev[i - bpp] if i >= bpp else 0)
        else:
            raise _ShotError(f"damaged PNG (filter type {kind})")
        out[i] = (out[i] + add) & 255
    return bytes(out)


def _scanlines(raw: bytes, width: int, height: int, bpp: int) -> list[bytes]:
    stride = width * bpp
    rows: list[bytes] = []
    prev = bytes(stride)
    for y in range(height):
        start = y * (stride + 1)
        prev = _unfilter(raw[start], raw[start + 1 : start + 1 + stride], prev, bpp)
        rows.append(prev)
    return rows


def _parse(data: bytes) -> tuple[tuple[int, int, int], bytes]:
    """((width, height, channels), the joined IDAT bodies) of a whole PNG file."""
    head: tuple[int, int, int] | None = None
    idat = bytearray()
    ended = False
    for kind, body in _chunks(data):
        if head is None:
            if kind != b"IHDR":
                raise _ShotError("damaged PNG (IHDR is not the first chunk)")
            head = _header(body)
        elif kind == b"IDAT":
            idat += body
        ended = kind == b"IEND"
        if ended:
            break
    if head is None or not ended:
        raise _ShotError("truncated PNG (no IEND chunk)")
    return head, bytes(idat)


def _decode(path: Path) -> _Image:
    try:
        data = path.read_bytes()
    except OSError as exc:
        raise _ShotError(exc.strerror or str(exc)) from exc
    if not data.startswith(_SIGNATURE):
        raise _ShotError("not a PNG file")
    (width, height, bpp), idat = _parse(data)
    expected = height * (width * bpp + 1)
    inflater = zlib.decompressobj()
    try:
        raw = inflater.decompress(idat, expected + 1)  # bounded by the header, not by an invented limit
    except zlib.error as exc:
        raise _ShotError(f"damaged PNG (pixel data: {exc})") from exc
    if len(raw) != expected or not inflater.eof:
        raise _ShotError("damaged PNG (pixel data has the wrong size)")
    return _Image(width, height, bpp, _scanlines(raw, width, height, bpp))


def _rgba(row: bytes) -> bytes:
    """An RGB row as RGBA with full alpha."""
    pixels = len(row) // 3
    out = bytearray(pixels * 4)
    out[0::4], out[1::4], out[2::4], out[3::4] = row[0::3], row[1::3], row[2::3], b"\xff" * pixels
    return bytes(out)


def _row_hits(before: bytes, after: bytes, channels: int, tolerance: int) -> list[int]:
    """x of every pixel of the row whose largest channel difference exceeds the tolerance."""
    gaps = [abs(a - b) for a, b in zip(before, after, strict=True)]
    if max(gaps) <= tolerance:
        return []
    return [x for x in range(len(gaps) // channels) if max(gaps[x * channels : (x + 1) * channels]) > tolerance]


def _compare_images(before: _Image, after: _Image, tolerance: int) -> _Result:
    size = f"{before.width}x{before.height}"
    if (before.width, before.height) != (after.width, after.height):
        return _Result(_ERROR, f"size mismatch: before {size}, after {after.width}x{after.height}")
    channels = max(before.channels, after.channels)
    count, xs, ys = 0, [], []
    for y, (row_a, row_b) in enumerate(zip(before.rows, after.rows, strict=True)):
        if row_a == row_b:
            continue
        hits = _row_hits(
            _rgba(row_a) if before.channels == 3 and channels == 4 else row_a,
            _rgba(row_b) if after.channels == 3 and channels == 4 else row_b,
            channels,
            tolerance,
        )
        if hits:
            count += len(hits)
            xs += [hits[0], hits[-1]]
            ys.append(y)
    if not count:
        return _Result(_SAME, f"0 differing pixels ({size})")
    box = f"x={min(xs)}..{max(xs)} y={ys[0]}..{ys[-1]}"
    return _Result(_DIFFER, f"{count} differing pixels, bounding box {box} ({size})")


def _compare_files(before: Path, after: Path, tolerance: int) -> _Result:
    try:
        first = _decode(before)
    except _ShotError as exc:
        return _Result(_ERROR, f"{before}: {exc}")
    try:
        second = _decode(after)
    except _ShotError as exc:
        return _Result(_ERROR, f"{after}: {exc}")
    return _compare_images(first, second, tolerance)


def _listing(root: Path) -> dict[str, Path]:
    return {
        path.relative_to(root).as_posix(): path
        for path in sorted(root.rglob("*"))
        if path.suffix.lower() == ".png" and path.is_file()
    }


def _compare_dirs(before: Path, after: Path, tolerance: int) -> list[tuple[str, _Result]]:
    first, second = _listing(before), _listing(after)
    rows: list[tuple[str, _Result]] = []
    for name in sorted(first.keys() | second.keys()):
        if name not in second:
            rows.append((name, _Result(_DIFFER, f"missing in {after}")))
        elif name not in first:
            rows.append((name, _Result(_DIFFER, f"missing in {before}")))
        else:
            rows.append((name, _compare_files(first[name], second[name], tolerance)))
    return rows


def _emit(result: _Result, label: str = "") -> None:
    stream = sys.stderr if result.code == _ERROR else sys.stdout
    stream.write(f"{label}: {result.text}\n" if label else f"{result.text}\n")


def _run_dirs(before: Path, after: Path, tolerance: int) -> int:
    rows = _compare_dirs(before, after, tolerance)
    if not rows:
        _emit(_Result(_ERROR, "no PNG files in either directory"))
        return _ERROR
    for name, result in rows:
        _emit(result, name)
    codes = [result.code for _, result in rows]
    sys.stdout.write(
        f"compared {len(rows)} files: {codes.count(_SAME)} identical, {codes.count(_DIFFER)} differ, "
        f"{codes.count(_ERROR)} unreadable or of another size\n"
    )
    return max(codes)


def _non_negative(text: str) -> int:
    value = int(text)
    if value < 0:
        raise argparse.ArgumentTypeError("must be 0 or more")
    return value


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="compare_shots.py", description="Compare two PNG screenshots or two folders.")
    parser.add_argument("before", type=Path, help="PNG file or directory")
    parser.add_argument("after", type=Path, help="PNG file or directory (same kind as BEFORE)")
    parser.add_argument(
        "--tolerance",
        type=_non_negative,
        default=0,
        metavar="N",
        help="pixels whose channels all differ by at most N count as equal (default 0)",
    )
    args = parser.parse_args(argv)
    if args.before.is_dir() != args.after.is_dir():
        _emit(_Result(_ERROR, "compare two files or two directories, not one of each"))
        return _ERROR
    if args.before.is_dir():
        return _run_dirs(args.before, args.after, args.tolerance)
    result = _compare_files(args.before, args.after, args.tolerance)
    _emit(result)
    return result.code


if __name__ == "__main__":
    sys.exit(main())
