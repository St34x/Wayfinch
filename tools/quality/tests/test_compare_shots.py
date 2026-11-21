# SPDX-License-Identifier: Apache-2.0
"""tools/quality/compare_shots.py: PNG decoding (all five filters), the exit codes, the tolerance, directory pairs.

The test PNGs are written here with `zlib` and `struct`, with their own forward filters, so the decoder under test
does not grade itself.
"""

import struct
import subprocess
import sys
import zlib
from pathlib import Path

import _gate_path
import compare_shots as cs
import pytest

_SCRIPT = _gate_path.QUALITY / "compare_shots.py"
_SIG = b"\x89PNG\r\n\x1a\n"
W, H = 6, 5


def _chunk(kind: bytes, body: bytes) -> bytes:
    return struct.pack(">I", len(body)) + kind + body + struct.pack(">I", zlib.crc32(kind + body))


def _paeth(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def _filtered(kind: int, row: bytes, prev: bytes, bpp: int) -> bytes:
    out = bytearray()
    for i, x in enumerate(row):
        a = row[i - bpp] if i >= bpp else 0
        b = prev[i]
        c = prev[i - bpp] if i >= bpp else 0
        predictor = (0, a, b, (a + b) // 2, _paeth(a, b, c))[kind]
        out.append((x - predictor) & 255)
    return bytes(out)


def _png(
    rows: list[bytes],
    channels: int = 3,
    filters: tuple[int, ...] = (0,),
    *,
    colour: int | None = None,
    depth: int = 8,
    interlace: int = 0,
) -> bytes:
    """A PNG with the given pixel rows, scanline filter `filters[y % len(filters)]` on row y."""
    width = len(rows[0]) // channels
    colour = colour if colour is not None else {3: 2, 4: 6}[channels]
    raw, prev = bytearray(), bytes(len(rows[0]))
    for y, row in enumerate(rows):
        kind = filters[y % len(filters)]
        raw += bytes([kind]) + _filtered(kind, row, prev, channels)
        prev = row
    header = struct.pack(">IIBBBBB", width, len(rows), depth, colour, 0, 0, interlace)
    return _SIG + _chunk(b"IHDR", header) + _chunk(b"IDAT", zlib.compress(bytes(raw))) + _chunk(b"IEND", b"")


def _pixels(channels: int = 3, seed: int = 0) -> list[bytes]:
    """Rows whose bytes vary in both directions, so every filter predicts badly somewhere."""
    return [
        bytes((x * 37 + y * 91 + seed * 11 + (x * y) % 7 * 29) % 256 for x in range(W * channels)) for y in range(H)
    ]


def _put(path: Path, data: bytes) -> Path:
    path.write_bytes(data)
    return path


def _run(capsys: pytest.CaptureFixture[str], *args: object) -> tuple[int, str, str]:
    code = cs.main([str(a) for a in args])
    out = capsys.readouterr()
    return code, out.out, out.err


def _pair(tmp_path: Path, before: bytes, after: bytes) -> tuple[Path, Path]:
    return _put(tmp_path / "before.png", before), _put(tmp_path / "after.png", after)


def _with_pixel(rows: list[bytes], x: int, y: int, channels: int = 3, delta: int = 40) -> list[bytes]:
    changed = list(rows)
    line = bytearray(changed[y])
    for k in range(channels):
        line[x * channels + k] = (line[x * channels + k] + delta) % 256
    changed[y] = bytes(line)
    return changed


def test_identical_files_exit_0(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    a, b = _pair(tmp_path, _png(_pixels()), _png(_pixels()))
    assert _run(capsys, a, b) == (0, f"0 differing pixels ({W}x{H})\n", "")


def test_one_changed_pixel_exits_1_with_its_count_and_box(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    a, b = _pair(tmp_path, _png(_pixels()), _png(_with_pixel(_pixels(), 4, 2)))
    assert _run(capsys, a, b) == (1, f"1 differing pixels, bounding box x=4..4 y=2..2 ({W}x{H})\n", "")


def test_bounding_box_spans_every_changed_pixel(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    rows = _with_pixel(_with_pixel(_with_pixel(_pixels(4), 1, 1, 4), 5, 3, 4), 0, 4, 4)
    a, b = _pair(tmp_path, _png(_pixels(4), 4), _png(rows, 4))
    assert _run(capsys, a, b) == (1, f"3 differing pixels, bounding box x=0..5 y=1..4 ({W}x{H})\n", "")


@pytest.mark.parametrize("channels", [3, 4])
@pytest.mark.parametrize("kind", [0, 1, 2, 3, 4])
def test_every_filter_type_decodes_to_the_same_pixels(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], kind: int, channels: int
) -> None:
    a, b = _pair(tmp_path, _png(_pixels(channels), channels, (0,)), _png(_pixels(channels), channels, (kind,)))
    assert _run(capsys, a, b)[0] == 0


@pytest.mark.parametrize("kind", [1, 2, 3, 4])
def test_a_changed_pixel_is_seen_through_every_filter_type(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], kind: int
) -> None:
    a, b = _pair(tmp_path, _png(_pixels(), 3, (kind,)), _png(_with_pixel(_pixels(), 2, 3), 3, (kind,)))
    assert _run(capsys, a, b)[:2] == (1, f"1 differing pixels, bounding box x=2..2 y=3..3 ({W}x{H})\n")


@pytest.mark.parametrize("channels", [3, 4])
def test_rows_with_different_filters_in_one_image_decode(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], channels: int
) -> None:
    a, b = _pair(tmp_path, _png(_pixels(channels), channels, (0,)), _png(_pixels(channels), channels, (4, 3, 1, 2, 0)))
    assert _run(capsys, a, b)[0] == 0


def test_rgb_against_rgba_counts_alpha_as_opaque(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    rgb = _pixels(3)
    opaque = [bytes(v for x in range(W) for v in (*row[x * 3 : x * 3 + 3], 255)) for row in rgb]
    clear = [bytes(v for x in range(W) for v in (*row[x * 3 : x * 3 + 3], 0)) for row in rgb]
    a, b = _pair(tmp_path, _png(rgb, 3), _png(opaque, 4))
    assert _run(capsys, a, b)[0] == 0
    c = _put(tmp_path / "clear.png", _png(clear, 4))
    assert _run(capsys, a, c)[:2] == (
        1,
        f"{W * H} differing pixels, bounding box x=0..{W - 1} y=0..{H - 1} ({W}x{H})\n",
    )


def test_size_mismatch_exits_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    taller = _pixels() + [bytes(W * 3)]
    a, b = _pair(tmp_path, _png(_pixels()), _png(taller))
    code, out, err = _run(capsys, a, b)
    assert (code, out) == (2, "") and f"size mismatch: before {W}x{H}, after {W}x{H + 1}" in err


def _broken() -> dict[str, bytes]:
    good = _png(_pixels())
    idat = good.index(b"IDAT")
    flipped = bytearray(good)
    flipped[idat + 6] ^= 0xFF  # inside the compressed data
    wrong_crc = bytearray(good)
    wrong_crc[good.index(b"IEND") - 5] ^= 0x01  # the last byte of the IDAT chunk's CRC; the data itself is intact
    header = _chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
    bad_filter = _chunk(b"IDAT", zlib.compress(b"".join(b"\x09" + bytes(W * 3) for _ in range(H))))
    short = _chunk(b"IDAT", zlib.compress(b"\x00" + bytes(W * 3)))
    long = _chunk(b"IDAT", zlib.compress(b"".join(b"\x00" + bytes(W * 3) for _ in range(H + 1))))
    return {
        "empty": b"",
        "text": b"not an image at all\n",
        "signature only": _SIG,
        "cut in the middle": good[: len(good) // 2],
        "bad crc": bytes(wrong_crc),
        "damaged data": bytes(flipped),
        "no iend": good[: -len(_chunk(b"IEND", b""))],
        "ihdr not first": _SIG + _chunk(b"IDAT", b"") + _chunk(b"IEND", b""),
        "not zlib": _SIG + header + _chunk(b"IDAT", b"plain bytes, not deflate") + _chunk(b"IEND", b""),
        "filter type 9": _SIG + header + bad_filter + _chunk(b"IEND", b""),
        "too few rows": _SIG + header + short + _chunk(b"IEND", b""),
        "too many rows": _SIG + header + long + _chunk(b"IEND", b""),
        "zero width": _SIG + _chunk(b"IHDR", struct.pack(">IIBBBBB", 0, H, 8, 2, 0, 0, 0)) + _chunk(b"IEND", b""),
    }


@pytest.mark.parametrize("name", sorted(_broken()))
def test_an_unreadable_file_exits_2_on_either_side(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], name: str
) -> None:
    bad = _put(tmp_path / "bad.png", _broken()[name])
    good = _put(tmp_path / "good.png", _png(_pixels()))
    for first, second in ((bad, good), (good, bad)):
        code, out, err = _run(capsys, first, second)
        assert (code, out) == (2, "") and str(bad) in err


def test_a_missing_file_exits_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    good = _put(tmp_path / "good.png", _png(_pixels()))
    code, out, err = _run(capsys, good, tmp_path / "absent.png")
    assert (code, out) == (2, "") and "absent.png" in err


@pytest.mark.parametrize(
    ("what", "colour", "depth", "interlace"),
    [
        ("palette", 3, 8, 0),
        ("16-bit", 2, 16, 0),
        ("interlaced", 2, 8, 1),
        ("grayscale", 0, 8, 0),
        ("grayscale with alpha", 4, 8, 0),
    ],
)
def test_png_kinds_other_than_8_bit_rgb_or_rgba_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], what: str, colour: int, depth: int, interlace: int
) -> None:
    other = _put(tmp_path / "other.png", _png(_pixels(), colour=colour, depth=depth, interlace=interlace))
    good = _put(tmp_path / "good.png", _png(_pixels()))
    code, out, err = _run(capsys, good, other)
    assert (code, out) == (2, "") and "unsupported PNG" in err and what.split()[0] in err


def _near(gap: int, channel: int = 0) -> tuple[bytes, bytes]:
    """The same RGBA image twice, pixel (3, 1) `gap` apart in one channel (never wrapping round)."""
    rows = _pixels(4, seed=3)
    line = bytearray(rows[1])
    old = line[3 * 4 + channel]
    line[3 * 4 + channel] = old + gap if old + gap < 256 else old - gap
    return _png(rows, 4), _png(rows[:1] + [bytes(line)] + rows[2:], 4)


def test_tolerance_counts_small_differences_as_equal(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    a, b = _pair(tmp_path, *_near(3))
    assert _run(capsys, a, b, "--tolerance", 3)[0] == 0
    assert _run(capsys, a, b, "--tolerance=5")[0] == 0
    code, out, _ = _run(capsys, a, b, "--tolerance", 2)
    assert (code, out) == (1, f"1 differing pixels, bounding box x=3..3 y=1..1 ({W}x{H})\n")


def test_the_default_tolerance_is_zero(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    a, b = _pair(tmp_path, *_near(1))
    assert _run(capsys, a, b)[0] == 1
    assert _run(capsys, a, b, "--tolerance", 0)[0] == 1
    assert _run(capsys, a, b, "--tolerance", 1)[0] == 0


@pytest.mark.parametrize("channel", [0, 1, 2, 3])
def test_the_tolerance_holds_per_channel_alpha_included(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], channel: int
) -> None:
    a, b = _pair(tmp_path, *_near(6, channel))
    assert _run(capsys, a, b, "--tolerance", 5)[0] == 1
    assert _run(capsys, a, b, "--tolerance", 6)[0] == 0


def test_a_tolerance_that_is_not_a_whole_number_of_zero_or_more_is_a_usage_error(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    a, b = _pair(tmp_path, *_near(1))
    for bad in ("-1", "two", "1.5"):
        with pytest.raises(SystemExit) as stop:
            cs.main([str(a), str(b), "--tolerance", bad])
        assert stop.value.code == 2
    assert capsys.readouterr().out == ""


def _dirs(tmp_path: Path) -> tuple[Path, Path]:
    before, after = tmp_path / "before", tmp_path / "after"
    before.mkdir()
    after.mkdir()
    return before, after


def test_a_directory_pair_is_compared_by_name(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    before, after = _dirs(tmp_path)
    for name in ("a.png", "b.png"):
        _put(before / name, _png(_pixels()))
    _put(after / "a.png", _png(_pixels(), 3, (2,)))
    _put(after / "b.png", _png(_with_pixel(_pixels(), 0, 0)))
    code, out, err = _run(capsys, before, after)
    assert code == 1 and err == ""
    assert out.splitlines() == [
        f"a.png: 0 differing pixels ({W}x{H})",
        f"b.png: 1 differing pixels, bounding box x=0..0 y=0..0 ({W}x{H})",
        "compared 2 files: 1 identical, 1 differ, 0 unreadable or of another size",
    ]


def test_identical_directories_exit_0(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    before, after = _dirs(tmp_path)
    for folder in (before, after):
        _put(folder / "one.png", _png(_pixels()))
    code, out, _ = _run(capsys, before, after)
    assert code == 0 and out.endswith("compared 1 files: 1 identical, 0 differ, 0 unreadable or of another size\n")


def test_a_name_on_one_side_only_is_a_difference(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    before, after = _dirs(tmp_path)
    for folder in (before, after):
        _put(folder / "same.png", _png(_pixels()))
    _put(before / "gone.png", _png(_pixels()))
    _put(after / "new.png", _png(_pixels()))
    code, out, _ = _run(capsys, before, after)
    assert code == 1
    assert f"gone.png: missing in {after}" in out.splitlines()
    assert f"new.png: missing in {before}" in out.splitlines()
    assert f"same.png: 0 differing pixels ({W}x{H})" in out.splitlines()


def test_an_unreadable_or_resized_file_in_a_directory_pair_exits_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    before, after = _dirs(tmp_path)
    _put(before / "a.png", _png(_pixels()))
    _put(after / "a.png", b"junk")
    _put(before / "b.png", _png(_pixels()))
    _put(after / "b.png", _png(_pixels() + [bytes(W * 3)]))
    _put(before / "c.png", _png(_pixels()))
    _put(after / "c.png", _png(_with_pixel(_pixels(), 1, 1)))
    code, out, err = _run(capsys, before, after)
    assert code == 2
    assert "a.png" in err and "not a PNG file" in err and "b.png" in err and "size mismatch" in err
    assert out.endswith("compared 3 files: 0 identical, 1 differ, 2 unreadable or of another size\n")


def test_directories_are_walked_and_other_files_are_ignored(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    before, after = _dirs(tmp_path)
    for folder in (before, after):
        (folder / "dark").mkdir()
        _put(folder / "dark" / "home.PNG", _png(_pixels()))
        _put(folder / "notes.txt", b"x")
    _put(before / "only-before.txt", b"y")
    code, out, _ = _run(capsys, before, after)
    assert code == 0 and out.splitlines()[0] == f"dark/home.PNG: 0 differing pixels ({W}x{H})"
    assert "notes" not in out and "only-before" not in out


def test_the_tolerance_applies_to_every_file_of_a_directory_pair(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    before, after = _dirs(tmp_path)
    _put(before / "a.png", _near(2)[0])
    _put(after / "a.png", _near(2)[1])
    assert _run(capsys, before, after)[0] == 1
    assert _run(capsys, before, after, "--tolerance", 2)[0] == 0


def test_directories_without_any_png_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    before, after = _dirs(tmp_path)
    _put(before / "readme.txt", b"x")
    code, out, err = _run(capsys, before, after)
    assert (code, out) == (2, "") and "no PNG files" in err


def test_a_file_against_a_directory_exits_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    before, _ = _dirs(tmp_path)
    good = _put(tmp_path / "good.png", _png(_pixels()))
    for args in ((good, before), (before, good)):
        code, out, err = _run(capsys, *args)
        assert (code, out) == (2, "") and "not one of each" in err


def test_the_command_line_exit_codes(tmp_path: Path) -> None:
    same, other = _pair(tmp_path, _png(_pixels()), _png(_with_pixel(_pixels(), 0, 0)))
    junk = _put(tmp_path / "junk.png", b"junk")

    def _exit_code(*args: object) -> int:
        return subprocess.run(
            [sys.executable, str(_SCRIPT), *map(str, args)], capture_output=True, check=False
        ).returncode

    assert (_exit_code(same, same), _exit_code(same, other), _exit_code(same, junk), _exit_code(same)) == (0, 1, 2, 2)
