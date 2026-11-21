# SPDX-License-Identifier: Apache-2.0
"""sast.run with a stub scanner binary that prints a canned JSON report: command line, environment, threshold, triage,
and every way a scan must not be trusted (exit 2)."""

import json
import subprocess
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from datetime import date, timedelta
from pathlib import Path
from typing import Any

import common
import pytest
import sast
import triage

from test_common_verified_copy import KEY, OTHER_BYTES, setup_cache

TODAY = date(2026, 10, 30)
GOOD_RULE = (
    "# SPDX-License-Identifier: Apache-2.0\nrules:\n  - id: wayfinch.demo\n    severity: ERROR\n"
    "    languages: [python]\n    message: m\n    pattern: os.system(...)\n"
)
IN_SCOPE = ("hermes-plugin/glasses/g.py", "protocol/p.py", "tools/a.py")
OUT_OF_SCOPE = ("tools/tests/t.py", "tools/security/tests/u.py", "docs/x.py", "tools/notes.txt")
LINE = 'os.system("x")'


class World:
    def __init__(self, tmp: Path, names: tuple[str, ...] = IN_SCOPE + OUT_OF_SCOPE) -> None:
        self.tmp = tmp
        self.repo = tmp / "repo"
        self.repo.mkdir()
        subprocess.run(["git", "-C", str(self.repo), "init", "-q"], check=True)
        for name in names:
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("x = 1\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(self.repo), "add", "-A"], check=True)
        self.rules = tmp / "rules"
        self.rules.mkdir()
        (self.rules / "demo.yaml").write_text(GOOD_RULE, encoding="utf-8")
        self.samples = tmp / "samples"
        self.samples.mkdir()
        for kind in ("pos", "neg"):
            (self.samples / f"wayfinch.demo.{kind}.py.txt").write_text("x = 1\n", encoding="utf-8")
        self.triage = tmp / "triage.toml"
        self.triage.write_text("", encoding="utf-8")
        self.marker = tmp / "stub-ran"
        self.stub = tmp / "stub.sh"

    def files(self, names: tuple[str, ...] = IN_SCOPE) -> list[str]:
        return [str(self.repo / name) for name in names]

    def result(self, severity: str = "ERROR", name: str = "tools/a.py") -> dict[str, object]:
        return {
            "check_id": "wayfinch.demo",
            "path": str(self.repo / name),
            "start": {"line": 2},
            "extra": {"severity": severity, "lines": LINE},
        }

    def config(self, report: object | None = None, rc: int = 0, pause: float = 0, timeout: float = 30) -> sast.Config:
        text = report if isinstance(report, str) else json.dumps(self.report() if report is None else report)
        (self.tmp / "report.json").write_text(text, encoding="utf-8")
        script = (
            f"#!/bin/sh\necho ran > '{self.marker}'\nprintf '%s\\n' \"$@\" > '{self.tmp}/argv.txt'\n"
            f"env > '{self.tmp}/env.txt'\n"
            'for d in "$XDG_CACHE_HOME" "$XDG_CONFIG_HOME" "$XDG_DATA_HOME" "$XDG_STATE_HOME"; do\n'
            f"  test -d \"$d\" || exit 9\ndone\nsleep {pause}\ncat '{self.tmp}/report.json'\nexit {rc}\n"
        )
        self.stub.write_text(script, encoding="utf-8")
        self.stub.chmod(0o700)

        @contextmanager
        def copy() -> Iterator[Path]:
            yield self.stub

        return sast.Config(self.rules, self.samples, self.triage, copy, timeout)

    def report(self, results: tuple[dict[str, object], ...] = (), **changes: Any) -> dict[str, object]:
        body: dict[str, object] = {
            "results": list(results),
            "errors": [],
            "paths": {"scanned": self.files(), "skipped": []},
        }
        body.update(changes)
        return body


def run(world: World, config: sast.Config) -> int:
    return sast.run(world.repo, config, TODAY)


def entry(snippet: str, expires: date, reason: str = "the matched line only runs a constant command") -> str:
    return (
        f'[[triage]]\ntool = "opengrep"\nid = "wayfinch.demo"\npath = "tools/a.py"\nsnippet = "{snippet}"\n'
        f'verdict = "accepted"\nreason = "{reason}"\nexpires = {expires.isoformat()}\n'
    )


def test_the_command_line_and_the_environment(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("SEMGREP_APP_TOKEN", "do-not-pass")
    world = World(tmp_path)
    assert run(world, world.config()) == 0
    argv = (tmp_path / "argv.txt").read_text(encoding="utf-8").split("\n")[:-1]
    flags = [
        "scan", "--config", argv[2], "--json", "--quiet", "--disable-version-check", "--disable-nosem",
    ]  # fmt: skip
    assert argv[2].endswith("/guarded-rules/rules.json")  # the canonical file of the guard, never the rules directory
    assert argv == [*flags, "--no-rewrite-rule-ids", "--", *world.files()]
    options = " ".join(argv[: argv.index("--")])
    assert not any(word in options for word in ("auto", "http", "--pro", "--login", " p/", " r/"))
    env = dict(
        line.split("=", 1) for line in (tmp_path / "env.txt").read_text(encoding="utf-8").split("\n") if "=" in line
    )
    assert env["SEMGREP_SEND_METRICS"] == "off"
    assert env["SEMGREP_ENABLE_VERSION_CHECK"] == "0"
    assert env["PATH"] == common.SAFE_PATH
    assert "SEMGREP_APP_TOKEN" not in env


def test_an_untriaged_error_fails_and_prints_a_stanza(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report((world.result(),)))) == 1
    out = capsys.readouterr().out
    assert "FAIL ERROR wayfinch.demo tools/a.py:2" in out
    assert triage.snippet_hash([LINE]) in out


def test_a_warning_is_listed_and_does_not_fail(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    (world.rules / "demo.yaml").write_text(GOOD_RULE.replace("ERROR", "WARNING"), encoding="utf-8")
    assert run(world, world.config(world.report((world.result("WARNING"),)))) == 0
    assert "info WARNING wayfinch.demo tools/a.py:2" in capsys.readouterr().out


def test_a_triaged_error_passes_and_a_stale_entry_fails(tmp_path: Path) -> None:
    world = World(tmp_path)
    world.triage.write_text(entry(triage.snippet_hash([LINE]), TODAY + timedelta(days=30)), encoding="utf-8")
    assert run(world, world.config(world.report((world.result(),)))) == 0
    assert run(world, world.config()) == 1  # no finding any more: the entry is stale


def test_an_expired_entry_and_a_policy_problem_fail(tmp_path: Path) -> None:
    world = World(tmp_path)
    snippet = triage.snippet_hash([LINE])
    world.triage.write_text(entry(snippet, TODAY), encoding="utf-8")
    assert run(world, world.config(world.report((world.result(),)))) == 1
    world.triage.write_text(entry(snippet, TODAY + timedelta(days=30), reason="short"), encoding="utf-8")
    assert run(world, world.config(world.report((world.result(),)))) == 1


def test_a_structural_triage_error_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    world.triage.write_text("[[triage]\n", encoding="utf-8")
    assert run(world, world.config()) == 2
    assert not world.marker.exists()


@pytest.mark.parametrize(
    "changes",
    [
        lambda w: {"errors": [{"message": "parse error"}]},
        lambda w: {"paths": {"scanned": w.files(), "skipped": [{"path": "tools/a.py"}]}},
        lambda w: {"paths": {"scanned": []}},
        lambda w: {"paths": {"scanned": ["/elsewhere/g.py", "/elsewhere/p.py", "/elsewhere/a.py"]}},
        lambda w: {"paths": None},
    ],
)
def test_a_report_that_is_not_complete_is_exit_2(tmp_path: Path, changes: Callable[[World], dict[str, Any]]) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report(**changes(world)))) == 2


def test_one_scanned_file_fewer_than_listed_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    assert run(world, world.config(world.report(paths={"scanned": world.files()[:2]}))) == 2
    assert "scanned 2 file(s), the runner listed 3" in capsys.readouterr().err


def test_a_failing_scanner_or_a_bad_report_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    assert run(world, world.config(rc=3)) == 2
    assert run(world, world.config("not json")) == 2
    assert run(world, world.config("[]")) == 2
    assert run(world, world.config(world.report((dict(world.result(), extra={}),)))) == 2


def test_a_scanner_that_times_out_is_exit_2(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    world = World(tmp_path)
    assert run(world, world.config(pause=30, timeout=0.5)) == 2
    assert "timed out" in capsys.readouterr().err


def test_zero_files_in_scope_is_exit_2_and_the_scanner_never_runs(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path, OUT_OF_SCOPE)
    assert run(world, world.config()) == 2
    assert "matched no file" in capsys.readouterr().err
    assert not world.marker.exists()


def test_a_scope_with_files_under_one_root_only_is_scanned(tmp_path: Path) -> None:
    world = World(tmp_path, ("protocol/p.py", "docs/x.py"))
    config = world.config(world.report(paths={"scanned": world.files(("protocol/p.py",))}))
    assert run(world, config) == 0
    assert "protocol/p.py" in (tmp_path / "argv.txt").read_text(encoding="utf-8")


def test_a_bad_rules_directory_stops_before_the_scanner(tmp_path: Path) -> None:
    world = World(tmp_path)
    (world.rules / "LICENSE").write_text("x", encoding="utf-8")
    assert run(world, world.config()) == 2
    assert not world.marker.exists()


def test_a_binary_that_does_not_match_its_pin_is_exit_2_and_never_runs(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    world = World(tmp_path)
    tools, pins, _binary = setup_cache(tmp_path / "cache", OTHER_BYTES)
    base = world.config()
    config = sast.Config(
        base.rules,
        base.samples,
        base.triage_file,
        lambda: common.verified_copy("opengrep", tools=tools, pins=pins, key=KEY),
    )
    assert run(world, config) == 2
    assert "does not match the pin" in capsys.readouterr().err
    assert not world.marker.exists()


def test_a_subdirectory_as_root_is_exit_2(tmp_path: Path) -> None:
    world = World(tmp_path)
    assert sast.run(world.repo / "tools", world.config(), TODAY) == 2
