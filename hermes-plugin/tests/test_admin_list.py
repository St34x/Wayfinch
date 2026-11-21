# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin list`` (T1.15f; SAT-CA-45): the signer-published registry, the deny overlay and last-seen shown
read-only: the table, no secret in the output, the escaped name. Refusals and configuration are in
``test_admin_list_refusals.py``."""

from __future__ import annotations

import os

import pytest
from admin_list_setup import (
    ARABIC_INDIC,
    FP_A,
    FP_B,
    FP_C,
    FP_D,
    HASH_A,
    HASH_B,
    HEADER,
    ID_A,
    ID_B,
    ID_C,
    ID_D,
    MARKER,
    NOTE,
    Setup,
    entry,
    revoked,
)
from admin_list_text import refusal

from glasses import admin_list, registry_signer_file
from glasses.registry_signer_file import DenyOverlay


@pytest.fixture(autouse=True)
def own_uid_is_the_signer(monkeypatch):
    """The real ``signer_user_uid`` refuses the plugin's own user; the test process plays the signer."""
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: os.geteuid())


@pytest.fixture
def setup(tmp_path) -> Setup:
    return Setup(tmp_path)


def test_a_mixed_registry_prints_one_line_per_device_in_registry_order(setup, capsys):
    setup.publish(
        entry(ID_A, "glasses one", FP_A, lanes=["main", "meeting"]),
        entry(ID_B, "never connected", FP_B, lanes=[]),
        revoked(ID_C, "lost", FP_C),
        entry(ID_D, "overlay only", FP_D, createdAt="2026-09-30T23:59:59Z"),
    )
    setup.state_file(
        "last-seen.json",
        "seen",
        {ID_A: "2026-10-26T09:05:44Z", ID_C: "2026-10-04T18:30:00Z", ID_D: "2026-10-27T00:00:01Z"},
    )
    DenyOverlay(setup.state).deny(ID_D)
    code, text = setup.run()
    assert code == 0
    assert text.splitlines() == [
        HEADER,
        f"{ID_A}  active  2026-10-26 09:05  2026-10-01  main,meeting  glasses one",
        f"{ID_B}  active  never  2026-10-01  -  never connected",
        f"{ID_C}  revoked  2026-10-04 18:30  2026-10-01  main  lost",
        f"{ID_D}  revoked-local  2026-10-27 00:00  2026-09-30  main  overlay only",
        "4 device(s), 1 active and never seen" + NOTE,
    ]
    assert capsys.readouterr() == ("", "")  # nothing on the real stdout or stderr


def test_no_note_when_every_active_device_was_seen_and_a_revoked_never_seen_one_does_not_count(setup):
    setup.publish(entry(ID_A, "seen", FP_A), revoked(ID_B, "gone", FP_B))
    setup.state_file("last-seen.json", "seen", {ID_A: "2026-10-26T09:05:44Z"})
    code, text = setup.run()
    assert code == 0 and text.splitlines()[-1] == "2 device(s), 0 active and never seen"


def test_an_empty_registry_and_a_missing_state_dir_print_the_header_and_the_summary_and_create_nothing(setup):
    setup.publish()
    setup.state.rmdir()
    assert setup.run() == (0, f"{HEADER}\n0 device(s), 0 active and never seen\n")
    assert not setup.state.exists()


def test_list_writes_nothing_and_changes_no_mode(setup):
    path = setup.publish(entry(ID_A, "one", FP_A))
    setup.state_file("last-seen.json", "seen", {ID_A: "2026-10-26T09:05:44Z"})

    def snapshot():
        return {
            p: (p.stat().st_mtime_ns, p.stat().st_mode, p.read_bytes() if p.is_file() else None)
            for p in sorted(setup.root.rglob("*"))
        }

    before = snapshot()
    assert setup.run()[0] == 0
    assert snapshot() == before and path.stat().st_mode & 0o777 == 0o640


# --- SAT-CA-45: no secret reaches the output ------------------------------------------------------------------


def test_no_token_hash_key_or_fingerprint_is_printed_and_nothing_goes_to_stderr(setup, capsys):
    setup.publish(
        entry(ID_A, "one", FP_A, createdAt=f"2026-10-01T08:00:00Z-{MARKER}"),
        revoked(ID_B, "two", FP_B),
    )
    code, text = setup.run()
    assert code == 0
    for secret in ("tokenSha256", HASH_A, HASH_B, FP_A, FP_B, "certFingerprint", MARKER, str(setup.root)):
        assert secret not in text
    assert f"{ID_A}  active  never  2026-10-01  main  one" in text
    assert capsys.readouterr() == ("", "")


def test_a_secret_looking_name_is_the_only_free_text_and_it_is_escaped_not_dropped(setup):
    setup.publish(entry(ID_A, "back\\slash", FP_A))
    code, text = setup.run()
    assert code == 0 and f"{ID_A}  active  never  2026-10-01  main  back\\x5cslash" in text.splitlines()


def test_a_created_at_that_is_not_a_date_prints_a_question_mark(setup):
    setup.publish(entry(ID_A, "one", FP_A, createdAt="\x1b[2J" + MARKER))
    code, text = setup.run()
    assert code == 0 and f"{ID_A}  active  never  ?  main  one" in text.splitlines()
    assert "\x1b" not in text and MARKER not in text


@pytest.mark.parametrize(
    ("name", "shown"),
    [
        ("\x1b[2J", "\\x1b[2J"),
        ("a\nb", "a\\x0ab"),
        ("tab\there", "tab\\x09here"),
        ("c1\x85control", "c1\\x85control"),
        ("zero\u200bwidth", "zero\\u200bwidth"),
        ("line\u2028sep", "line\\u2028sep"),
        ("astral\U0001f600", "astral\U0001f600"),  # printable: kept
        ("unassigned\U000e0080", "unassigned\\U000e0080"),
        ("lone\ud800surrogate", "lone\\ud800surrogate"),
        ("back\\slash", "back\\x5cslash"),
        ("plain name", "plain name"),
    ],
)
def test_escape_name_hides_control_and_unprintable_characters_and_the_backslash(name, shown):
    assert admin_list.escape_name(name) == shown
    assert admin_list.escape_name(name).isprintable() or "\U0001f600" in name


@pytest.mark.parametrize("name", ["\x1b[2J" + MARKER, "line\nbreak " + MARKER, f"{MARKER}\r", f"{MARKER}\u202e"])
def test_a_file_with_such_a_name_is_refused_outright_and_no_device_line_is_printed(setup, name):
    setup.publish(entry(ID_A, "fine", FP_A), entry(ID_B, name, FP_B))
    code, text = setup.run()
    assert (code, text) == (1, refusal("devices.json", "RegistryCorruptError"))


def test_a_created_at_in_non_ascii_digits_prints_a_question_mark(setup):
    setup.publish(entry(ID_A, "one", FP_A, createdAt=ARABIC_INDIC + "T08:00:00Z"))
    code, text = setup.run()
    assert code == 0 and f"{ID_A}  active  never  ?  main  one" in text.splitlines()
    assert ARABIC_INDIC not in text
