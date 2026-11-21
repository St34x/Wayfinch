# SPDX-License-Identifier: Apache-2.0
"""The mint adapter through the fake ``connect`` child: grant, argv, child env, the 401 rule, parse, credentials."""

from __future__ import annotations

import logging
import os
import sys

import pytest
from fakes.fake_soniox_auth import PLACEHOLDER, SENTINEL_KEY
from stt_mint_helpers import (
    CLIENT_ID,
    CLIENT_SECRET,
    ID_VAR,
    SECRET_VAR,
    SESSION_ID,
    make_rig,
    mint,
    mint_lines,
    minter_for,
)

from glasses.stt import Grant, Refusal
from glasses.stt.soniox_token import RETRY_DELAY_S, WORKER_PATH

# PEP 538: a Python started without a locale in its env sets LC_CTYPE itself; the parent never passes it.
PYTHON_ADDED = {"LC_CTYPE"}


@pytest.fixture(autouse=True)
def _info_logs(caplog):
    caplog.set_level(logging.DEBUG)


def test_grant_through_the_child_and_one_ok_line(tmp_path, caplog):
    rig = make_rig(tmp_path, "201")
    result = mint(minter_for(rig), ttl_s=60, cap_s=35)
    assert isinstance(result, Grant) and result.api_key == SENTINEL_KEY
    assert 55 <= result.expires_in_s <= 60
    lines = mint_lines(caplog)
    assert len(lines) == 1 and lines[0].startswith("minted ok http=201 expires_in_s=")
    [request] = rig.requests(0)
    assert request["body"]["max_session_duration_seconds"] == 35
    assert request["body"]["expires_in_seconds"] == 60
    assert request["body"]["client_reference_id"] == SESSION_ID


def test_child_runs_in_its_own_session_and_process_group(tmp_path):
    rig = make_rig(tmp_path, "201")
    mint(minter_for(rig))
    [spawn] = rig.spawns()
    assert spawn["pid"] == spawn["pgid"] == spawn["sid"] != os.getpid()
    assert os.getpgid(0) != spawn["pgid"]


def test_argv_is_the_command_plus_the_worker_and_holds_no_secret(tmp_path):
    rig = make_rig(tmp_path, "201")
    mint(minter_for(rig))
    [spawn] = rig.spawns()
    assert spawn["argv"][1:] == [*rig.settings.command[2:], sys.executable, "-I", str(WORKER_PATH)]
    assert spawn["inner"] == [sys.executable, "-I", str(WORKER_PATH)]
    text = "\0".join(spawn["argv"])
    for value in (CLIENT_ID, CLIENT_SECRET, PLACEHOLDER, SENTINEL_KEY, SESSION_ID, "expires_in_seconds", "key_env"):
        assert value not in text


def test_child_env_is_built_from_scratch(tmp_path, monkeypatch):
    monkeypatch.setenv("GATEWAY_CANARY", "gateway-canary-value")
    monkeypatch.setenv("SONIOX_API_KEY", "long-lived-canary-value")
    rig = make_rig(tmp_path, "201")
    mint(minter_for(rig))
    env = rig.spawns()[0]["env"]
    expected = {"PATH", "HOME", "FAKE_MINT_RECORD", "FAKE_MINT_SCENARIO", "INFISICAL_ENVIRONMENT", ID_VAR, SECRET_VAR}
    assert set(env) - PYTHON_ADDED == expected
    assert (env["PATH"], env["HOME"]) == ("/usr/bin:/bin", str(rig.home))
    assert (env[ID_VAR], env[SECRET_VAR]) == (CLIENT_ID, CLIENT_SECRET)
    assert "gateway-canary-value" not in str(env) and "long-lived-canary-value" not in str(env)


def test_credentials_dir_from_the_named_gateway_variable(tmp_path):
    rig = make_rig(tmp_path, "201")
    rig.settings = rig.settings.__class__(**{**rig.settings.__dict__, "credentials_dir": ""})
    minter = minter_for(rig, environ={"CREDENTIALS_DIRECTORY": str(rig.creds)})
    assert isinstance(mint(minter), Grant)
    assert rig.spawns()[0]["env"][SECRET_VAR] == CLIENT_SECRET


def test_401_then_201_is_one_grant_after_two_spawns_3_s_apart(tmp_path, caplog):
    rig = make_rig(tmp_path, "401,201")
    assert isinstance(mint(minter_for(rig)), Grant)
    assert len(rig.spawns()) == 2 and rig.sleeps == [RETRY_DELAY_S] == [3.0]
    assert [line.split(" expires")[0] for line in mint_lines(caplog)] == ["minted ok http=201"]


def test_two_401_are_a_provider_error_after_two_spawns(tmp_path, caplog):
    rig = make_rig(tmp_path, "401")
    assert mint(minter_for(rig)) == Refusal("provider_error")
    assert len(rig.spawns()) == 2 and rig.sleeps == [3.0]
    assert mint_lines(caplog) == ["minted failed http=401 reason=exit"]


@pytest.mark.parametrize(("step", "line"), [("500", "http=500 reason=exit"), ("neterr", "http=none reason=exit")])
def test_other_failures_are_not_retried(tmp_path, caplog, step, line):
    rig = make_rig(tmp_path, step)
    assert mint(minter_for(rig)) == Refusal("provider_error")
    assert (len(rig.spawns()), rig.sleeps) == (1, [])
    assert mint_lines(caplog) == ["minted failed " + line]


@pytest.mark.parametrize("step", ["201-past", "201-space", "201-big", "201-garbage"])
def test_bad_grant_output_is_a_parse_failure(tmp_path, caplog, capfd, step):
    rig = make_rig(tmp_path, step)
    assert mint(minter_for(rig)) == Refusal("provider_error")
    assert mint_lines(caplog) == ["minted failed http=201 reason=parse"]
    assert len(rig.spawns()) == 1
    seen = caplog.text + "".join(capfd.readouterr())
    assert SENTINEL_KEY not in seen and "k" * 100 not in seen


@pytest.mark.parametrize("damage", ["no-dir", "no-file", "empty-file", "symlink", "relative-dir"])
def test_credentials_problem_refuses_without_a_spawn(tmp_path, caplog, damage):
    rig = make_rig(tmp_path, "201")
    secret = rig.creds / "client-secret"
    if damage == "no-dir":
        rig.settings = rig.settings.__class__(**{**rig.settings.__dict__, "credentials_dir": str(tmp_path / "gone")})
    elif damage == "relative-dir":
        rig.settings = rig.settings.__class__(**{**rig.settings.__dict__, "credentials_dir": ""})
    elif damage == "no-file":
        secret.unlink()
    elif damage == "empty-file":
        secret.write_text("  \n")
    else:
        secret.unlink()
        (tmp_path / "elsewhere").write_text(CLIENT_SECRET)
        secret.symlink_to(tmp_path / "elsewhere")
    assert mint(minter_for(rig, environ={})) == Refusal("provider_error")
    assert rig.spawns() == []
    assert mint_lines(caplog) == ["minted failed http=none reason=credentials"]


def test_not_configured_without_a_command(tmp_path, caplog):
    rig = make_rig(tmp_path, "201")
    rig.settings = rig.settings.__class__(**{**rig.settings.__dict__, "command": ()})
    assert mint(minter_for(rig)) == Refusal("not_configured")
    assert rig.spawns() == []
    assert mint_lines(caplog) == ["minted failed http=none reason=not_configured"]


@pytest.mark.parametrize(("ttl", "cap"), [(61, 35), (0, 35), (60, 18001), (60, 10**6)])
def test_out_of_range_request_spawns_nothing(tmp_path, ttl, cap):
    rig = make_rig(tmp_path, "201")
    assert mint(minter_for(rig), ttl_s=ttl, cap_s=cap) == Refusal("provider_error")
    assert rig.spawns() == []


def test_a_command_that_cannot_start_is_a_provider_error(tmp_path, caplog):
    rig = make_rig(tmp_path, "201")
    rig.settings = rig.settings.__class__(**{**rig.settings.__dict__, "command": (str(tmp_path / "missing"), "--")})
    assert mint(minter_for(rig)) == Refusal("provider_error")
    assert mint_lines(caplog) == ["minted failed http=none reason=exit"]
