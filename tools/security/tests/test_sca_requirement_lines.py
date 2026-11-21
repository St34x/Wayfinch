# SPDX-License-Identifier: Apache-2.0
"""sca.run: each requirements line is parsed, and the (name, version) pairs of the file must equal the pairs the scanner
reported (T1.208d fix round: B1 unanchored `==` count, S208d-I1 URL and `-r` lines, QA F1 and F2, I3 and I4)."""

import json
import tempfile
from pathlib import Path

import pytest
from sca_world import World

H = " \\\n    --hash=sha256:" + "ab" * 32
HEAD = ["pyyaml==5.3.1", "urllib3==1.25.8", "idna==3.7"]  # the three packages the stub scanner lists


def world_of(tmp: Path, lines: list[str]) -> World:
    return World(tmp, {"requirements.txt": "\n".join(lines) + "\n"})


@pytest.mark.parametrize(
    "lines",
    [
        ['pyyaml==5.3.1 ; sys_platform == "win32"', *HEAD[1:]],  # a marker holds `==`
        [HEAD[0], HEAD[1], "idna==3.7  # was idna==3.6"],  # a trailing comment holds a pin
        ["# keep urllib3==1.26 for X", *HEAD],  # a comment line holds a pin
        ["", "   # indented comment foo==1.0", *HEAD, ""],
        ["PyYAML==5.3.1", "URLLIB3 == 1.25.8", "idna[extra]==3.7"],  # names are normalised, spaces and extras allowed
        ['pyyaml==5.3.1 ; python_version >= "3"' + H, "urllib3==1.25.8" + H, "idna==3.7" + H],
        [*HEAD, "idna==3.7 ; sys_platform == 'win32'"],  # the same pair twice (two markers)
    ],
)
def test_a_legal_requirements_file_is_scanned_and_exits_0(tmp_path: Path, lines: list[str]) -> None:
    world = world_of(tmp_path, lines)
    assert world.run(world.config()) == 0
    assert world.marker.exists()


@pytest.mark.parametrize(
    "extra",
    [
        "requests @ https://example.invalid/requests-2.0.tar.gz",  # a direct URL: the scanner skips it
        "-r other.txt",  # an include: not followed
        "-c constraints.txt",
        "-e .",
        "--index-url https://example.invalid/simple",
        "pyyaml==5.3.*",  # a wildcard cannot match an advisory
        "requests>=2.0",
        "requests~=2.0",
        "requests",
        "requests==",
        "requests==1.0 idna==3.7",  # two pins on a line
        "requests===1.0",
        "\ufeffrequests==1.0",
    ],
)
def test_any_other_line_is_exit_2_before_the_scanner_runs(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], extra: str
) -> None:
    world = world_of(tmp_path, [*HEAD, extra])
    assert world.run(world.config()) == 2
    err = capsys.readouterr().err
    assert "requirements.txt:4" in err and "not a plain `name==version` pin" in err
    assert not world.marker.exists()


def test_the_same_count_with_another_version_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = world_of(tmp_path, ["pyyaml==5.3.2", *HEAD[1:]])  # the stub reports pyyaml 5.3.1
    assert world.run(world.config()) == 2
    err = capsys.readouterr().err
    assert "pyyaml==5.3.1" in err and "pyyaml==5.3.2" in err


def test_a_report_with_a_package_the_file_does_not_pin_is_exit_2(tmp_path: Path) -> None:
    world = world_of(tmp_path, HEAD[:2])
    assert world.run(world.config()) == 2  # the stub lists idna as well


def test_a_second_result_is_exit_2_also_without_findings(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    once = json.loads(world.report())["results"][0]
    assert world.run(world.config(json.dumps({"results": [once, once]}), rc=0)) == 2
    assert "2 results" in capsys.readouterr().err


def test_an_os_error_while_writing_the_private_copies_is_exit_2(
    tmp_path: Path, capsys: pytest.CaptureFixture[str], monkeypatch: pytest.MonkeyPatch
) -> None:
    world = World(tmp_path)
    config = world.config()

    def full(*_: object, **__: object) -> None:
        raise OSError(28, "No space left on device")

    monkeypatch.setattr(Path, "write_bytes", full)
    assert world.run(config) == 2
    assert "No space left" in capsys.readouterr().err
    monkeypatch.undo()
    monkeypatch.setattr(tempfile, "TemporaryDirectory", full)
    assert world.run(config) == 2
    assert not world.marker.exists()
