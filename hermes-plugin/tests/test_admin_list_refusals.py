# SPDX-License-Identifier: Apache-2.0
"""``glasses-admin list`` refusals and configuration (T1.15f): exit 1 with one fixed line that says what kind of
refusal it is (missing, not readable as this user, malformed), no device line, no path, no content; exit 2 and
1 for the configuration as for the other commands."""

from __future__ import annotations

import io
import json
import os

import pytest
from admin_list_setup import ARABIC_INDIC, FP_A, ID_A, MARKER, Setup, entry
from admin_list_text import refusal

from glasses import admin, admin_list, registry_signer_file


@pytest.fixture(autouse=True)
def own_uid_is_the_signer(monkeypatch):
    """The real ``signer_user_uid`` refuses the plugin's own user; the test process plays the signer."""
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: os.geteuid())


@pytest.fixture
def setup(tmp_path) -> Setup:
    return Setup(tmp_path)


# --- refusals: exit 1, one fixed line, no device line, no path, no content -------------------------------------


@pytest.mark.parametrize("mode", [0o644, 0o660, 0o666, 0o750])
def test_a_wider_mode_is_refused(setup, mode):
    setup.publish(entry(ID_A, "one", FP_A), mode=mode)
    code, text = setup.run()
    assert code == 1 and text == refusal("devices.json", "RegistryPermissionError")


def test_a_symlink_a_missing_file_and_a_directory_in_its_place_are_refused(setup):
    path = setup.publish(entry(ID_A, "one", FP_A))
    assert setup.run()[0] == 0
    real = setup.root / "real.json"
    path.rename(real)
    path.symlink_to(real)
    code, text = setup.run()
    assert code == 1 and text == refusal("devices.json", "RegistryPermissionError") and "real.json" not in text
    path.unlink()
    code, text = setup.run()
    assert code == 1 and text == refusal("devices.json", "RegistryMissingError")
    path.mkdir()
    code, text = setup.run()
    assert code == 1 and text == refusal("devices.json", "RegistryCorruptError")


def test_a_file_of_another_owner_is_refused(setup, monkeypatch):
    setup.publish(entry(ID_A, "one", FP_A))
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: os.geteuid() + 1)
    code, text = setup.run()
    assert code == 1 and text == refusal("devices.json", "RegistryPermissionError")


@pytest.mark.parametrize(
    "content",
    [
        f"{{not json {MARKER}",
        json.dumps({"version": 1, "devices": [], "privateKey": MARKER}),
        json.dumps({"version": 2, "devices": []}),
        json.dumps({"version": 1, "devices": [{**entry(ID_A, "one", FP_A), "token": MARKER}]}),
        json.dumps({"version": 1, "devices": [entry(ID_A, "one", FP_A, tokenSha256=MARKER)]}),
    ],
)
def test_a_corrupt_file_is_refused_without_showing_any_of_its_content(setup, content):
    path = setup.publish()
    path.write_text(content, encoding="utf-8")
    code, text = setup.run()
    assert code == 1 and text == refusal("devices.json", "RegistryCorruptError")
    assert MARKER not in text and str(setup.root) not in text


@pytest.mark.parametrize(("file_name", "key"), [("revoked-local.json", "revoked"), ("last-seen.json", "seen")])
def test_a_corrupt_or_unsafe_state_file_is_refused_and_names_the_file(setup, file_name, key):
    setup.publish(entry(ID_A, "one", FP_A))
    (setup.state / file_name).write_text(f'{{"version": 1, "{key}": {{"{MARKER}": "x"}}}}', encoding="utf-8")
    (setup.state / file_name).chmod(0o600)
    code, text = setup.run()
    assert code == 1 and text == refusal(file_name, "RegistryCorruptError"), text
    (setup.state / file_name).chmod(0o644)
    code, text = setup.run()
    assert code == 1 and text == refusal(file_name, "RegistryPermissionError"), text
    assert MARKER not in text and "one" not in text


# --- configuration: exit 2 or 1 as the other commands -------------------------------------------------------


def test_a_missing_public_dir_or_signer_user_exits_2_and_names_the_key(setup, monkeypatch):
    monkeypatch.undo()  # the real signer_user_uid, which reads signer.user
    setup.write_config("          user: nobody")
    assert setup.run() == (2, "error: signer.public_dir is not set in the glasses config\n")
    setup.write_config(f"          public_dir: {setup.public}")
    assert setup.run() == (2, "error: signer.user is not set in the glasses config\n")
    setup.write_config()
    assert setup.run() == (2, "error: signer.public_dir is not set in the glasses config\n")


def test_an_unreadable_config_exits_2_with_one_line_and_no_registry_is_read(setup, monkeypatch):
    monkeypatch.setattr(admin_list.registry_signer_file, "signer_file_registry", lambda _c: pytest.fail("read"))
    setup.config.unlink()
    code, text = setup.run()
    assert code == 2 and text.count("\n") == 1 and "cannot read (FileNotFoundError)" in text


def test_a_config_with_errors_exits_1_without_reading_the_registry(setup):
    setup.config.write_text(
        "gateway:\n  platforms:\n    glasses:\n      extra:\n        bridge_port: nope\n", encoding="utf-8"
    )
    code, text = setup.run()
    assert code == 1 and text == "error: list: the glasses config has errors - run glasses-admin config check\n"


def test_root_as_signer_user_is_refused_with_a_fixed_line(setup, monkeypatch):
    monkeypatch.undo()  # the real signer_user_uid: root and the plugin's own user are refused
    setup.write_config(f"          public_dir: {setup.public}", "          user: root")
    setup.publish(entry(ID_A, "one", FP_A))
    code, text = setup.run()
    assert code == 1 and text == "error: list: signer.user is unknown, root or the plugin's own user\n"


def test_json_is_not_an_option(setup):
    with pytest.raises(SystemExit) as caught:
        admin.main(["list", "--json", "--config", str(setup.config)], env={}, out=io.StringIO())
    assert caught.value.code == 2


def test_help_names_the_user_and_every_exit_2_case(capsys):
    with pytest.raises(SystemExit) as caught:
        admin.main(["list", "--help"], env={}, out=io.StringIO())
    text = " ".join(capsys.readouterr().out.split())
    assert caught.value.code == 0
    for part in (
        "plugin's user",
        "unreadable config",
        ":// in --config",
        "signer key not set",
        "missing module",
        "usage error",
    ):
        assert part in text, part


def test_a_state_file_run_as_another_user_is_not_readable_not_corrupt(setup, monkeypatch):
    """Run as another user the plugin's own state files fail the owner rule: the line says so, not 'corrupt'."""
    setup.publish(entry(ID_A, "one", FP_A))
    setup.state_file("revoked-local.json", "revoked", {})
    uid = os.geteuid()
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: uid)  # devices.json stays readable
    monkeypatch.setattr(registry_signer_file.os, "geteuid", lambda: uid + 1)
    code, text = setup.run()
    assert (code, text) == (1, refusal("revoked-local.json", "RegistryPermissionError"))
    assert "malformed" not in text and "run list as the plugin's user" in text


def test_an_unlisted_registry_error_keeps_the_generic_fixed_line_and_never_shows_its_text():
    cause = registry_signer_file.RegistryError(f"{MARKER} /secret/path")
    assert str(admin_list.ListRefused("devices.json", cause)) == (
        "list: devices.json is refused or unreadable (RegistryError)"
    )


@pytest.mark.parametrize("name", ["last-seen.json", "revoked-local.json"])
def test_a_state_time_in_non_ascii_digits_is_malformed(setup, name):
    key = "seen" if name == "last-seen.json" else "revoked"
    setup.publish(entry(ID_A, "one", FP_A))
    setup.state_file(name, key, {ID_A: "2026-10-26T09:05:44Z".replace("2026", ARABIC_INDIC[:4])})
    code, text = setup.run()
    assert (code, text) == (1, refusal(name, "RegistryCorruptError"))


def test_a_corrupt_last_seen_says_the_plugin_replaces_it_and_a_corrupt_overlay_does_not(setup):
    setup.publish(entry(ID_A, "one", FP_A))
    (setup.state / "last-seen.json").write_text("not json", encoding="utf-8")
    (setup.state / "last-seen.json").chmod(0o600)
    code, text = setup.run()
    assert code == 1 and text.endswith("(RegistryCorruptError) - the plugin replaces it at the next device login\n")
    (setup.state / "revoked-local.json").write_text("not json", encoding="utf-8")  # read before last-seen.json
    (setup.state / "revoked-local.json").chmod(0o600)
    code, text = setup.run()
    assert code == 1 and text.endswith("(RegistryCorruptError)\n") and "replaces" not in text
