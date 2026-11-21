# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin list`` output: states, the footer counts, the column shape, long and non-ASCII names, and
the proof that no secret-looking value reaches either stream."""

from __future__ import annotations

import json
import os

import pytest
from admin_list_home import HASH, NOTE, SECRETS, Home, dev_id, entry, real
from admin_list_text import refusal

from glasses import registry_signer_file
from glasses.registry_signer_file import DenyOverlay


@pytest.fixture(autouse=True)
def own_uid_is_the_signer(monkeypatch):
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: os.geteuid())


@pytest.fixture
def home(tmp_path) -> Home:
    return Home(tmp_path)


# --- states, counts, footer ------------------------------------------------------------------------------------


def test_a_device_the_signer_revoked_stays_revoked_when_the_overlay_also_lists_it_and_neither_counts_as_unseen(home):
    home.publish(
        entry(1, "signer revoked", tokenSha256=None, revokedAt="2026-10-05T10:00:00Z"),
        entry(2, "overlay revoked"),
        entry(3, "plain"),
    )
    overlay = DenyOverlay(home.state)
    overlay.deny(dev_id(1))
    overlay.deny(dev_id(2))
    overlay.deny(dev_id(9999))  # not in the registry: ignored
    code, text = home.run()
    assert code == 0 and text.splitlines()[1:] == [
        f"{dev_id(1)}  revoked  never  2026-10-01  main  signer revoked",
        f"{dev_id(2)}  revoked-local  never  2026-10-01  main  overlay revoked",
        f"{dev_id(3)}  active  never  2026-10-01  main  plain",
        "3 device(s), 1 active and never seen" + NOTE,
    ]


def test_last_seen_of_a_device_that_is_not_in_the_registry_changes_nothing(home):
    home.publish(entry(1, "one"))
    home.state_file("last-seen.json", "seen", {dev_id(1): "2026-10-26T09:05:44Z", dev_id(9999): "2026-10-26T09:05:44Z"})
    code, text = home.run()
    assert code == 0 and text.splitlines()[-1] == "1 device(s), 0 active and never seen"


@pytest.mark.parametrize(
    "seen_ids,footer",
    [
        ((), "3 device(s), 3 active and never seen" + NOTE),
        ((1,), "3 device(s), 2 active and never seen" + NOTE),
        ((1, 2), "3 device(s), 1 active and never seen" + NOTE),
        ((1, 2, 3), "3 device(s), 0 active and never seen"),
    ],
)
def test_the_footer_counts_active_unseen_devices_and_appends_the_note_on_the_same_line_only_when_there_are_some(
    home, seen_ids, footer
):
    home.publish(entry(1, "a"), entry(2, "b"), entry(3, "c"))
    home.state_file("last-seen.json", "seen", {dev_id(n): "2026-10-26T09:05:44Z" for n in seen_ids})
    code, text = home.run()
    assert code == 0 and text.endswith("\n") and not text.endswith("\n\n")
    assert text.splitlines()[-1] == footer
    assert text.count("revoke any you do not recognise") == (1 if "never seen" + NOTE in footer else 0)


# --- column shape, long and non-ASCII names, lanes ---------------------------------------------------------------


def test_every_device_line_splits_into_six_fields_on_two_spaces_whatever_the_lanes_and_the_name(home):
    lanes32 = [f"lane-{i:02d}".ljust(32, "x") for i in range(32)]
    home.publish(
        entry(1, "with  two  spaces inside", lanes=[]),
        entry(2, "x" * 64, lanes=lanes32),
        entry(3, "ü" * 64),
        entry(4, "\U0001f600" * 64),
        entry(5, "back\\" * 12 + "end"),
        entry(6, "日本語のなまえ"),
    )
    home.state_file("last-seen.json", "seen", {dev_id(2): "2026-01-02T03:04:05Z"})
    code, text = home.run()
    rows = text.splitlines()[1:-1]
    assert code == 0 and len(rows) == 6
    fields = [row.split("  ", 5) for row in rows]
    assert all(len(f) == 6 and f[0] == dev_id(i + 1) for i, f in enumerate(fields))
    assert [f[4] for f in fields] == ["-", ",".join(lanes32), "main", "main", "main", "main"]
    assert fields[0][5] == "with  two  spaces inside" and fields[1][5] == "x" * 64
    assert fields[2][5] == "ü" * 64 and fields[3][5] == "\U0001f600" * 64 and fields[5][5] == "日本語のなまえ"
    assert fields[4][5] == "back\\x5c" * 12 + "end"  # the backslash is escaped: one 64+ character name stays one line
    assert len(fields[1][4]) == 32 * 32 + 31
    assert all("\n" not in f and "\r" not in f for row in fields for f in row)


def test_a_name_that_could_move_the_cursor_or_hide_text_is_never_printed_raw(home):
    for name in ("\x1b[2J", "a\u202eb", "a\u2066b", "a\x00b", "a\x7fb", "a\u2028b", "a\ufeffb", "tab\tx"):
        home.publish(entry(1, name))
        code, text = home.run()
        assert code == 1 and "\x1b" not in text and "\u202e" not in text  # the reader refuses these outright
        assert text == refusal("devices.json", "RegistryCorruptError")


# --- no secret reaches either stream -----------------------------------------------------------------------------


@pytest.mark.parametrize("secret", SECRETS)
@pytest.mark.parametrize(
    "field", ["tokenSha256", "certFingerprint", "features", "privateKey", "token", "secret", "lastSeen"]
)
def test_a_secret_looking_value_in_any_registry_field_never_reaches_stdout_or_stderr(home, secret, field):
    value = [secret] if field == "features" else secret
    home.publish(entry(1, "one"), entry(2, "two", **{field: value}))
    proc = real(home)
    assert proc.returncode in (0, 1)
    assert secret not in proc.stdout and secret not in proc.stderr
    assert HASH not in proc.stdout and "tokenSha256" not in proc.stdout and "certFingerprint" not in proc.stdout
    assert proc.stderr == ""


@pytest.mark.parametrize("secret", SECRETS)
def test_a_secret_looking_value_in_created_at_lanes_id_or_a_state_file_is_never_printed(home, secret):
    home.publish(entry(1, "one", createdAt=secret))
    proc = real(home)
    assert proc.returncode == 0 and secret not in proc.stdout + proc.stderr
    assert f"{dev_id(1)}  active  never  ?  main  one" in proc.stdout.splitlines()
    for bad in (entry(1, "one", lanes=[secret]), entry(1, "one", deviceId=secret)):
        home.publish(bad)
        proc = real(home)
        assert proc.returncode == 1 and secret not in proc.stdout + proc.stderr
    home.publish(entry(1, "one"))
    home.raw(home.state, "last-seen.json", json.dumps({"version": 1, "seen": {secret: secret}}).encode(), 0o600)
    home.raw(home.state, "revoked-local.json", json.dumps({"version": 1, "revoked": {secret: secret}}).encode(), 0o600)
    proc = real(home)
    assert proc.returncode == 1 and secret not in proc.stdout + proc.stderr and str(home.root) not in proc.stdout
