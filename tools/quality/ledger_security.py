# SPDX-License-Identifier: Apache-2.0
"""The security-scanner section of docs/dependencies.md against tools/security/pins.txt, for check_ledger.py (T1.208e).

What must agree, both ways: `## Security scanners` has one row per pinned tool at the pinned version (all platforms of
a tool carry one version), and a digest table with one row per pin (tool, platform, asset, SHA-256) equal to the line
of pins.txt. The gate runs only when the tree has tools/security/pins.txt; then the section is mandatory (exit 2 when it
is missing). Limit: a tree that deletes pins.txt silently drops this check (the real-tree test in
tools/quality/tests/test_check_ledger_tree.py fails then, and so does `make security-fetch`).
"""

import re
from pathlib import Path
from typing import NamedTuple

from ledger_tables import LEDGER, CannotCheckError, Table, read, table, tables

PINS = "tools/security/pins.txt"
SECTION = "Security scanners"
SHA = re.compile(r"[0-9a-f]{64}")


class Finding(NamedTuple):
    file: str
    line: int
    what: str


class Pin(NamedTuple):
    line: int
    tool: str
    version: str
    platform: str
    asset: str
    sha: str


def parse_pins(text: str) -> list[Pin]:
    """The pins of pins.txt in file order; a line that is not `tool version platform asset sha256` cannot be checked."""
    pins: list[Pin] = []
    for number, line in enumerate(text.split("\n"), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        fields = line.split()
        if len(fields) != 5 or not SHA.fullmatch(fields[4]):
            raise CannotCheckError(f"{PINS}:{number}: expected `tool version platform asset sha256`")
        pin = Pin(number, *fields)
        if any((p.tool, p.platform) == (pin.tool, pin.platform) for p in pins):
            raise CannotCheckError(f"{PINS}:{number}: {pin.tool} {pin.platform} is pinned twice")
        pins.append(pin)
    if not pins:
        raise CannotCheckError(f"{PINS}: no pin")
    return pins


def _versions(pins: list[Pin], first: dict[str, Pin], rows: Table) -> list[Finding]:
    found = [
        Finding(
            PINS,
            p.line,
            f"{p.tool}: version {p.version} differs from {first[p.tool].version} on line {first[p.tool].line}",
        )
        for p in pins
        if p.version != first[p.tool].version
    ]
    listed: dict[str, int] = {}
    for number, cells in rows.rows:
        name, version = rows.cell(cells, "Name"), rows.cell(cells, "Version")
        if name in listed:
            found.append(Finding(LEDGER, number, f"{name}: duplicate row (first at line {listed[name]})"))
        elif name not in first:
            found.append(Finding(LEDGER, number, f"{name}: row without a pin in {PINS}"))
        elif version != first[name].version:
            found.append(
                Finding(
                    LEDGER,
                    number,
                    f"{name}: version {version} in the ledger, {first[name].version} in {PINS}:{first[name].line}",
                )
            )
        listed.setdefault(name, number)
    return found + [
        Finding(PINS, p.line, f"{t}: no row in {LEDGER} (## {SECTION})") for t, p in first.items() if t not in listed
    ]


def _digests(pins: list[Pin], rows: Table) -> list[Finding]:
    by_key = {(p.tool, p.platform): p for p in pins}
    found: list[Finding] = []
    seen: set[tuple[str, str]] = set()
    for number, cells in rows.rows:
        key = (rows.cell(cells, "Tool"), rows.cell(cells, "Platform"))
        asset, sha, name = rows.cell(cells, "Asset"), rows.cell(cells, "SHA-256"), " ".join(key)
        pin = by_key.get(key)
        if key in seen:
            found.append(Finding(LEDGER, number, f"{name}: duplicate digest row"))
        elif pin is None:
            found.append(Finding(LEDGER, number, f"{name}: platform not pinned in {PINS}"))
        else:
            if asset != pin.asset:
                found.append(
                    Finding(LEDGER, number, f"{name}: asset {asset} in the ledger, {pin.asset} in {PINS}:{pin.line}")
                )
            if sha != pin.sha:
                found.append(Finding(LEDGER, number, f"{name}: digest differs from {PINS}:{pin.line}"))
        seen.add(key)
    return found + [
        Finding(PINS, p.line, f"{p.tool} {p.platform}: digest missing from {LEDGER}")
        for p in pins
        if (p.tool, p.platform) not in seen
    ]


def check(root: Path, text: str) -> tuple[list[Finding], str] | None:
    """Findings and the OK summary for the ledger `text`, or None when the tree has no tools/security/pins.txt."""
    if not (root / PINS).is_file():
        return None
    pins = parse_pins(read(root, PINS))
    all_tables = tables(text)
    rows = table(all_tables, SECTION, ("Version", "Name"))
    digests = table(all_tables, SECTION, ("Platform", "Tool", "Asset", "SHA-256"))
    first: dict[str, Pin] = {}  # the first pin of each tool, in file order
    for pin in pins:
        first.setdefault(pin.tool, pin)
    tools = ", ".join(f"{tool} {pin.version}" for tool, pin in first.items())
    return _versions(pins, first, rows) + _digests(pins, digests), f"scanners {tools} + {len(pins)} digests"
