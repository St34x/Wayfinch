# SPDX-License-Identifier: Apache-2.0
"""sast.run with the real, pinned opengrep and the real rules over throw-away git repositories: hostile file names,
a huge file, an excluded path, a tracked file that is gone, a tracked symlink, a missing binary."""

import subprocess
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import date
from pathlib import Path

import common
import pytest
import real_tools
import sast

real_opengrep = real_tools.real_opengrep  # the gate fixture of real_tools.py

TODAY = date(2026, 10, 30)
POSITIVE = (sast.HERE / "tests" / "rule-samples" / "wayfinch.aiohttp-app-no-client-max-size.pos.py.txt").read_text(
    encoding="utf-8"
)
RULE = "wayfinch.aiohttp-app-no-client-max-size"


def make_repo(tmp: Path, files: dict[str, str]) -> Path:
    repo = tmp / "repo"
    repo.mkdir()
    subprocess.run(["git", "-C", str(repo), "init", "-q"], check=True)
    for name, text in files.items():
        path = repo / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")
    subprocess.run(["git", "-C", str(repo), "add", "-A"], check=True)
    return repo


def config(tmp: Path) -> sast.Config:
    empty = tmp / "triage.toml"
    empty.write_text("", encoding="utf-8")
    return sast.Config(sast.HERE / "rules", sast.HERE / "tests" / "rule-samples", empty, timeout=120)


@pytest.mark.usefixtures("real_opengrep")
@pytest.mark.parametrize(
    "name",
    [
        "tools/-x.py",
        "tools/a b.py",
        "tools/n\nl.py",
        "tools/it's.py",
        "tools/a[1].py",
        "tools/a*b.py",
    ],
)
def test_a_hostile_file_name_is_scanned_as_a_file_and_its_finding_is_reported(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], name: str
) -> None:
    repo = make_repo(tmp_path, {name: POSITIVE, "tools/ok.py": "x = 1\n"})
    assert sast.run(repo, config(tmp_path), TODAY) == 1
    out = capsys.readouterr().out
    assert f"FAIL ERROR {RULE} {common.printable(name)}:" in out  # a newline in the name is printed escaped
    assert "1 untriaged ERROR" in out


def test_a_non_ascii_file_name_is_exit_2_with_a_reason(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    """opengrep 1.31 mangles a non-ASCII path in paths.scanned and drops its findings (QA F3): the runner refuses."""
    repo = make_repo(tmp_path, {"tools/ü.py": POSITIVE, "tools/ok.py": "x = 1\n"})
    assert sast.run(repo, config(tmp_path), TODAY) == 2
    assert "non-ASCII file name" in capsys.readouterr().err


@pytest.mark.usefixtures("real_opengrep")
def test_a_clean_tree_of_hostile_names_is_exit_0(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    names = ["tools/-x.py", "tools/a b.py", "tools/n\nl.py", "tools/--config.py"]
    repo = make_repo(tmp_path, {name: "x = 1\n" for name in names})
    assert sast.run(repo, config(tmp_path), TODAY) == 0
    assert "0 finding(s), 0 untriaged ERROR" in capsys.readouterr().out


@pytest.mark.usefixtures("real_opengrep")
def test_a_file_over_the_scanner_size_limit_is_exit_2_not_a_silent_skip(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    repo = make_repo(tmp_path, {"tools/ok.py": "x = 1\n", "tools/huge.py": "x = 1\n" * 600_000})
    assert sast.run(repo, config(tmp_path), TODAY) == 2
    assert (
        "opengrep reported" in capsys.readouterr().err
    )  # a Timeout error entry on this build; a skipped entry is also exit 2


@pytest.mark.usefixtures("real_opengrep")
def test_a_finding_in_an_excluded_tests_path_is_not_scanned_and_does_not_fail(tmp_path: Path) -> None:
    repo = make_repo(
        tmp_path,
        {"tools/ok.py": "x = 1\n", "tools/tests/bad.py": POSITIVE, "tools/security/tests/bad.py": POSITIVE},
    )
    assert sast.run(repo, config(tmp_path), TODAY) == 0


@pytest.mark.usefixtures("real_opengrep")
def test_a_triage_entry_for_an_excluded_path_is_stale_and_fails(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    repo = make_repo(tmp_path, {"tools/ok.py": "x = 1\n", "tools/tests/bad.py": POSITIVE})
    cfg = config(tmp_path)
    cfg.triage_file.write_text(
        f'[[triage]]\ntool = "opengrep"\nid = "{RULE}"\npath = "tools/tests/bad.py"\nsnippet = "0123456789ab"\n'
        'verdict = "accepted"\nreason = "an entry for a file the scan never reads"\nexpires = 2026-12-01\n',
        encoding="utf-8",
    )
    assert sast.run(repo, cfg, TODAY) == 1
    assert "triage stale" in capsys.readouterr().out


def test_a_tracked_file_deleted_from_disk_is_exit_2(tmp_path: Path) -> None:
    repo = make_repo(tmp_path, {"tools/ok.py": "x = 1\n", "tools/gone.py": "x = 2\n"})
    (repo / "tools" / "gone.py").unlink()
    assert sast.run(repo, config(tmp_path), TODAY) == 2


def test_a_tracked_symlink_to_a_file_outside_the_tree_is_never_a_clean_scan(tmp_path: Path) -> None:
    outside = tmp_path / "outside.py"
    outside.write_text(POSITIVE, encoding="utf-8")
    repo = make_repo(tmp_path, {"tools/ok.py": "x = 1\n"})
    (repo / "tools" / "link.py").symlink_to(outside)
    subprocess.run(["git", "-C", str(repo), "add", "-A"], check=True)
    assert sast.run(repo, config(tmp_path), TODAY) in (1, 2)


def test_a_missing_scanner_binary_is_exit_2_and_names_the_binary(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    repo = make_repo(tmp_path, {"tools/ok.py": "x = 1\n"})
    empty_tools = tmp_path / "no-tools"
    empty_tools.mkdir()

    @contextmanager
    def copy() -> Iterator[Path]:
        with common.verified_copy("opengrep", tools=empty_tools) as binary:
            yield binary

    cfg = sast.Config(sast.HERE / "rules", sast.HERE / "tests" / "rule-samples", config(tmp_path).triage_file, copy)
    assert sast.run(repo, cfg, TODAY) == 2
    assert "opengrep" in capsys.readouterr().err


def test_a_tree_that_is_not_a_work_tree_is_exit_2(tmp_path: Path) -> None:
    assert sast.run(tmp_path, config(tmp_path), TODAY) == 2
