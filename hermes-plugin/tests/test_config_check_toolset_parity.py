# SPDX-License-Identifier: Apache-2.0
"""T1.323: ``config check --live`` compares the profile's ``platform_toolsets.glasses`` with its ``api_server`` list
(operator decision Q1 of 2026-10-25, design D5a), never with ``telegram``; an unset ``api_server`` list is an error
that names it; ``agent.clarify_timeout`` > 0 is a warning (the key is profile-wide, Hermes has no per-platform one).

The fakes cover the rule on ``glasses.admin.profile_problems``; the last tests run the real check against real Hermes
in a scratch home whose values stand in for a live host (generic stand-in names only: no real profile, lane or host
name).
"""

from __future__ import annotations

import io
import re
from dataclasses import replace
from pathlib import Path

import pytest
import yaml

from glasses import admin

from test_config_check_edges import _real_live, _scratch
from test_config_check_live import free_port

KNOWN = frozenset({"web", "kanban", "memory", "terminal", "file", "code_execution", "delegation", "computer_use"})
PHONE = frozenset({"web", "kanban", "memory"})  # what a phone channel may use
SHELL = frozenset({"terminal", "file", "code_execution", "delegation", "computer_use"})  # never for a phone channel
GOOD = admin.ProfileFacts(
    stt_provider="local",
    stt_language="",
    glasses_tools=PHONE,
    api_server_tools=PHONE,
    clarify_timeout=0,
    approvals_timeout=60,
)


def problems(**change):
    return admin.profile_problems("desk", replace(GOOD, **change), [], KNOWN)


def exit_code(report) -> int:
    return admin.print_report(report, io.StringIO())


# -- the rule, with fakes --------------------------------------------------------------------------------------------


def test_glasses_equal_to_api_server_is_ok():
    report = problems()
    assert (report.errors, report.warnings) == ([], [])


def test_glasses_equal_to_telegram_but_not_to_api_server_is_an_error():
    # The glasses list is a telegram-style list (shell tools included), the api_server list is the phone set.
    report = problems(glasses_tools=PHONE | SHELL)
    (msg,) = report.errors
    assert msg == (
        "profile desk: the glasses tool set differs from api_server (missing on glasses: none; only on glasses: "
        "code_execution, computer_use, delegation, file, terminal) — set platform_toolsets.glasses to the profile's "
        "api_server list"
    )
    assert exit_code(report) == admin.EXIT_ERRORS


def test_a_superset_with_terminal_is_an_error_that_names_terminal():
    report = problems(glasses_tools=PHONE | {"terminal"})
    (msg,) = report.errors
    assert "(missing on glasses: none; only on glasses: terminal)" in msg
    assert exit_code(report) == admin.EXIT_ERRORS


def test_a_strict_subset_is_an_error_too_the_docs_say_exactly_the_api_server_list():
    # design D5a ("exactly ... the resolved tool names are equal") and the Q1 decision ("exactly its api_server
    # list"): a difference in either direction is an error; the text says which side differs.
    report = problems(glasses_tools=frozenset({"web"}))
    (msg,) = report.errors
    assert "(missing on glasses: kanban, memory; only on glasses: none)" in msg
    assert exit_code(report) == admin.EXIT_ERRORS


def test_an_unset_api_server_list_is_an_error_naming_the_missing_source():
    report = problems(api_server_tools=None)
    (msg,) = report.errors
    assert msg.startswith("profile desk: platform_toolsets.api_server is not set")
    assert "differs" not in msg and "does not fall back to the telegram list" in msg
    assert exit_code(report) == admin.EXIT_ERRORS


def test_an_unset_api_server_list_is_an_error_also_when_glasses_is_empty():
    report = problems(glasses_tools=frozenset(), api_server_tools=None)
    assert len(report.errors) == 1 and "platform_toolsets.api_server is not set" in report.errors[0]


@pytest.mark.parametrize("seconds", [1, 600, 3600])
def test_a_positive_clarify_timeout_is_a_warning_and_the_exit_is_zero(seconds):
    report = problems(clarify_timeout=seconds)
    assert report.errors == []
    (warning,) = report.warnings
    assert warning.startswith("profile desk: clarify timeout resolves to a positive number of seconds")
    assert "profile-wide" in warning and "glasses" in warning and str(seconds) not in warning
    out = io.StringIO()
    assert admin.print_report(report, out) == admin.EXIT_OK
    assert out.getvalue().splitlines()[-1] == "config check: OK (0 error(s), 1 warning(s))"


@pytest.mark.parametrize("seconds", [0, -1])
def test_a_non_positive_clarify_timeout_raises_nothing(seconds):
    report = problems(clarify_timeout=seconds)
    assert (report.errors, report.warnings) == ([], [])


def test_an_expiring_approval_is_still_required():
    (msg,) = problems(approvals_timeout=0).errors
    assert "approvals.timeout resolves to 0" in msg


# -- real Hermes: a config with the values of a live host (stand-in names) --------------------------------------------


def _desk_home(root: Path, *, glasses, api_server, telegram, clarify=600, approvals=60) -> Path:
    """A gateway home with one lane ``desk`` routed to profile ``desk``; ``api_server=None`` leaves the
    key out. Tool lists are what a live profile has: a phone list, and a Telegram list with shell tools."""
    home = root / "home"
    (root / "state").mkdir(mode=0o700)
    extra = {
        "edge": {"socket": "/run/hermes-glasses/edge.sock", "user": "example-edge"},
        "signer": {
            "socket": "/run/example-signer/signer.sock",
            "user": "example-signer",
            "public_dir": "/srv/example-signer/public",
        },
        "bridge_port": free_port(),
        "public_url": "wss://localhost/ws",
        "state_dir": str(root / "state"),
        "lanes": ["desk"],
        "home_lane": "desk",
    }
    toolsets = {"glasses": glasses, "telegram": telegram}
    if api_server is not None:
        toolsets["api_server"] = api_server
    profile = {
        "stt": {"provider": "local", "language": ""},
        "agent": {"clarify_timeout": clarify},
        "approvals": {"timeout": approvals},
        "platform_toolsets": toolsets,
    }
    (home / "profiles" / "desk").mkdir(parents=True)
    (home / "config.yaml").write_text(
        yaml.safe_dump({
            "gateway": {
                "multiplex_profiles": True,
                "platforms": {"glasses": {"enabled": True, "extra": extra}},
                "profile_routes": [
                    {
                        "name": "glasses-desk",
                        "platform": "glasses",
                        "chat_id": "glasses:desk",
                        "profile": "desk",
                    }
                ],
            },
            "plugins": {"enabled": ["glasses"]},
        }),
        encoding="utf-8",
    )
    (home / "profiles" / "desk" / "config.yaml").write_text(yaml.safe_dump(profile), encoding="utf-8")
    return home


PHONE_LIST = ["web", "kanban", "memory"]
TELEGRAM_LIST = ["web", "kanban", "memory", "terminal", "file", "code_execution", "delegation", "computer_use"]


def _run(**kwargs):
    with _scratch() as tmp:
        user = Path(tmp) / "user"
        user.mkdir()
        home = _desk_home(Path(tmp), **kwargs)
        proc = _real_live(home, user)
        assert not (user / ".hermes").exists()
    return proc


def test_real_live_values_of_a_live_host_give_exit_zero_with_a_clarify_and_a_card_life_warning():
    # approvals.timeout 60 < the default approval_ttl_s 120: the card would outlive Hermes' wait (APPR-SRV, S-3)
    proc = _run(glasses=PHONE_LIST, api_server=PHONE_LIST, telegram=TELEGRAM_LIST, clarify=600, approvals=60)
    assert proc.returncode == admin.EXIT_OK, proc.stdout + proc.stderr[-2000:]
    lines = proc.stdout.splitlines()
    assert not [line for line in lines if line.startswith("error: ")], proc.stdout
    warnings = [line for line in lines if line.startswith("warning: ")]
    assert len(warnings) == 2 and "profile desk: clarify timeout resolves to a positive number" in warnings[0]
    assert warnings[1].startswith("warning: profile desk: glasses.approval_ttl_s is longer than approvals.timeout")
    assert "600" not in proc.stdout and lines[-1] == "config check: OK (0 error(s), 2 warning(s))", proc.stdout
    assert " 60 " not in proc.stdout and " 120" not in proc.stdout, proc.stdout


def test_real_live_glasses_equal_to_telegram_but_not_to_api_server_fails():
    proc = _run(glasses=TELEGRAM_LIST, api_server=PHONE_LIST, telegram=TELEGRAM_LIST, clarify=0)
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    (error,) = [line for line in proc.stdout.splitlines() if line.startswith("error: ")]
    assert error.startswith("error: profile desk: the glasses tool set differs from api_server")
    assert "only on glasses: " in error and "terminal" in error


def test_real_live_a_missing_api_server_list_fails_also_when_glasses_equals_telegram():
    proc = _run(glasses=PHONE_LIST, api_server=None, telegram=PHONE_LIST, clarify=0)
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    (error,) = [line for line in proc.stdout.splitlines() if line.startswith("error: ")]
    assert error.startswith("error: profile desk: platform_toolsets.api_server is not set")


@pytest.mark.parametrize(
    "written",
    ["web", "[web, kanban, memory]", {"web": True}, 7, True],
    ids=["string", "list-literal-string", "mapping", "number", "boolean"],
)
def test_real_live_a_non_list_api_server_value_is_not_set_and_never_falls_back_to_the_hermes_default(written):
    # Hermes would resolve a non-list ``api_server`` to its own platform default (a wide set, shell tools included).
    # That default must never become the parity source: the check reports the key as not set and does not tell the
    # operator to add tools to the glasses lane.
    proc = _run(glasses=PHONE_LIST, api_server=written, telegram=PHONE_LIST, clarify=0)
    assert proc.returncode == admin.EXIT_ERRORS, proc.stdout + proc.stderr[-2000:]
    (error,) = [line for line in proc.stdout.splitlines() if line.startswith("error: ")]
    assert error.startswith("error: profile desk: platform_toolsets.api_server is not set"), proc.stdout
    assert "missing on glasses" not in proc.stdout and "differs" not in proc.stdout, proc.stdout
    assert not re.search(r"\b(" + "|".join(sorted(SHELL)) + r")\b", proc.stdout), proc.stdout
