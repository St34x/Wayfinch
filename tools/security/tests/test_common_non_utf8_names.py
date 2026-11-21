# SPDX-License-Identifier: Apache-2.0
"""Names and paths that are not UTF-8: git_files, repo_top and the sca runner keep the bytes, run_tool keeps its
replacement default for scanner output, and no refusal or report crashes on a lone surrogate."""

import os
import subprocess
import sys
from pathlib import Path

import common
import pytest
from sca_world import PINS
from sca_world import World as ScaWorld

from test_common_git import git, make_repo
from test_sast_runner import World as SastWorld
from test_sast_runner import run as sast_run

PRINT_FF = "import sys; sys.stdout.buffer.write(b'a\\xffb'); sys.stderr.buffer.write(b'c\\xfed')"


def test_run_tool_replaces_undecodable_scanner_output_by_default() -> None:
    result = common.run_tool([sys.executable, "-c", PRINT_FF], os.environ, 30)
    assert (result.stdout, result.stderr) == ("a\ufffdb", "c\ufffdd")


def test_run_tool_with_surrogateescape_keeps_the_bytes_of_both_streams() -> None:
    result = common.run_tool([sys.executable, "-c", PRINT_FF], os.environ, 30, errors="surrogateescape")
    assert os.fsencode(result.stdout) == b"a\xffb"
    assert os.fsencode(result.stderr) == b"c\xfed"


@pytest.mark.parametrize(
    "raw",
    [b"\xff.py", b"d\xc3/x\xc3.py", b"dir\xff/sub/\xfe\xfd.py", b"caf\xc3\xa9.py", b"\xed\xa0\x80.py"],
    ids=["lone-0xff", "truncated-utf8-in-dir-and-file", "nested-bad-dirs", "valid-utf8-non-ascii", "encoded-surrogate"],
)
def test_git_files_returns_every_kind_of_name_so_that_its_bytes_are_the_tracked_bytes(
    tmp_path: Path, raw: bytes
) -> None:
    name = os.fsdecode(raw)
    top = make_repo(tmp_path, [name, "ok.py"])
    names = common.git_files(top, ["*.py"])
    assert sorted(os.fsencode(n) for n in names) == sorted([raw, b"ok.py"])
    assert all((top / n).is_file() for n in names)  # the name is a path that exists, never a U+FFFD look-alike


def test_git_files_in_a_work_tree_whose_own_path_is_not_utf8(tmp_path: Path) -> None:
    top = tmp_path / os.fsdecode(b"work\xff")
    top.mkdir()
    git(top, "init", "-q")
    (top / "a.py").write_text("x = 1\n", encoding="utf-8")
    git(top, "add", "--", "a.py")
    found = common.repo_top(top)
    assert os.fsencode(found) == os.fsencode(top.resolve())
    assert common.git_files(found, ["*.py"]) == ["a.py"]


def test_a_failing_git_in_a_non_utf8_directory_gives_an_error_that_prints(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    missing = tmp_path / os.fsdecode(b"gone\xff")
    with pytest.raises(common.SecurityError) as caught:
        common.repo_top(missing)
    sys.stderr.write(common.printable(str(caught.value)) + "\n")  # what every runner does with it
    assert "\\udcff" in capsys.readouterr().err


def test_sast_names_a_valid_utf8_non_ascii_tracked_file_in_its_refusal(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = SastWorld(tmp_path, ("tools/a.py", "tools/caf\u00e9.py"))
    assert sast_run(world, world.config()) == 2
    assert "rename 'tools/caf\u00e9.py'" in capsys.readouterr().err
    assert not world.marker.exists()


def test_sca_scans_a_non_utf8_requirements_name_and_prints_it_escaped(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    name = os.fsdecode(b"requirements-\xff.txt")
    body = "".join(f"{pin} \\\n    --hash=sha256:{'ab' * 32}\n" for pin in PINS)
    world = ScaWorld(tmp_path, {name: body})
    assert world.run(world.config(report=world.report(name=name))) == 0
    out = capsys.readouterr()
    assert "requirements-\\udcff.txt: 3 package(s)" in out.out
    assert "\ufffd" not in out.out + out.err


def test_sca_with_a_non_utf8_requirements_name_that_lists_no_package_is_untrusted(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    name = os.fsdecode(b"requirements-\xff.txt")
    body = "".join(f"{pin} \\\n    --hash=sha256:{'ab' * 32}\n" for pin in PINS)
    world = ScaWorld(tmp_path, {name: body})
    assert world.run(world.config(report=world.raw_report([]))) == 2
    assert "requirements-\\udcff.txt" in capsys.readouterr().err


def test_the_tracked_name_a_real_git_returns_matches_the_bytes_on_disk(tmp_path: Path) -> None:
    raw = b"tools/\xff\xfe.py"
    top = make_repo(tmp_path, [os.fsdecode(raw)])
    listed = subprocess.run(["git", "-C", str(top), "ls-files", "-z"], check=True, capture_output=True).stdout
    assert [os.fsencode(n) for n in common.git_files(top, ["*.py"])] == listed.split(b"\0")[:-1]
