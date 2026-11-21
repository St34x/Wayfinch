# SPDX-License-Identifier: Apache-2.0
"""sca.run: the checks of the OSV database copy (file, manifest, hash, age) and of the requirements files in scope.
Every failure ends in exit 2 before the scanner runs."""

import subprocess
from pathlib import Path

import pytest
import sca
from sca_world import PINS, TODAY, World


def stopped(world: World, capsys: pytest.CaptureFixture[str], message: str) -> None:
    world.marker.unlink(missing_ok=True)  # an earlier run of the same test may have left it
    assert world.run(world.config()) == 2
    assert message in capsys.readouterr().err
    assert not world.marker.exists()  # the scanner never ran


def test_a_missing_database_file_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    world.write_db(1, zipped=False)
    (world.db / "osv-scanner" / "PyPI" / "all.zip").unlink()
    stopped(world, capsys, "all.zip")


def test_a_missing_manifest_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    (world.db / "manifest.txt").unlink()
    stopped(world, capsys, "manifest.txt")


def test_a_database_whose_hash_differs_from_the_manifest_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    world.write_db(1, digest="0" * 64)
    stopped(world, capsys, "does not match the manifest")


@pytest.mark.parametrize("text", ["", "sha256=abc\n", "sha256=" + "a" * 64 + "\nfetched_utc=yesterday\n", "bytes=1\n"])
def test_a_damaged_manifest_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str], text: str) -> None:
    world = World(tmp_path)
    (world.db / "manifest.txt").write_text(text, encoding="utf-8")
    stopped(world, capsys, "manifest")


def test_a_database_fetched_in_the_future_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    world.write_db(-1)
    stopped(world, capsys, "future")


def test_a_database_30_days_old_is_exit_2_and_29_days_is_not(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path, age=29)
    assert world.run(world.config()) == 0
    world.write_db(30)
    stopped(world, capsys, "30 days old")
    world.write_db(31)
    stopped(world, capsys, "31 days old")


def test_a_database_8_days_old_warns_and_a_fresh_one_does_not(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path, age=8)
    assert world.run(world.config()) == 0
    out = capsys.readouterr().out
    assert "OSV DB fetched 2026-10-23, sha256 " in out and "8 days old" in out
    assert "warning" in out
    world.write_db(6)
    assert world.run(world.config()) == 0
    assert "warning" not in capsys.readouterr().out


def test_the_database_is_scanned_from_a_private_copy_of_the_verified_bytes(tmp_path: Path) -> None:
    world = World(tmp_path)
    assert world.run(world.config()) == 0
    env = (tmp_path / "env.txt").read_text(encoding="utf-8")
    assert "OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY=" in env and str(world.db) not in env


def test_no_requirements_file_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path, {"notes.txt": "x\n", "docs/requirements.md": "y\n"})
    stopped(world, capsys, "requirements")


def test_an_untracked_requirements_file_does_not_count(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path, {"notes.txt": "x\n"})
    (world.repo / "requirements.txt").write_text("a==1\n", encoding="utf-8")
    stopped(world, capsys, "requirements")


@pytest.mark.parametrize("text", ["", "# only a comment\n", "-r other.txt\nsomepkg>=1.0\n"])
def test_a_requirements_file_without_pins_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], text: str
) -> None:
    world = World(tmp_path, {"requirements.txt": text})
    stopped(world, capsys, "no name==version pin")


def test_every_tracked_requirements_file_is_scanned_and_others_are_not(tmp_path: Path) -> None:
    body = "".join(f"{pin}\n" for pin in PINS)
    world = World(tmp_path, {"requirements-dev.txt": body, "sub/requirements.txt": body, "constraints.txt": body})
    assert world.run(world.config()) == 0
    locks = (tmp_path / "locks.txt").read_text(encoding="utf-8").split("\n")[:-1]
    assert len(locks) == 2  # requirements-dev.txt and sub/requirements.txt, not constraints.txt


def test_a_symlinked_requirements_file_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path, {"real.txt": "a==1\n"})
    (world.repo / "requirements.txt").symlink_to("real.txt")
    subprocess.run(["git", "-C", str(world.repo), "add", "-A"], check=True)
    stopped(world, capsys, "not a regular file")


def test_the_constants_are_the_documented_thresholds() -> None:
    assert (sca.DB_WARN_DAYS, sca.DB_MAX_DAYS) == (7, 30)
    assert TODAY.isoformat() == "2026-10-31"
