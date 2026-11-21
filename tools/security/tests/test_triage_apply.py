# SPDX-License-Identifier: Apache-2.0
"""Tests of triage.apply, triage.snippet_hash and triage.stanza: matching, stale, expired and expiring entries."""

import hashlib
import tomllib
from datetime import timedelta

import common
import pytest
import triage
from triage_text import OPENGREP, OSV, SNIPPET, TODAY, entry_text

CODE = ["    if token == expected:", "        return True"]


def entries(text: str) -> tuple[triage.Entry, ...]:
    result = triage.parse_triage(text, TODAY)
    assert result.problems == ()
    return result.entries


def og_finding(
    id: str = OPENGREP["id"],
    path: str = OPENGREP["path"],
    snippet: str = SNIPPET,
) -> triage.Finding:
    return triage.Finding("opengrep", id, path, snippet=snippet)


def osv_finding(
    id: str = OSV["id"],
    path: str = OSV["path"],
    package: str = "pyyaml==5.3.1",
    aliases: tuple[str, ...] = (),
) -> triage.Finding:
    return triage.Finding("osv", id, path, package=package, aliases=aliases)


def at(days: int) -> str:
    return (TODAY + timedelta(days=days)).isoformat()


def test_snippet_hash_is_twelve_hex_of_the_normalised_text() -> None:
    expected = hashlib.sha256(b"if token == expected: return True").hexdigest()[:12]
    assert triage.snippet_hash(CODE) == expected
    assert len(expected) == 12


def test_snippet_hash_ignores_indentation_blank_lines_and_line_breaks() -> None:
    assert triage.snippet_hash(CODE) == triage.snippet_hash(["if token == expected:\treturn   True"])
    assert triage.snippet_hash(CODE) == triage.snippet_hash(["", "if  token == expected:", "", "  return True", ""])


def test_snippet_hash_changes_when_the_code_changes() -> None:
    edited = ["    if token == expected_other:", "        return True"]
    assert triage.snippet_hash(CODE) != triage.snippet_hash(edited)


@pytest.mark.parametrize("lines", [[], [""], ["   ", "\t"]])
def test_snippet_hash_refuses_an_empty_span(lines: list[str]) -> None:
    with pytest.raises(common.SecurityError, match="empty"):
        triage.snippet_hash(lines)


def test_a_matching_entry_suppresses_its_finding() -> None:
    applied = triage.apply([og_finding()], entries(entry_text(OPENGREP)), TODAY)
    assert applied.active == ()
    assert applied.stale == applied.expired == applied.expiring == ()


def test_an_entry_covers_every_finding_with_the_same_key() -> None:
    applied = triage.apply([og_finding(), og_finding()], entries(entry_text(OPENGREP)), TODAY)
    assert applied.active == () and applied.stale == ()


@pytest.mark.parametrize(
    "other",
    [{"id": "wayfinch.other"}, {"path": "elsewhere.py"}, {"snippet": "0" * 12}],
)
def test_a_finding_differing_in_any_key_part_stays_active(other: dict[str, str]) -> None:
    finding = og_finding(**other)
    applied = triage.apply([finding], entries(entry_text(OPENGREP)), TODAY)
    assert applied.active == (finding,)
    assert len(applied.stale) == 1


def test_a_shift_of_lines_keeps_the_match_and_an_edit_of_the_span_does_not() -> None:
    old = triage.snippet_hash(CODE)
    shifted = triage.snippet_hash(CODE)  # the same text found ten lines further down
    edited = triage.snippet_hash([CODE[0].replace("expected", "other"), CODE[1]])
    text = entry_text(OPENGREP, snippet=old)
    assert triage.apply([og_finding(snippet=shifted)], entries(text), TODAY).active == ()
    still_active = triage.apply([og_finding(snippet=edited)], entries(text), TODAY)
    assert still_active.active == (og_finding(snippet=edited),)
    assert len(still_active.stale) == 1


def test_an_entry_matching_nothing_is_stale() -> None:
    applied = triage.apply([], entries(entry_text(OPENGREP)), TODAY)
    (stale,) = applied.stale
    assert stale.id == OPENGREP["id"]
    assert applied.expired == ()


def test_an_expired_entry_reactivates_its_finding() -> None:
    finding = og_finding()
    applied = triage.apply([finding], entries(entry_text(OPENGREP, expires=at(-1))), TODAY)
    assert applied.active == (finding,)
    assert [e.id for e in applied.expired] == [OPENGREP["id"]]
    assert applied.stale == ()


def test_an_entry_that_expires_today_is_expired() -> None:
    applied = triage.apply([og_finding()], entries(entry_text(OPENGREP, expires=at(0))), TODAY)
    assert len(applied.active) == 1 and len(applied.expired) == 1


def test_an_expired_entry_without_a_finding_is_listed_once_as_expired() -> None:
    applied = triage.apply([], entries(entry_text(OPENGREP, expires=at(-5))), TODAY)
    assert len(applied.expired) == 1 and applied.stale == ()


@pytest.mark.parametrize(("days", "warns"), [(1, True), (14, True), (15, False), (200, False)])
def test_an_entry_expiring_within_fourteen_days_warns_but_still_suppresses(days: int, warns: bool) -> None:
    applied = triage.apply([og_finding()], entries(entry_text(OPENGREP, expires=at(days))), TODAY)
    assert applied.active == ()
    assert (len(applied.expiring) == 1) is warns


def test_a_stale_entry_does_not_warn_about_expiry() -> None:
    applied = triage.apply([], entries(entry_text(OPENGREP, expires=at(3))), TODAY)
    assert len(applied.stale) == 1 and applied.expiring == ()


def test_an_osv_entry_matches_by_advisory_id_or_any_alias() -> None:
    text = entry_text(OSV)
    by_id = osv_finding()
    by_alias = osv_finding(id="PYSEC-2020-1", aliases=("CVE-2020-1747", OSV["id"]))
    unrelated = osv_finding(id="PYSEC-2020-2", aliases=("CVE-2020-9999",))
    applied = triage.apply([by_id, by_alias, unrelated], entries(text), TODAY)
    assert applied.active == (unrelated,)


def test_an_osv_entry_needs_the_same_package_and_file() -> None:
    text = entry_text(OSV)
    other_version = osv_finding(package="pyyaml==6.0")
    other_file = osv_finding(path="requirements-other.txt")
    applied = triage.apply([other_version, other_file], entries(text), TODAY)
    assert applied.active == (other_version, other_file)


def test_an_entry_of_one_tool_never_matches_a_finding_of_the_other() -> None:
    text = entry_text(OPENGREP, id="shared-id")
    applied = triage.apply([osv_finding(id="shared-id", path=OPENGREP["path"])], entries(text), TODAY)
    assert len(applied.active) == 1 and len(applied.stale) == 1


def test_apply_keeps_the_order_of_the_findings() -> None:
    findings = [og_finding(snippet=f"{n:012d}") for n in (3, 1, 2)]
    assert triage.apply(findings, (), TODAY).active == tuple(findings)


def test_apply_with_no_entries_and_no_findings_is_clean() -> None:
    applied = triage.apply([], (), TODAY)
    assert applied == triage.Applied((), (), (), ())


def test_apply_takes_today_as_a_parameter_and_has_no_clock() -> None:
    text = entry_text(OPENGREP, expires=at(30))
    now = entries(text)
    assert triage.apply([og_finding()], now, TODAY).active == ()
    assert len(triage.apply([og_finding()], now, TODAY + timedelta(days=31)).active) == 1


def test_stanza_of_an_opengrep_finding_pastes_into_a_valid_entry() -> None:
    text = triage.stanza(og_finding())
    assert text.startswith("[[triage]]\n")
    assert "verdict" not in text and "reason" not in text and "expires" not in text
    completed = (
        text + 'verdict = "false-positive"\nreason = "compares a public key id, not a secret"\nexpires = 2027-01-15\n'
    )
    assert triage.apply([og_finding()], entries(completed), TODAY).active == ()


def test_stanza_of_an_osv_finding_names_the_package_and_not_a_snippet() -> None:
    text = triage.stanza(osv_finding())
    table = tomllib.loads(text)["triage"][0]
    assert table == {"tool": "osv", "id": OSV["id"], "path": OSV["path"], "package": "pyyaml==5.3.1"}


def test_stanza_quotes_awkward_characters() -> None:
    finding = og_finding(path='dir/we"ird\\name.py', id="rule.id")
    table = tomllib.loads(triage.stanza(finding))["triage"][0]
    assert table["path"] == 'dir/we"ird\\name.py'
