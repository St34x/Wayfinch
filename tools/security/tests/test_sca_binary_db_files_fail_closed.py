# SPDX-License-Identifier: Apache-2.0
"""sca.run: the binary, the database and the requirements files fail closed (QA T1.208d). A missing, replaced or
symlinked scanner binary, a database or manifest that is damaged in any way, an unreadable or unpinned requirements
file and a bad `--root` all end in exit 2 and the scanner never runs."""

from pathlib import Path

import common
import pytest
import sca
from sca_world import World


def real_binary_path(tools: Path) -> Path:
    pin = common.read_pins(common.PINS_FILE)[("osv-scanner", common.platform_key())]
    return tools / pin.tool / pin.version / pin.asset


def config_with_tools(world: World, tools: Path) -> sca.Config:
    base = world.config()
    return sca.Config(base.triage_file, base.db, lambda: common.verified_copy("osv-scanner", tools=tools), 30)


def test_a_missing_scanner_binary_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    assert world.run(config_with_tools(world, tmp_path / "empty-tools")) == 2
    assert "is missing: run `make security-fetch`" in capsys.readouterr().err


def test_a_scanner_binary_that_is_not_the_pinned_one_never_runs(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    fake = real_binary_path(tmp_path / "tools")
    fake.parent.mkdir(parents=True)
    fake.write_text(f"#!/bin/sh\necho ran > '{world.marker}'\nexit 0\n", encoding="utf-8")
    fake.chmod(0o755)
    assert world.run(config_with_tools(world, tmp_path / "tools")) == 2
    assert not world.marker.exists()
    assert "sha256" in capsys.readouterr().err


def test_a_symlinked_scanner_binary_never_runs(tmp_path: Path) -> None:
    world = World(tmp_path)
    target = tmp_path / "elsewhere"
    target.write_text(f"#!/bin/sh\necho ran > '{world.marker}'\nexit 0\n", encoding="utf-8")
    link = real_binary_path(tmp_path / "tools")
    link.parent.mkdir(parents=True)
    link.symlink_to(target)
    assert world.run(config_with_tools(world, tmp_path / "tools")) == 2
    assert not world.marker.exists()


def test_a_database_archive_that_is_a_directory_or_a_dangling_symlink_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    archive = world.db / "osv-scanner" / "PyPI" / "all.zip"
    archive.unlink()
    archive.mkdir()
    assert world.run(world.config()) == 2
    archive.rmdir()
    archive.symlink_to(tmp_path / "nowhere")
    assert world.run(world.config()) == 2
    assert not world.marker.exists()


@pytest.mark.parametrize(
    "text",
    [
        "sha256=" + "A" * 64 + "\nfetched_utc=2026-10-30T00:00:00Z\n",  # upper case digest
        "sha256=" + "a" * 63 + "\nfetched_utc=2026-10-30T00:00:00Z\n",
        "sha256=" + "a" * 65 + "\nfetched_utc=2026-10-30T00:00:00Z\n",
        "sha256=" + "a" * 64 + "\nfetched_utc=2026-13-45T00:00:00Z\n",  # impossible date
        "sha256=" + "a" * 64 + "\nfetched_utc=2026-10-30\n",  # no time part
        "sha256=" + "a" * 64 + "\nfetched_utc=\n",
        "sha256=" + "a" * 64 + "\r\nfetched_utc=2026-10-30T00:00:00Z\r\n",  # CRLF: the digest keeps a CR
        "sha256 = " + "a" * 64 + "\nfetched_utc=2026-10-30T00:00:00Z\n",
        "fetched_utc=2026-10-30T00:00:00Z\n",
        "\n\n\n",
    ],
)
def test_a_manifest_that_is_not_exactly_the_documented_shape_is_exit_2(tmp_path: Path, text: str) -> None:
    world = World(tmp_path)
    (world.db / "manifest.txt").write_text(text, encoding="utf-8")
    assert world.run(world.config()) == 2
    assert not world.marker.exists()


def test_a_manifest_that_is_not_utf8_or_is_a_directory_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    manifest = world.db / "manifest.txt"
    manifest.write_bytes(b"sha256=\xff\xfe\n")
    assert world.run(world.config()) == 2
    manifest.unlink()
    manifest.mkdir()
    assert world.run(world.config()) == 2
    assert not world.marker.exists()


def test_a_manifest_with_the_right_hash_in_a_second_line_wins_the_last_line_only(tmp_path: Path) -> None:
    """Pins the behaviour: the last `sha256=` line decides, so a manifest with a wrong second line is refused."""
    world = World(tmp_path)
    manifest = world.db / "manifest.txt"
    manifest.write_text(manifest.read_text(encoding="utf-8") + "sha256=" + "0" * 64 + "\n", encoding="utf-8")
    assert world.run(world.config()) == 2


@pytest.mark.parametrize("age", [30, 31, 400])
def test_a_database_30_days_or_older_is_exit_2_with_no_way_around_it(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, age: int
) -> None:
    for name in ("SCA_MAX_DB_AGE_DAYS", "SECURITY_DB_MAX_DAYS", "OSV_SCANNER_ALLOW_STALE", "SECURITY_ALLOW_STALE_DB"):
        monkeypatch.setenv(name, "9999")
    world = World(tmp_path, age=age)
    assert world.run(world.config()) == 2
    assert not world.marker.exists()


def test_a_non_utf8_or_unreadable_requirements_file_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    (world.repo / "requirements.txt").write_bytes(b"pyyaml==6.0.3\n\xff\xfe\n")
    assert world.run(world.config()) == 2
    (world.repo / "requirements.txt").unlink()  # tracked, gone from disk
    assert world.run(world.config()) == 2
    assert not world.marker.exists()


def test_a_requirements_file_with_a_second_empty_one_is_exit_2(tmp_path: Path) -> None:
    files = {"requirements.txt": "idna==3.7\n", "sub/requirements-x.txt": "\n"}
    world = World(tmp_path, files=files)
    assert world.run(world.config()) == 2  # one file without a pin makes the whole run untrusted


def test_a_root_that_is_missing_a_file_or_a_subdirectory_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    config = world.config()
    assert sca.run(tmp_path / "nonexistent", config) == 2
    (world.repo / "sub").mkdir()
    assert sca.run(world.repo / "sub", config) == 2
    assert sca.run(world.repo / "requirements.txt", config) == 2
    assert not world.marker.exists()


def test_the_command_line_entry_refuses_a_bad_root_with_exit_2(tmp_path: Path) -> None:
    assert sca.main(["--root", str(tmp_path / "nonexistent")]) == 2


def test_hostile_file_names_are_scanned_and_printed_escaped(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    body = "idna==3.7\n"
    names = ["requirements-a b.txt", "requirements-\u00e9.txt", "requirements-'q.txt", "requirements-\x1b[31m.txt"]
    files = {"requirements.txt": body, **{f"sub/{n}": body for n in names}}
    world = World(tmp_path, files=files)
    one = world.packages()[2]  # idna only
    report = world.raw_report([one])
    assert world.run(world.config(report, rc=0)) == 0
    out = capsys.readouterr().out
    assert "\x1b" not in out
    assert out.count("package(s)") == len(names) + 1
