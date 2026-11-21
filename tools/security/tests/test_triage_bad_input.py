# SPDX-License-Identifier: Apache-2.0
"""Bad input to the triage file beyond the design list: wrong value types, odd table shapes, duplicate TOML keys,
hostile strings. Structural errors raise SecurityError (exit 2); policy problems come back as text (exit 1)."""

import tomllib
from datetime import timedelta
from pathlib import Path

import common
import pytest
import triage
from triage_text import OPENGREP, OSV, TODAY, entry_text

REAL_FILE = Path(__file__).resolve().parents[1] / "triage.toml"


def toml(**values: str) -> str:
    """One `[[triage]]` table with every value written verbatim (so 12, true and [1] stay non-strings)."""
    base = {
        "tool": '"opengrep"',
        "id": '"wayfinch.rule"',
        "path": '"a/b.py"',
        "snippet": '"9f2c41a7b0de"',
        "verdict": '"false-positive"',
        "reason": '"compares a public key id, not a secret"',
        "expires": "2027-01-15",
    }
    merged = {key: value for key, value in {**base, **values}.items() if value != "-"}
    return "[[triage]]\n" + "".join(f"{key} = {value}\n" for key, value in merged.items())


def parse(text: str) -> triage.TriageFile:
    return triage.parse_triage(text, TODAY)


@pytest.mark.parametrize("key", ["tool", "id", "path", "verdict", "snippet"])
@pytest.mark.parametrize("value", ["12", "true", "[1]", "1.5", "2027-01-15"])
def test_a_non_string_value_in_a_text_field_is_an_error(key: str, value: str) -> None:
    with pytest.raises(common.SecurityError, match=key):
        parse(toml(**{key: value}))


@pytest.mark.parametrize("value", ["12", "true", "[1]", "1.5", "2027-01-15"])
def test_a_non_string_package_on_an_osv_entry_is_an_error(value: str) -> None:
    text = toml(tool='"osv"', snippet="-", package=value)
    with pytest.raises(common.SecurityError, match="package"):
        parse(text)


@pytest.mark.parametrize("value", ["12", "true", "1.5", "10:00:00", "2027-01-15T10:00:00Z", '"2027-01-15"'])
def test_an_expiry_that_is_not_a_plain_date_is_an_error(value: str) -> None:
    with pytest.raises(common.SecurityError, match="expires"):
        parse(toml(expires=value))


@pytest.mark.parametrize("value", ["12", "true", "[1]", "{ a = 1 }"])
def test_a_reason_of_another_type_is_an_error_not_a_crash(value: str) -> None:
    with pytest.raises(common.SecurityError, match="reason"):
        parse(toml(reason=value))


def test_a_triage_table_that_is_one_table_not_an_array_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="array of tables"):
        parse('[triage]\ntool = "opengrep"\n')


def test_a_triage_array_of_plain_values_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="array of tables"):
        parse("triage = [1, 2]\n")


def test_an_inline_array_of_tables_is_read_like_the_header_form() -> None:
    inline = (
        'triage = [{ tool = "opengrep", id = "wayfinch.rule", path = "a/b.py", snippet = "9f2c41a7b0de", '
        'verdict = "accepted", reason = "tracked in the roadmap, fix due", expires = 2026-12-01 }]\n'
    )
    assert len(parse(inline).entries) == 1


def test_a_key_given_twice_in_one_entry_is_a_toml_error() -> None:
    with pytest.raises(common.SecurityError, match="not valid TOML"):
        parse(toml() + 'id = "wayfinch.other"\n')


def test_a_nested_subtable_in_an_entry_is_an_unknown_key() -> None:
    with pytest.raises(common.SecurityError, match="unknown key"):
        parse(toml() + "[triage.extra]\nx = 1\n")


@pytest.mark.parametrize("key", ["Tool", "ID", "expire", "verdicts", "reason ", "note", "owner", "severity"])
def test_a_near_miss_key_name_is_an_unknown_key(key: str) -> None:
    text = toml() + f'"{key}" = "x"\n'
    with pytest.raises(common.SecurityError, match="unknown key"):
        parse(text)


@pytest.mark.parametrize("tool", ["OpenGrep", "opengrep ", "osv-scanner", "semgrep", "gitleaks", ""])
def test_a_tool_other_than_opengrep_or_osv_is_an_error(tool: str) -> None:
    with pytest.raises(common.SecurityError, match="tool"):
        parse(entry_text(OPENGREP, tool=tool))


@pytest.mark.parametrize("verdict", ["Accepted", "fixed", "wontfix", "false_positive", "", "accepted "])
def test_a_verdict_other_than_the_two_is_an_error(verdict: str) -> None:
    with pytest.raises(common.SecurityError, match="verdict"):
        parse(entry_text(OPENGREP, verdict=verdict))


@pytest.mark.parametrize("path", ["C:\\a.py", "a/../b.py", "..", "/a.py"])
def test_a_path_that_escapes_or_is_absolute_is_an_error(path: str) -> None:
    with pytest.raises(common.SecurityError, match="path"):
        parse(entry_text(OPENGREP, path=path))


@pytest.mark.parametrize("path", ["./a/b.py", "a/./b.py", "a//b.py", "a/b.py/", "~/a/b.py", "A/B.py"])
def test_a_path_not_in_normal_form_parses_but_can_never_suppress_a_finding(path: str) -> None:
    """The runner reports repo-relative normal paths, so such an entry is stale (exit 1) and the finding stays."""
    result = parse(entry_text(OPENGREP, path=path))
    finding = triage.Finding("opengrep", OPENGREP["id"], "a/b.py", snippet=OPENGREP["snippet"])
    applied = triage.apply([finding], result.entries, TODAY)
    assert applied.active == (finding,) and len(applied.stale) == 1


def test_a_snippet_of_thirteen_digits_or_with_whitespace_is_an_error() -> None:
    for snippet in ("9f2c41a7b0dea", " 9f2c41a7b0d", "9f2c41a7b0d ", ""):
        with pytest.raises(common.SecurityError, match="snippet"):
            parse(entry_text(OPENGREP, snippet=snippet))


@pytest.mark.parametrize(
    "package", ["pyyaml==", "pyyaml>=5.3", "pyyaml==5.3 ", "pyyaml == 5.3", "==5.3", "py yaml==5.3", ""]
)
def test_an_osv_package_that_is_not_name_equals_version_is_an_error(package: str) -> None:
    with pytest.raises(common.SecurityError, match="package"):
        parse(entry_text(OSV, package=package))


def test_a_package_version_with_a_local_or_epoch_part_is_accepted() -> None:
    assert len(parse(entry_text(OSV, package="torch==2.1.0+cpu")).entries) == 1
    assert len(parse(entry_text(OSV, package="pkg==1!2.0")).entries) == 1


def test_a_duplicate_key_is_found_although_the_first_has_a_policy_problem() -> None:
    text = entry_text(OPENGREP, reason="short") + entry_text(OPENGREP)
    with pytest.raises(common.SecurityError, match="duplicate"):
        parse(text)


def test_the_same_osv_advisory_for_two_packages_is_not_a_duplicate() -> None:
    other = entry_text(OSV, package="urllib3==1.25.0")
    assert len(parse(entry_text(OSV) + other).entries) == 2


def test_the_same_osv_advisory_at_two_files_is_not_a_duplicate() -> None:
    other = entry_text(OSV, path="requirements.txt")
    assert len(parse(entry_text(OSV) + other).entries) == 2


def test_an_alias_and_the_advisory_id_are_two_entries_not_a_duplicate() -> None:
    """Documents the current key: (tool, id, path, package); two ids for one finding both stay valid."""
    other = entry_text(OSV, id="CVE-2020-14343")
    assert len(parse(entry_text(OSV) + other).entries) == 2


def test_a_reason_made_of_blanks_between_words_counts_its_characters_once() -> None:
    result = parse(entry_text(OPENGREP, reason="a" + " " * 30 + "b"))
    assert len(result.entries) == 1


def test_a_reason_of_twenty_blanks_is_a_problem() -> None:
    result = parse(entry_text(OPENGREP, reason=" " * 25))
    assert result.entries == () and "reason" in result.problems[0]


def test_a_reason_with_a_line_break_inside_is_measured_not_rejected() -> None:
    result = parse(toml(reason='"first line of the reason\\nsecond line of it"'))
    assert result.problems == () and "\n" in result.entries[0].reason


def test_an_accepted_entry_expiring_today_parses_and_apply_reactivates_the_finding() -> None:
    result = parse(entry_text(OSV, expires=TODAY.isoformat()))
    finding = triage.Finding("osv", "GHSA-aaaa-bbbb-cccc", "requirements-dev.txt", package="pyyaml==5.3.1")
    applied = triage.apply([finding], result.entries, TODAY)
    assert applied.active == (finding,) and len(applied.expired) == 1


def test_an_expiry_on_the_horizon_day_passes_and_one_day_later_is_a_problem_for_both_verdicts() -> None:
    for base, limit in ((OSV, 90), (OPENGREP, 365)):
        assert parse(entry_text(base, expires=(TODAY + timedelta(days=limit)).isoformat())).problems == ()
        assert parse(entry_text(base, expires=(TODAY + timedelta(days=limit + 1)).isoformat())).problems != ()


def test_the_year_9999_is_too_far_not_a_crash() -> None:
    result = parse(entry_text(OPENGREP, expires="9999-12-31"))
    assert result.entries == () and "365" in result.problems[0]


def test_year_one_is_expired_not_a_crash() -> None:
    result = parse(entry_text(OPENGREP, expires="0001-01-01"))
    assert result.problems == () and len(result.entries) == 1


def test_the_committed_file_loads_without_a_structural_error() -> None:
    triage.load_triage(REAL_FILE, TODAY)


def test_a_file_of_blank_lines_is_empty() -> None:
    assert parse("\n\n   \n").entries == ()


def test_a_byte_order_mark_before_a_broken_table_is_a_toml_error() -> None:
    with pytest.raises(common.SecurityError, match="not valid TOML"):
        parse("\ufeff[[triage]\n")


def test_a_very_large_file_of_comments_is_valid() -> None:
    assert parse("# comment\n" * 20000) == triage.TriageFile((), ())


def test_a_stanza_from_a_hostile_finding_parses_back_as_data() -> None:
    finding = triage.Finding("opengrep", 'wayfinch.x"\n[[triage]]', "a/b\\c.py", snippet="9f2c41a7b0de")
    table = tomllib.loads(triage.stanza(finding))["triage"]
    assert len(table) == 1 and table[0]["id"] == finding.id and table[0]["path"] == finding.path
