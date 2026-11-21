# SPDX-License-Identifier: Apache-2.0
"""Builders for triage.toml text used by the triage tests (each test writes its own file, never the real one)."""

from datetime import date

TODAY = date(2026, 10, 29)
SNIPPET = "9f2c41a7b0de"
REASON = "compares a public key id, not a secret"

OPENGREP = {
    "tool": "opengrep",
    "id": "wayfinch.secret-compare",
    "path": "hermes-plugin/glasses/example.py",
    "snippet": SNIPPET,
    "verdict": "false-positive",
    "reason": REASON,
    "expires": "2027-01-15",
}
OSV = {
    "tool": "osv",
    "id": "GHSA-aaaa-bbbb-cccc",
    "path": "requirements-dev.txt",
    "package": "pyyaml==5.3.1",
    "verdict": "accepted",
    "reason": "vulnerable function is never called by our tools",
    "expires": "2026-12-31",
}


def entry_text(base: dict[str, str], **changes: str | None) -> str:
    """One `[[triage]]` table: `base` with `changes` applied; a None value removes the key. Strings are quoted,
    except `expires`, which is written as a TOML date unless the value starts with a quote."""
    fields = {key: value for key, value in {**base, **changes}.items() if value is not None}
    lines = ["[[triage]]"]
    for key, value in fields.items():
        bare = key == "expires" and not value.startswith('"')
        lines.append(f"{key} = {value if bare else _quote(value)}")
    return "\n".join(lines) + "\n"


def _quote(value: str) -> str:
    if value.startswith('"'):
        return value
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'
