# SPDX-License-Identifier: Apache-2.0
"""SCA runner: OSV-Scanner over the tracked `requirements*.txt` files, offline, against the fetched OSV database.

    python tools/security/sca.py [--root DIR]

`--root` (default: the repo top of this script) must be the top of a git work tree. triage.toml is a sibling of this
script and the database is `<tools dir>/osv-db`, never taken from `--root`. Exit 0 clean, 1 an untriaged advisory of
CVSS 7.0 or more or without a score (unrated counts as HIGH) or a triage problem (stale, expired or invalid entry), 2
the scan cannot be trusted (any `SecurityError`: binary, database file, manifest or hash fail their check, the database
is 30 days old or more, no requirements file or no pin in one, a requirements line that is not blank, a comment or a
plain `name==version` pin (a direct URL, `-r` include, wildcard, range or option line: the scanner would skip it), a
line break other than `\\n` and `\\r\\n` (pip also splits on a lone CR, VT, FF, `\\x1c`-`\\x1e`, NEL, U+2028 and
U+2029, so a pin could hide behind it in a comment or marker; the message names the file and line), exit
128 (no packages), any exit other than 0 and 1, rc and the parsed findings disagree, the (normalised name, version)
pairs the scanner lists differ from the pairs parsed from the file, not exactly one result in the report, unparsable
report, a scratch directory that cannot be written, timeout). From 7 days the database age is a warning. No knob
silences the age check.

OSV-Scanner v2.7.0 (probed 2026-10-31): `scan source --offline --no-resolve --all-packages --format json --lockfile
requirements.txt:<file>`; the JSON lists every package (`results[].packages[].package`) and, per advisory group,
`groups[].ids`, `aliases` and `max_severity` (a CVSS score string, empty when unrated). It reads the `--hash=` lines of
`requirements-dev.txt` without losing a package (40 packages for 40 pins), so no stripped copy is made. v2.7.0 looks for
`<OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY>/osv-scalibr/PyPI/all.zip`; the fetched file lives at `osv-db/osv-scanner/PyPI/`,
so the runner writes the hashed bytes to a private directory in that layout. The scanner reads a private copy of each
requirements file and a private empty `--config`, so no `osv-scanner.toml` in the tree can ignore an advisory.
Nothing of the scanned tree is executed.
"""

import argparse
import hashlib
import hmac
import json
import math
import re
import sys
import tempfile
from collections.abc import Callable, Sequence
from contextlib import AbstractContextManager
from dataclasses import dataclass, field
from datetime import date
from pathlib import Path
from typing import Any, NamedTuple

import common
import triage
from common import SecurityError, child_env, git_files, printable, repo_top, run_tool, verified_copy

HERE = Path(__file__).resolve().parent
DB_WARN_DAYS = 7
DB_MAX_DAYS = 30
FAIL_SCORE = 7.0
EXIT_NO_PACKAGES = 128
_PIN = re.compile(  # name[extras] == version, an optional `; marker`, any `--hash=algo:hex` options: nothing else
    r"(?P<name>[A-Za-z0-9][A-Za-z0-9._-]*)[ \t]*(?:\[[^\]\n]*\])?[ \t]*=="
    r"[ \t]*(?P<version>[A-Za-z0-9][A-Za-z0-9._+!-]*)(?:[ \t]*;[^\n]*?)?(?:[ \t]+--hash=[A-Za-z0-9]+:[0-9A-Fa-f]+)*",
    re.ASCII,
)
_COMMENT = re.compile(r"(^|[ \t]+)#.*$", re.ASCII)  # pip's comment rule: `#` at the start or after whitespace
_HIDDEN_BREAK = re.compile(r"[\v\f\x1c-\x1e\x85\u2028\u2029]|\r(?!\n)")  # `str.splitlines()` breaks other than \n, \r\n
Pins = frozenset[tuple[str, str]]  # (PEP 503 name, lower-case version)
_SHA256 = re.compile(r"[0-9a-f]{64}", re.ASCII)
_DAY = re.compile(r"(\d{4}-\d\d-\d\d)T", re.ASCII)


class Hit(NamedTuple):
    id: str
    aliases: tuple[str, ...]
    package: str
    score: float | None  # None: unrated
    path: str


@dataclass(frozen=True)
class Config:
    triage_file: Path = HERE / "triage.toml"
    db: Path = field(default_factory=lambda: common.tools_dir(common.REPO) / "osv-db")
    copy: Callable[[], AbstractContextManager[Path]] = field(default=lambda: verified_copy("osv-scanner"))
    timeout: float = common.RUN_TIMEOUT_S


def build_argv(binary: Path, config_file: Path, lockfile: Path) -> list[str]:
    """The one command line: offline, no transitive resolution, all packages in the JSON, a private config. No URL, no
    `--download-offline-databases`; the database comes from `OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY` (`child_env`)."""
    return [
        str(binary), "scan", "source", "--offline", "--no-resolve", "--all-packages", "--format", "json",
        "--config", str(config_file), "--lockfile", f"requirements.txt:{lockfile}",
    ]  # fmt: skip


def read_database(db: Path, today: date) -> tuple[bytes, list[str]]:
    """The database bytes checked against `manifest.txt` and the status lines; too old or damaged is a SecurityError."""
    archive, manifest = db / "osv-scanner" / "PyPI" / "all.zip", db / "manifest.txt"
    try:
        fields = dict(line.split("=", 1) for line in manifest.read_text(encoding="utf-8").split("\n") if "=" in line)
        data = archive.read_bytes()
    except (OSError, ValueError) as exc:
        raise SecurityError(f"cannot read the OSV database {archive} or its manifest.txt: {exc}") from exc
    digest, day = fields.get("sha256", ""), _DAY.match(fields.get("fetched_utc", ""))
    if not _SHA256.fullmatch(digest) or day is None:
        raise SecurityError(f"{manifest}: manifest.txt needs sha256 and fetched_utc")
    if not hmac.compare_digest(hashlib.sha256(data).hexdigest(), digest):  # not `!=`: the secret-compare SAST rule
        raise SecurityError(f"{archive} does not match the manifest.txt sha256 {digest}: run `make security-fetch`")
    try:
        fetched = date.fromisoformat(day.group(1))
    except ValueError as exc:
        raise SecurityError(f"{manifest}: bad fetched_utc {day.group(1)}") from exc
    age = (today - fetched).days
    if age < 0:
        raise SecurityError(f"{manifest}: fetched_utc {fetched} is in the future")
    if age >= DB_MAX_DAYS:
        raise SecurityError(
            f"OSV DB fetched {fetched} is {age} days old (limit {DB_MAX_DAYS}): run `make security-fetch`"
        )
    line = f"OSV DB fetched {fetched}, sha256 {digest[:12]}, {age} days old"
    return data, [line, f"warning: the OSV DB is {DB_WARN_DAYS} days old or more"][: 2 if age >= DB_WARN_DAYS else 1]


def requirement_files(top: Path) -> list[str]:
    """Tracked files named requirements*.txt, from one `git_files` call; none left after the name filter is exit 2."""
    names = [
        n
        for n in git_files(top, ["*requirements*.txt"])
        if re.fullmatch(r"requirements[^/]*\.txt", n.rsplit("/", 1)[-1])
    ]
    if not names:
        raise SecurityError("no tracked requirements*.txt file")
    return names


def _key(name: str, version: str) -> tuple[str, str]:
    return re.sub(r"[-_.]+", "-", name).lower(), version.lower()


def refuse_hidden_line_breaks(name: str, text: str) -> None:
    """pip reads a file with `str.splitlines()`, this parser with `\\n` (and `\\r\\n`). Any other line break hides a pin
    inside a comment or marker from the scanner and the set check but not from pip: refuse it before parsing."""
    found = _HIDDEN_BREAK.search(text)
    if found:
        line = text.count("\n", 0, found.start()) + 1
        raise SecurityError(
            f"{name}:{line}: line break U+{ord(found[0]):04X} (pip splits there, the scanner does not): "
            "only \\n and \\r\\n may end a line"
        )


def parse_pins(name: str, text: str) -> Pins:
    """The (name, version) pairs of a requirements file. Any line that is not blank, a comment or a plain `==` pin (URL,
    `-r`/`-c`/`-e`/option line, wildcard, range, two pins on a line) is a SecurityError: the scanner would skip it."""
    refuse_hidden_line_breaks(name, text)
    pins, bad, start, parts = set(), [], 0, []
    for number, raw in enumerate([*text.split("\n"), ""], 1):  # the "" ends a file whose last line ends in a backslash
        line = raw.removesuffix("\r")
        start = start or number
        if line.endswith("\\") and not line.lstrip().startswith("#"):  # pip: a backslash joins, except after a comment
            parts.append(line[:-1])
            continue
        code = _COMMENT.sub("", "".join([*parts, line])).strip()
        found = _PIN.fullmatch(code)
        if found:
            pins.add(_key(found["name"], found["version"]))
        elif code:
            bad.append(f"{name}:{start}: not a plain `name==version` pin: {code[:80]}")
        start, parts = 0, []
    if not pins:
        raise SecurityError(f"{name} has no name==version pin")
    if bad:
        raise SecurityError(f"{bad[0]} ({len(bad)} such line(s); URL, include, wildcard and range lines are refused)")
    return frozenset(pins)


def read_requirements(top: Path, name: str) -> tuple[str, Pins]:
    """The text of a requirements file (a regular file, not a symlink) and its parsed pins."""
    path = top / name
    if path.is_symlink() or not path.is_file():
        raise SecurityError(f"{name} is not a regular file (a symlink is refused)")
    try:
        text = path.read_bytes().decode("utf-8")
    except (OSError, UnicodeDecodeError) as exc:
        raise SecurityError(f"cannot read {name}: {exc}") from exc
    return text, parse_pins(name, text)


def _score(value: Any) -> float | None:
    try:
        score = float(value)
    except (TypeError, ValueError):
        return None
    return score if math.isfinite(score) and 0 <= score <= 10 else None


def parse_report(text: str, rc: int, pins: Pins, name: str) -> tuple[int, list[Hit]]:
    """(package count, hits) of one OSV-Scanner JSON report; a rc, package set or shape that disagrees is exit 2."""
    try:
        results = json.loads(text)["results"]
        if len(results) != 1:
            raise SecurityError(f"OSV-Scanner returned {len(results)} results, one expected")
        hits, listed = [], set()
        for item in results[0]["packages"]:
            package = f"{item['package']['name']}=={item['package']['version']}"
            groups = item.get("groups", [])
            if item.get("vulnerabilities") and not groups:
                raise SecurityError(f"OSV-Scanner lists an advisory of {package} without a group")
            for one in groups:
                ids = [str(i) for i in one["ids"]]
                aliases = tuple(dict.fromkeys(a for a in [*ids[1:], *map(str, one.get("aliases", []))] if a != ids[0]))
                hits.append(Hit(ids[0], aliases, package, _score(one.get("max_severity")), name))
            listed.add(_key(str(item["package"]["name"]), str(item["package"]["version"])))
    except (ValueError, KeyError, IndexError, TypeError, AttributeError, RecursionError) as exc:
        raise SecurityError(f"OSV-Scanner report is not usable: {exc!r}") from exc
    if listed != pins:
        diff = ", ".join(f"{n}=={v}" for n, v in sorted(listed ^ pins)[:6])
        raise SecurityError(f"OSV-Scanner listed {len(listed)} package(s), {name} pins {len(pins)}; differing: {diff}")
    if bool(hits) != (rc == 1):
        raise SecurityError(f"OSV-Scanner rc {rc} and the {len(hits)} parsed finding(s) disagree")
    return len(listed), hits


class Scanner(NamedTuple):
    binary: Path
    env: dict[str, str]
    tmp: Path
    timeout: float


def scan_file(top: Path, name: str, scanner: Scanner) -> tuple[int, list[Hit]]:
    """Run the scanner over a private copy of one requirements file and check its exit code and report."""
    text, pins = read_requirements(top, name)
    tmp = scanner.tmp
    work = tmp / "req" / hashlib.sha256(name.encode("utf-8", "surrogateescape")).hexdigest()[:12]
    work.mkdir(parents=True)
    (work / "requirements.txt").write_text(text, encoding="utf-8")
    empty = tmp / "empty.toml"
    empty.write_text("", encoding="utf-8")
    done = run_tool(build_argv(scanner.binary, empty, work / "requirements.txt"), scanner.env, scanner.timeout)
    if done.returncode == EXIT_NO_PACKAGES:
        raise SecurityError(f"OSV-Scanner found no packages in {name}")
    if done.returncode not in (0, 1):
        raise SecurityError(f"OSV-Scanner exited {done.returncode}: {done.stderr.strip()[-300:]}")
    return parse_report(done.stdout, done.returncode, pins, name)


def scan(top: Path, config: Config, today: date) -> tuple[list[str], list[Hit]]:
    """Check the database, list the files once, run the verified binary per file. Returns the lines to print, hits."""
    names = requirement_files(top)
    data, lines = read_database(config.db, today)
    hits: list[Hit] = []
    with config.copy() as binary, tempfile.TemporaryDirectory(prefix="sca-") as scratch:
        tmp = Path(scratch)
        target = tmp / "db" / "osv-scalibr" / "PyPI"
        target.mkdir(parents=True)
        (target / "all.zip").write_bytes(data)  # the bytes that were hashed, in the layout v2.7.0 reads
        scanner = Scanner(binary, child_env(tmp, tmp / "db"), tmp, config.timeout)
        for name in names:
            count, found = scan_file(top, name, scanner)
            lines.append(f"{name}: {count} package(s)")
            hits += found
    return lines, hits


def _fails(hit: Hit) -> bool:
    return hit.score is None or hit.score >= FAIL_SCORE


def _report(
    lines: Sequence[str], hits: Sequence[Hit], applied: triage.Applied, findings: dict[triage.Finding, Hit]
) -> int:
    out = [printable(line) for line in lines]
    failing = [f for f in applied.active if _fails(findings[f])]
    for finding in applied.active:
        hit = findings[finding]
        score = "unrated" if hit.score is None else f"{hit.score:g}"
        out.append(printable(f"{'FAIL' if finding in failing else 'info'} {score} {hit.id} {hit.package} {hit.path}"))
        if finding in failing:
            out.append(triage.stanza(finding).rstrip("\n"))  # JSON-quoted values: no raw control character
    for label, entries in (("stale", applied.stale), ("expired", applied.expired), ("expiring", applied.expiring)):
        out += [printable(f"triage {label}: {e.id} {e.path}") for e in entries]
    out.append(f"sca: {len(hits)} finding(s), {len(failing)} untriaged HIGH/CRITICAL/unrated")
    sys.stdout.write("\n".join(out) + "\n")
    return common.EXIT_FINDING if failing or applied.stale or applied.expired else common.EXIT_OK


def run(root: Path, config: Config | None = None, today: date | None = None) -> int:
    """The exit code of one run; a `SecurityError` is printed and ends in 2."""
    config, today = config or Config(), today or date.today()
    try:
        triage_file = triage.load_triage(config.triage_file, today)
        lines, hits = scan(repo_top(root), config, today)
    except (SecurityError, OSError) as exc:  # a full or unwritable scratch directory is untrusted (2), not a finding
        sys.stderr.write(f"sca: {printable(str(exc))}\n")
        return common.EXIT_ERROR
    findings = {triage.Finding("osv", h.id, h.path, package=h.package, aliases=h.aliases): h for h in hits}
    applied = triage.apply(list(findings), [e for e in triage_file.entries if e.tool == "osv"], today)  # not opengrep's
    lines += [f"triage problem: {problem}" for problem in triage_file.problems]
    code = _report(lines, hits, applied, findings)
    return common.EXIT_FINDING if triage_file.problems else code


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="OSV-Scanner over the tracked requirements files, offline")
    parser.add_argument("--root", type=Path, default=common.REPO, help="top of the git work tree to scan")
    return run(parser.parse_args(argv).root)


if __name__ == "__main__":
    sys.exit(main())
