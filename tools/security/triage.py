# SPDX-License-Identifier: Apache-2.0
"""The triage file (tools/security/triage.toml): parse, validate and match findings against it. Pure functions, no
clock (`today` is a parameter). Structural errors (TOML, unknown or mistyped keys, duplicates) raise `SecurityError`
(exit 2); policy problems (reason length, missing or too-far expiry) are returned as text (exit 1)."""

import hashlib
import json
import re
import tomllib
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
from datetime import date, timedelta
from pathlib import Path
from typing import Any, NamedTuple

from common import (
    ACCEPTED_MAX_DAYS,
    EXPIRY_WARN_DAYS,
    FALSE_POSITIVE_MAX_DAYS,
    REASON_MAX,
    REASON_MIN,
    SecurityError,
)

TOOLS = ("opengrep", "osv")
VERDICTS = ("false-positive", "accepted")
_KEYS = {"tool", "id", "path", "snippet", "package", "verdict", "reason", "expires"}
_SNIPPET = re.compile(r"[0-9a-f]{12}", re.ASCII)
_PACKAGE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]*==[A-Za-z0-9][A-Za-z0-9._!+-]*", re.ASCII)


@dataclass(frozen=True)
class Finding:
    """A scanner finding. opengrep: `snippet` (see snippet_hash); osv: `package` as name==version and `aliases`."""

    tool: str
    id: str
    path: str
    snippet: str = ""
    package: str = ""
    aliases: tuple[str, ...] = ()


@dataclass(frozen=True)
class Entry:
    tool: str
    id: str
    path: str
    snippet: str
    package: str
    verdict: str
    reason: str
    expires: date


class TriageFile(NamedTuple):
    entries: tuple[Entry, ...]
    problems: tuple[str, ...]


class Applied(NamedTuple):
    active: tuple[Finding, ...]
    stale: tuple[Entry, ...]
    expired: tuple[Entry, ...]
    expiring: tuple[Entry, ...]


def snippet_hash(lines: Iterable[str]) -> str:
    """First 12 hex of the SHA-256 of the whitespace-normalised text of the matched lines."""
    text = " ".join(" ".join(lines).split())
    if not text:
        raise SecurityError("snippet is empty: the matched lines could not be read")
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:12]


def _text(number: int, table: Mapping[str, Any], key: str) -> str:
    value = table.get(key)
    if not isinstance(value, str) or not value:
        raise SecurityError(f"entry {number}: key {key} is missing or not a non-empty string")
    return value


def _optional_text(number: int, table: Mapping[str, Any], key: str) -> str:
    value = table.get(key, "")
    if not isinstance(value, str):
        raise SecurityError(f"entry {number}: key {key} must be a string")
    return value


def _check_target(number: int, tool: str, snippet: str, package: str) -> None:
    if tool == "opengrep":
        if package:
            raise SecurityError(f"entry {number}: an opengrep entry takes a snippet, not a package")
        if not _SNIPPET.fullmatch(snippet):
            raise SecurityError(f"entry {number}: snippet must be 12 lowercase hex digits (opengrep entries need one)")
    else:
        if snippet:
            raise SecurityError(f"entry {number}: an osv entry takes a package, not a snippet")
        if not _PACKAGE.fullmatch(package):
            raise SecurityError(f"entry {number}: package must be name==version (osv entries need one)")


def _check_path(number: int, path: str) -> None:
    if path.startswith("/") or "\\" in path or ".." in path.split("/"):
        raise SecurityError(f"entry {number}: path must be repo-relative with forward slashes and no '..'")


def _structure(number: int, table: Mapping[str, Any]) -> dict[str, str]:
    unknown = sorted(set(table) - _KEYS)
    if unknown:
        raise SecurityError(f"entry {number}: unknown key {', '.join(unknown)}")
    fields = {key: _text(number, table, key) for key in ("tool", "id", "path", "verdict")}
    if fields["tool"] not in TOOLS:
        raise SecurityError(f"entry {number}: unknown tool {fields['tool']!r}, expected one of {', '.join(TOOLS)}")
    if fields["verdict"] not in VERDICTS:
        raise SecurityError(f"entry {number}: verdict must be one of {', '.join(VERDICTS)}")
    _check_path(number, fields["path"])
    fields["snippet"] = _optional_text(number, table, "snippet")
    fields["package"] = _optional_text(number, table, "package")
    _check_target(number, fields["tool"], fields["snippet"], fields["package"])
    return fields


def _policy(number: int, table: Mapping[str, Any], fields: Mapping[str, str], today: date) -> list[str]:
    """Problems of the reason and the expiry (the entry then does not count); mistyped values raise."""
    label = f"entry {number} ({fields['tool']} {fields['id']})"
    problems: list[str] = []
    reason = table.get("reason")
    if reason is None:
        problems.append(f"{label}: reason is missing")
    elif not isinstance(reason, str):
        raise SecurityError(f"entry {number}: key reason must be a string")
    elif not REASON_MIN <= len(reason.strip()) <= REASON_MAX:
        problems.append(f"{label}: reason is {len(reason.strip())} characters, need {REASON_MIN} to {REASON_MAX}")
    expires = table.get("expires")
    if expires is None:
        problems.append(f"{label}: expires is missing")
    elif type(expires) is not date:
        raise SecurityError(f"entry {number}: expires must be a TOML date such as 2027-01-15, not a string or datetime")
    else:
        limit = ACCEPTED_MAX_DAYS if fields["verdict"] == "accepted" else FALSE_POSITIVE_MAX_DAYS
        if expires > today + timedelta(days=limit):
            problems.append(
                f"{label}: expires {expires} is more than {limit} days away (limit for {fields['verdict']})"
            )
    return problems


def _load_tables(text: str) -> list[Mapping[str, Any]]:
    try:
        data = tomllib.loads(text)
    except tomllib.TOMLDecodeError as exc:
        raise SecurityError(f"triage file is not valid TOML: {exc}") from exc
    unknown = sorted(set(data) - {"triage"})
    if unknown:
        raise SecurityError(f"triage file: unknown key {', '.join(unknown)} (only [[triage]] tables are allowed)")
    tables = data.get("triage", [])
    if not isinstance(tables, list) or not all(isinstance(table, dict) for table in tables):
        raise SecurityError("triage file: triage must be an array of tables ([[triage]])")
    return tables


def parse_triage(text: str, today: date) -> TriageFile:
    """Entries that count and the policy problems of those that do not. An empty text is valid."""
    entries: list[Entry] = []
    problems: list[str] = []
    seen: set[tuple[str, str, str, str]] = set()
    for number, table in enumerate(_load_tables(text), 1):
        fields = _structure(number, table)
        key = (fields["tool"], fields["id"], fields["path"], fields["snippet"] or fields["package"])
        if key in seen:
            raise SecurityError(f"entry {number}: duplicate of an earlier entry for {' '.join(key)}")
        seen.add(key)
        found = _policy(number, table, fields, today)
        problems.extend(found)
        if not found:
            entries.append(Entry(**fields, reason=table["reason"].strip(), expires=table["expires"]))
    return TriageFile(tuple(entries), tuple(problems))


def load_triage(path: Path, today: date) -> TriageFile:
    """parse_triage of a file; a missing or unreadable file is an error."""
    try:
        text = path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError) as exc:
        raise SecurityError(f"cannot read triage file {path}: {exc}") from exc
    return parse_triage(text, today)


def _matches(entry: Entry, finding: Finding) -> bool:
    if entry.tool != finding.tool or entry.path != finding.path:
        return False
    if entry.tool == "opengrep":
        return entry.id == finding.id and entry.snippet == finding.snippet
    return entry.package == finding.package and entry.id in (finding.id, *finding.aliases)


def apply(findings: Sequence[Finding], entries: Sequence[Entry], today: date) -> Applied:
    """Findings left after the triage, entries that match nothing (stale), entries past their expiry (their findings
    stay active) and entries that expire within EXPIRY_WARN_DAYS (they still suppress)."""
    suppressed: set[int] = set()
    stale: list[Entry] = []
    expired: list[Entry] = []
    expiring: list[Entry] = []
    for entry in entries:
        if entry.expires <= today:
            expired.append(entry)
            continue
        hits = {index for index, finding in enumerate(findings) if _matches(entry, finding)}
        if not hits:
            stale.append(entry)
            continue
        suppressed |= hits
        if (entry.expires - today).days <= EXPIRY_WARN_DAYS:
            expiring.append(entry)
    active = tuple(finding for index, finding in enumerate(findings) if index not in suppressed)
    return Applied(active, tuple(stale), tuple(expired), tuple(expiring))


def _quote(value: str) -> str:
    return json.dumps(value, ensure_ascii=False).replace("\x7f", "\\u007f")


def stanza(finding: Finding) -> str:
    """A paste-ready `[[triage]]` entry for a finding, without verdict, reason and expires."""
    lines = [
        "[[triage]]",
        f"tool = {_quote(finding.tool)}",
        f"id = {_quote(finding.id)}",
        f"path = {_quote(finding.path)}",
    ]
    if finding.tool == "opengrep":
        lines.append(f"snippet = {_quote(finding.snippet)}")
    else:
        lines.append(f"package = {_quote(finding.package)}")
    return "\n".join(lines) + "\n"
