# SPDX-License-Identifier: Apache-2.0
"""The config read of ``glasses-admin`` under races and odd syscalls (T1.325 QA): the kind is decided on the open
descriptor (a path swapped for a FIFO after the open changes nothing), a file that grows after the ``fstat`` still
stops at the cap, short reads and failing syscalls end as ``ConfigFileError`` with the descriptor closed, and the bytes
read give the same data as the old ``read_text`` for CR and CRLF line ends. The only FIFO in the test process is
opened by a child with a timeout.
"""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

import pytest
import yaml

from glasses.admin_common import CONFIG_CAP, ConfigFileError, read_platform_section

from conftest import PLUGIN_ROOT

HEAD = "gateway:\n  platforms:\n    glasses:\n      extra:\n        state_dir: /nonexistent/state\n"
STATE = {"state_dir": "/nonexistent/state"}


def fds() -> list[str]:
    return sorted(os.listdir("/proc/self/fd"))


def test_a_path_swapped_for_a_fifo_after_the_open_changes_nothing(monkeypatch, tmp_path):
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)
    real_open = os.open

    def open_then_swap(p, flags, *rest, **kw):
        fd = real_open(p, flags, *rest, **kw)
        if p == path:
            os.unlink(path)
            os.mkfifo(path)  # the descriptor still names the regular file
        return fd

    monkeypatch.setattr(os, "open", open_then_swap)
    assert read_platform_section(path).extra == STATE


def test_a_path_swapped_for_a_fifo_just_before_the_open_is_refused(monkeypatch, tmp_path):
    """The kind comes from the descriptor, so a check on the path made earlier cannot be fooled by a swap."""
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)
    real_open = os.open

    def swap_then_open(p, flags, *rest, **kw):
        if p == path:
            assert flags & os.O_NONBLOCK, "an open without O_NONBLOCK would block on a FIFO"
            os.unlink(path)
            os.mkfifo(path)
        return real_open(p, flags, *rest, **kw)

    monkeypatch.setattr(os, "open", swap_then_open)
    with pytest.raises(ConfigFileError, match="config.yaml: not a regular file$"):
        read_platform_section(path)


def test_a_file_that_grows_after_the_kind_check_still_stops_at_the_cap(monkeypatch, tmp_path):
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)
    real_fstat, real_read = os.fstat, os.read
    got: list[int] = []

    def fstat_then_grow(fd):
        result = real_fstat(fd)
        with path.open("ab") as fh:
            fh.write(b"#" * (3 * CONFIG_CAP))
        return result

    def counting_read(fd, n):
        data = real_read(fd, n)
        got.append(len(data))
        return data

    monkeypatch.setattr(os, "fstat", fstat_then_grow)
    monkeypatch.setattr(os, "read", counting_read)
    with pytest.raises(ConfigFileError, match="larger than 1 MiB$"):
        read_platform_section(path)
    assert sum(got) == CONFIG_CAP + 1


@pytest.mark.parametrize("size", [CONFIG_CAP - 1, CONFIG_CAP, CONFIG_CAP + 1])
def test_short_reads_do_not_move_the_cap(monkeypatch, tmp_path, size):
    """A source that returns 4093 bytes per ``read`` (a slow network file system) is counted the same."""
    path = tmp_path / "config.yaml"
    path.write_text(HEAD + "#" * (size - len(HEAD) - 1) + "\n")
    real_read = os.read
    monkeypatch.setattr(os, "read", lambda fd, n: real_read(fd, min(n, 4093)))
    if size > CONFIG_CAP:
        with pytest.raises(ConfigFileError, match="larger than 1 MiB$"):
            read_platform_section(path)
    else:
        assert read_platform_section(path).extra == STATE


@pytest.mark.parametrize("failing", ["fstat", "read"])
def test_a_failing_syscall_is_an_unreadable_config_and_closes_the_descriptor(monkeypatch, tmp_path, failing):
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)

    def fail(*_args):
        raise BlockingIOError(11, "Resource temporarily unavailable")

    monkeypatch.setattr(os, failing, fail)
    before = fds()
    with pytest.raises(ConfigFileError, match=r"config.yaml: cannot read \(BlockingIOError\)$"):
        read_platform_section(path)
    assert fds() == before


def test_the_message_never_carries_the_os_error_text(monkeypatch, tmp_path):
    path = tmp_path / "config.yaml"
    path.write_text(HEAD)

    def fail(*_args):
        raise OSError(5, "secret-detail-9f3a")

    monkeypatch.setattr(os, "read", fail)
    with pytest.raises(ConfigFileError) as caught:
        read_platform_section(path)
    assert "secret-detail-9f3a" not in str(caught.value)


CHILD = (
    "import os, sys\n"
    "from pathlib import Path\n"
    "from glasses.admin_common import ConfigFileError, read_platform_section\n"
    "before = sorted(os.listdir('/proc/self/fd'))\n"
    "try:\n"
    "    read_platform_section(Path(sys.argv[1]))\n"
    "except ConfigFileError as exc:\n"
    "    print(exc)\n"
    "print(sorted(os.listdir('/proc/self/fd')) == before)\n"
)


def test_a_fifo_leaves_no_descriptor_behind(tmp_path):
    path = tmp_path / "config.yaml"
    os.mkfifo(path)
    try:
        proc = subprocess.run(
            [sys.executable, "-c", CHILD, str(path)], cwd=PLUGIN_ROOT, capture_output=True, text=True, timeout=5
        )
    except subprocess.TimeoutExpired:
        pytest.fail("reading a FIFO did not return within 5 s")
    assert proc.stdout.splitlines() == [f"{path}: not a regular file", "True"], proc.stdout + proc.stderr


@pytest.mark.parametrize("ending", ["\r\n", "\r"])
def test_cr_and_crlf_line_ends_give_what_read_text_gave(tmp_path, ending):
    """The old read decoded with universal newlines; the byte read must yield the same data."""
    text = (
        "gateway:\n  platforms:\n    glasses:\n      extra:\n        state_dir: /nonexistent/state\n"
        "        label: |\n          one\n          two\n        note: 'a\n\n          b'\n"
    ).replace("\n", ending)
    path = tmp_path / "config.yaml"
    path.write_bytes(text.encode())
    old = yaml.safe_load(Path(path).read_text(encoding="utf-8"))["gateway"]["platforms"]["glasses"]["extra"]
    assert read_platform_section(path).extra == old
    assert old["label"] == "one\ntwo\n"


def test_a_utf8_bom_and_multibyte_text_are_read_as_before(tmp_path):
    text = HEAD + "        label: 'Привет, очки — 眼鏡'\n"
    path = tmp_path / "config.yaml"
    path.write_bytes(b"\xef\xbb\xbf" + text.encode())
    old = yaml.safe_load(path.read_text(encoding="utf-8"))["gateway"]["platforms"]["glasses"]["extra"]
    assert read_platform_section(path).extra == old
