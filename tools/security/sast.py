# SPDX-License-Identifier: Apache-2.0
"""SAST runner: opengrep over the tracked Python files with only the in-repo rules.

    python tools/security/sast.py [--root DIR]

`--root` (default: the repo top of this script) must be the top of a git work tree. The rules directory, the samples and
triage.toml are siblings of this script, never taken from the environment or from `--root`. Exit 0 clean, 1 an
untriaged ERROR finding or a triage problem (stale, expired or invalid entry; only the `opengrep` entries of triage.toml
count, an `osv` entry is `sca.py`'s), 2 the scan cannot be trusted (any
`SecurityError`: binary or rules fail their guard, zero files, report with errors or skipped files, scanned files differ
from our own list, opengrep exits non-zero, unparsable report, timeout). Nothing of the scanned tree is executed. A
non-zero exit is explained by opengrep's stderr or, empty under `--quiet`, the errors of its report; every printed
line escapes control characters and `\\` (`printable`), so a crafted file name cannot forge a report line.

Rules and their false negatives: the one list (the `rules/taint.yaml` header and the README point here); a clean run
is not proof. The taint rules 4-5 read aiohttp request parts (`match_info`, `query`, `headers`, `cookies` incl.
`get`/`getone`/`getall`, `rel_url`, `path`, `path_qs`, `raw_path`, `query_string`, `json`/`text`/`read`/`post`/
`multipart`, `content.*`) of a receiver named `request`, `req` or `self.request`, and websocket frames (`receive*(...)`,
`async for m in` `ws`, `websocket`, `x.ws`, `x._ws`, `x.websocket`); path sinks are a closed list (`open`, `os.open`,
`io.open`, `Path`, `os.path.join`, `shutil.*`, `/`, `joinpath`, `os.remove`/`unlink`/`rename`/`makedirs`/...). Missed:
any other receiver or iterable name, `.items()`/`getattr` of a request part, a slice (`request.path[1:]`, `x[1:]`:
opengrep 1.31 drops the taint of every source), a helper call (taint is intraprocedural). `n / tainted` is a false
positive of the `/` sink. `basename`/`Path(...).name` reduce a value to one component but do not stop `..`; the rule
message says so. Rule 6 (`log-secret-named-value`) matches the logger name case-insensitively (`log`, `logger`, `_LOG`,
`logging.getLogger(...)`), no other logger name and no direct `sys.stderr`/file `write`. Rules 6-7 are name-based and
miss `"%s" % token`, `.format(token)`, `str(token)` and an argv list built in a variable. The TLS rule misses `setattr`,
`**kwargs` and `verify_mode = 0`.
"""

import argparse
import json
import os
import sys
import tempfile
from collections.abc import Callable, Mapping, Sequence
from contextlib import AbstractContextManager
from dataclasses import dataclass, field
from datetime import date
from pathlib import Path
from typing import Any, NamedTuple

import common
import sast_rules
import triage
from common import SecurityError, child_env, git_files, printable, repo_top, run_tool, verified_copy

HERE = Path(__file__).resolve().parent
# Directories in scope; the pathspecs are git's default (fnmatch) kind, where `*` also crosses `/`.
SCOPE = ("hermes-plugin/glasses", "protocol", "tools")
EXCLUDE = ":(exclude)*/tests/*"
FAILING = "ERROR"
NO_MESSAGE = " with no message on stderr or in its report"  # opengrep `--quiet` often writes nothing to stderr


class Hit(NamedTuple):
    rule: str
    severity: str
    path: str
    line: int
    snippet: str


@dataclass(frozen=True)
class Config:
    rules: Path = HERE / "rules"
    samples: Path = HERE / "tests" / "rule-samples"
    triage_file: Path = HERE / "triage.toml"
    copy: Callable[[], AbstractContextManager[Path]] = field(default=lambda: verified_copy("opengrep"))
    timeout: float = common.RUN_TIMEOUT_S


def scope_patterns() -> list[str]:
    return [f"{directory}/*.py" for directory in SCOPE] + [EXCLUDE]


def build_argv(binary: Path, rules: Path, files: Sequence[str]) -> list[str]:
    """The one command line: local rules only, no network features (no `--config auto`, `p/...`, URL, `--pro`).
    `rules` is the guard's canonical file (`sast_rules.write_config`), never a rule file of the repo.
    `--disable-nosem`: an inline `# nosemgrep` comment never hides a finding; every suppression is in triage.toml."""
    return [
        str(binary),
        "scan",
        "--config",
        str(rules),
        "--json",
        "--quiet",
        "--disable-version-check",
        "--disable-nosem",
        "--no-rewrite-rule-ids",
        "--",
        *files,
    ]


def _list(report: dict[str, Any], key: str) -> list[Any]:
    value = report.get(key)
    if not isinstance(value, list):
        raise SecurityError(f"opengrep report: {key} is missing or not a list")
    return value


def _hit(item: Any, top: Path) -> Hit:
    try:
        extra = item["extra"]
        absolute = Path(os.path.normpath(item["path"]))
        lines = str(extra["lines"]).split("\n")
        return Hit(
            str(item["check_id"]), str(extra["severity"]), absolute.relative_to(top).as_posix(),
            int(item["start"]["line"]), triage.snippet_hash(lines),
        )  # fmt: skip
    except (KeyError, TypeError, ValueError) as exc:
        raise SecurityError(f"opengrep report: a result is malformed: {exc!r}") from exc


def parse_report(text: str, top: Path, files: Sequence[str]) -> list[Hit]:
    """The findings of an opengrep JSON report; any sign that the scan was partial is a SecurityError."""
    try:
        report = json.loads(text)
    except (ValueError, RecursionError) as exc:  # RecursionError: a deeply nested report
        raise SecurityError(f"opengrep report is not JSON: {exc}") from exc
    if not isinstance(report, dict) or not isinstance(report.get("paths"), dict):
        raise SecurityError("opengrep report has no paths object")
    if _list(report, "errors"):
        raise SecurityError(f"opengrep reported {len(report['errors'])} error(s): {report['errors'][:2]!r}")
    # opengrep writes `paths.skipped` only when a file was skipped and `skipped_rules` always; both must be empty.
    skipped = _list({"skipped": [], **report["paths"]}, "skipped")
    if skipped:
        raise SecurityError(f"opengrep skipped {len(skipped)} file(s): {skipped[:3]!r}")
    if _list({"skipped_rules": [], **report}, "skipped_rules"):
        raise SecurityError(f"opengrep skipped rule(s): {report['skipped_rules'][:3]!r}")
    scanned = {os.path.normpath(str(path)) for path in _list(report["paths"], "scanned")}
    expected = {os.path.normpath(str(top / name)) for name in files}
    if not files or len(scanned) != len(files) or scanned != expected:
        raise SecurityError(f"opengrep scanned {len(scanned)} file(s), the runner listed {len(files)}")
    return [_hit(item, top) for item in _list(report, "results")]


def scan_env(tmp: Path) -> dict[str, str]:
    """`child_env` over a private home; opengrep fails when its XDG directories do not exist, so they are made."""
    env = child_env(tmp, tmp / "osv")
    for name, value in env.items():
        if name.startswith("XDG_"):
            Path(value).mkdir(parents=True, exist_ok=True)
    return env


def _check_hits(hits: Sequence[Hit], rules: Mapping[str, str]) -> list[Hit]:
    """A rule id the guard did not return, or a severity other than the one the guard read for that rule, means a
    rule the guard could not read (an ERROR rule turned INFO must not pass)."""
    for hit in hits:
        if rules.get(hit.rule) != hit.severity:
            raise SecurityError(f"opengrep report: rule {hit.rule!r} severity {hit.severity!r} is not a guarded rule")
    return list(hits)


def scan(top: Path, config: Config) -> list[Hit]:
    """Guard the rules, list the scope once, run the verified binary, parse the report."""
    guarded = sast_rules.load_rules(config.rules, config.samples)
    files = git_files(top, scope_patterns())  # raises when nothing matches: zero files are exit 2
    odd = [name for name in files if not name.isascii()]
    if odd:  # opengrep 1.31 mangles such a name in paths.scanned and drops its findings (probe 2026-10-30)
        raise SecurityError(f"opengrep cannot scan a non-ASCII file name; rename {odd[0]!r}")
    with config.copy() as binary, tempfile.TemporaryDirectory(prefix="sast-") as tmp:
        env = scan_env(Path(tmp))
        rules = sast_rules.write_config(guarded.config, Path(tmp))  # the validated tree, never a rule file
        argv = build_argv(binary, rules, [str(top / name) for name in files])
        done = run_tool(argv, env, config.timeout)
    if done.returncode != 0:
        why = _failure(done.stderr, done.stdout)
        raise SecurityError(f"opengrep exited {done.returncode}" + (f": {why}" if why else NO_MESSAGE))
    return _check_hits(parse_report(done.stdout, top, files), guarded.severities)


def _failure(stderr: str, stdout: str) -> str:
    """Why opengrep failed: its stderr, else (empty under `--quiet`) `type: message` of the first two report errors."""
    if stderr.strip():
        return stderr.strip()[:300]
    try:
        errors = json.loads(stdout)["errors"][:2]
        return "; ".join(f"{error['type']}: {error['message']}" for error in errors)[:300]
    except (ValueError, KeyError, TypeError, RecursionError):
        return ""


def _report(hits: Sequence[Hit], details: dict[triage.Finding, Hit], applied: triage.Applied) -> int:
    failing = [f for f in applied.active if details[f].severity == FAILING]
    for finding in applied.active:
        hit = details[finding]
        mark = "FAIL" if finding in failing else "info"
        sys.stdout.write(printable(f"{mark} {hit.severity} {hit.rule} {hit.path}:{hit.line}") + "\n")
        if finding in failing:
            sys.stdout.write(triage.stanza(finding))
    for label, entries in (("stale", applied.stale), ("expired", applied.expired), ("expiring", applied.expiring)):
        for entry in entries:
            sys.stdout.write(printable(f"triage {label}: {entry.id} {entry.path}") + "\n")
    sys.stdout.write(f"sast: {len(hits)} finding(s), {len(failing)} untriaged ERROR\n")
    bad = failing or applied.stale or applied.expired
    return common.EXIT_FINDING if bad else common.EXIT_OK


def run(root: Path, config: Config | None = None, today: date | None = None) -> int:
    """The exit code of one run; a `SecurityError` is printed and ends in 2."""
    config, today = config or Config(), today or date.today()
    try:
        triage_file = triage.load_triage(config.triage_file, today)
        hits = scan(repo_top(root), config)
    except SecurityError as exc:
        sys.stderr.write(f"sast: {printable(str(exc))}\n")
        return common.EXIT_ERROR
    details = {triage.Finding("opengrep", h.rule, h.path, h.snippet): h for h in hits}
    applied = triage.apply(list(details), [e for e in triage_file.entries if e.tool == "opengrep"], today)  # not osv's
    for problem in triage_file.problems:
        sys.stdout.write(printable(f"triage problem: {problem}") + "\n")
    code = _report(hits, details, applied)
    return common.EXIT_FINDING if triage_file.problems else code


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="opengrep over the tracked Python files with the in-repo rules")
    parser.add_argument("--root", type=Path, default=common.REPO, help="top of the git work tree to scan")
    return run(parser.parse_args(argv).root)


if __name__ == "__main__":
    sys.exit(main())
