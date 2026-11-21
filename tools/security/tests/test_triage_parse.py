# SPDX-License-Identifier: Apache-2.0
"""Tests of triage.parse_triage and triage.load_triage: structure errors raise, policy problems are reported."""

import tomllib
from datetime import date, timedelta
from pathlib import Path

import common
import pytest
import triage
from triage_text import OPENGREP, OSV, REASON, SNIPPET, TODAY, entry_text

REAL_FILE = Path(__file__).resolve().parents[1] / "triage.toml"


def parse(text: str) -> triage.TriageFile:
    return triage.parse_triage(text, TODAY)


def test_a_valid_opengrep_and_a_valid_osv_entry_parse() -> None:
    result = parse(entry_text(OPENGREP) + "\n" + entry_text(OSV))
    assert result.problems == ()
    first, second = result.entries
    assert (first.tool, first.id, first.snippet, first.package) == ("opengrep", OPENGREP["id"], SNIPPET, "")
    assert (second.tool, second.package, second.snippet) == ("osv", "pyyaml==5.3.1", "")
    assert first.verdict == "false-positive" and first.reason == REASON
    assert first.expires == date(2027, 1, 15)


def test_an_empty_file_is_valid() -> None:
    assert parse("") == triage.TriageFile((), ())
    assert parse("# SPDX-License-Identifier: Apache-2.0\n# only a header\n") == triage.TriageFile((), ())


def test_a_missing_file_is_an_error(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="triage"):
        triage.load_triage(tmp_path / "absent.toml", TODAY)


def test_a_directory_instead_of_the_file_is_an_error(tmp_path: Path) -> None:
    with pytest.raises(common.SecurityError, match="triage"):
        triage.load_triage(tmp_path, TODAY)


def test_load_reads_a_file_and_an_empty_file(tmp_path: Path) -> None:
    path = tmp_path / "triage.toml"
    path.write_text(entry_text(OPENGREP), encoding="utf-8")
    assert len(triage.load_triage(path, TODAY).entries) == 1
    path.write_text("", encoding="utf-8")
    assert triage.load_triage(path, TODAY).entries == ()


def test_a_file_that_is_not_utf8_is_an_error(tmp_path: Path) -> None:
    path = tmp_path / "triage.toml"
    path.write_bytes(b"\xff\xfe[[triage]]")
    with pytest.raises(common.SecurityError, match="triage"):
        triage.load_triage(path, TODAY)


def test_the_committed_file_is_valid_toml_with_only_the_triage_table() -> None:
    text = REAL_FILE.read_text(encoding="utf-8")
    assert text.startswith("# SPDX-License-Identifier: Apache-2.0")
    assert set(tomllib.loads(text)) <= {"triage"}


def test_toml_syntax_errors_are_errors() -> None:
    with pytest.raises(common.SecurityError, match="not valid TOML"):
        parse("[[triage]\ntool = ")


def test_an_unknown_key_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="unknown key"):
        parse(entry_text(OPENGREP, severity="high"))


def test_an_unknown_top_level_key_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="unknown key"):
        parse("ignore = 1\n" + entry_text(OPENGREP))


def test_a_triage_key_that_is_not_an_array_of_tables_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="array of tables"):
        parse('triage = "x"\n')


def test_a_duplicate_key_is_an_error() -> None:
    twice = entry_text(OPENGREP) + entry_text(OPENGREP, reason="a different but long enough reason")
    with pytest.raises(common.SecurityError, match="duplicate"):
        parse(twice)


def test_the_same_rule_at_another_snippet_is_not_a_duplicate() -> None:
    assert len(parse(entry_text(OPENGREP) + entry_text(OPENGREP, snippet="0" * 12)).entries) == 2


def test_fixed_is_not_a_verdict() -> None:
    with pytest.raises(common.SecurityError, match="verdict"):
        parse(entry_text(OPENGREP, verdict="fixed"))


@pytest.mark.parametrize("missing", ["tool", "id", "path", "verdict"])
def test_a_missing_structural_key_is_an_error(missing: str) -> None:
    with pytest.raises(common.SecurityError, match=missing):
        parse(entry_text(OPENGREP, **{missing: None}))


def test_an_unknown_tool_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="tool"):
        parse(entry_text(OPENGREP, tool="gitleaks"))


@pytest.mark.parametrize(
    "changes",
    [{"snippet": None}, {"package": "pyyaml==5.3.1"}, {"snippet": "nothex000000"}, {"snippet": "9F2C41A7B0DE"}],
)
def test_an_opengrep_entry_needs_a_snippet_and_no_package(changes: dict[str, str | None]) -> None:
    with pytest.raises(common.SecurityError, match="snippet|package"):
        parse(entry_text(OPENGREP, **changes))


@pytest.mark.parametrize(
    "changes", [{"package": None}, {"snippet": SNIPPET}, {"package": "pyyaml"}, {"package": "==1"}]
)
def test_an_osv_entry_needs_a_pinned_package_and_no_snippet(changes: dict[str, str | None]) -> None:
    with pytest.raises(common.SecurityError, match="snippet|package"):
        parse(entry_text(OSV, **changes))


@pytest.mark.parametrize("path", ["/etc/passwd", "../outside.py", "a/../../b.py", "a\\b.py", ""])
def test_a_path_that_is_not_repo_relative_is_an_error(path: str) -> None:
    with pytest.raises(common.SecurityError, match="path"):
        parse(entry_text(OPENGREP, path=path))


def test_an_expires_written_as_a_string_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="expires"):
        parse(entry_text(OPENGREP, expires='"2027-01-15"'))


def test_an_expires_with_a_time_of_day_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="expires"):
        parse(entry_text(OPENGREP, expires="2027-01-15T10:00:00"))


def test_a_bad_calendar_date_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="not valid TOML"):
        parse(entry_text(OPENGREP, expires="2027-02-30"))


def test_a_reason_that_is_not_a_string_is_an_error() -> None:
    with pytest.raises(common.SecurityError, match="reason"):
        parse(entry_text(OPENGREP).replace(f'reason = "{REASON}"', "reason = 12"))


def test_a_missing_reason_is_a_problem_and_the_entry_does_not_count() -> None:
    result = parse(entry_text(OPENGREP, reason=None))
    assert result.entries == ()
    assert len(result.problems) == 1 and "reason" in result.problems[0]


@pytest.mark.parametrize("reason", ["too short", "x" * 19, ""])
def test_a_short_reason_is_a_problem(reason: str) -> None:
    result = parse(entry_text(OPENGREP, reason=reason))
    assert result.entries == ()
    assert "reason" in result.problems[0] and "20" in result.problems[0]


def test_a_reason_of_exactly_twenty_and_four_hundred_characters_is_valid() -> None:
    assert parse(entry_text(OPENGREP, reason="x" * 20)).problems == ()
    assert parse(entry_text(OPENGREP, reason="y" * 400)).problems == ()


def test_a_reason_of_401_characters_is_a_problem() -> None:
    result = parse(entry_text(OPENGREP, reason="y" * 401))
    assert result.entries == () and "400" in result.problems[0]


def test_a_reason_padded_with_blanks_does_not_count_its_padding() -> None:
    result = parse(entry_text(OPENGREP, reason=" " * 30 + "short"))
    assert result.entries == () and "reason" in result.problems[0]


def test_a_missing_expiry_is_a_problem() -> None:
    result = parse(entry_text(OPENGREP, expires=None))
    assert result.entries == () and "expires" in result.problems[0]


def test_an_expiry_400_days_out_is_a_problem() -> None:
    result = parse(entry_text(OPENGREP, expires=(TODAY + timedelta(days=400)).isoformat()))
    assert result.entries == () and "365" in result.problems[0]


@pytest.mark.parametrize(
    ("base", "days", "ok"),
    [(OSV, 90, True), (OSV, 91, False), (OPENGREP, 365, True), (OPENGREP, 366, False)],
)
def test_the_expiry_horizon_depends_on_the_verdict(base: dict[str, str], days: int, ok: bool) -> None:
    result = parse(entry_text(base, expires=(TODAY + timedelta(days=days)).isoformat()))
    assert (len(result.entries), len(result.problems)) == ((1, 0) if ok else (0, 1))


def test_accepted_gets_the_shorter_horizon_for_opengrep_too() -> None:
    result = parse(entry_text(OPENGREP, verdict="accepted", expires=(TODAY + timedelta(days=100)).isoformat()))
    assert result.entries == () and "90" in result.problems[0]


@pytest.mark.parametrize("days", [0, -1, -400])
def test_an_expiry_that_is_not_after_today_still_parses_so_apply_can_reactivate_the_finding(days: int) -> None:
    result = parse(entry_text(OPENGREP, expires=(TODAY + timedelta(days=days)).isoformat()))
    assert result.problems == () and len(result.entries) == 1


def test_a_problem_names_the_entry_it_belongs_to() -> None:
    text = entry_text(OSV) + entry_text(OPENGREP, reason="short")
    result = parse(text)
    assert len(result.entries) == 1
    assert "entry 2" in result.problems[0] and OPENGREP["id"] in result.problems[0]


def test_every_problem_is_reported_not_only_the_first() -> None:
    text = entry_text(OPENGREP, reason="short") + entry_text(OSV, expires=None)
    assert len(parse(text).problems) == 2
