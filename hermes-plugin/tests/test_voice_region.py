# SPDX-License-Identifier: Apache-2.0
"""``voice.region``: one closed table picks the mint API, the granted stream endpoint and the default key env name of
the SAME region (us, eu, jp, in; default us).

A provider key works only in its own region, so the mint URL, the stream endpoint of the ``voice.token`` grant and the
key env all follow the one setting. Everything runs against the loopback fakes (fake connect, fake auth): no network.
"""

from __future__ import annotations

import ast
import asyncio
import inspect
import io
import json
import re
from collections.abc import Iterator, Mapping
from pathlib import Path
from types import SimpleNamespace
from typing import Any
from urllib.parse import urlsplit

import pytest
from fakes.fake_soniox_auth import PLACEHOLDER, FakeSonioxAuth
from server_helpers import SCHEMA
from stt_mint_helpers import SESSION_ID, make_rig, mint

from glasses import config as gcfg
from glasses import voice_session
from glasses.config_core import VOICE_REGION_DEFAULT, VoiceMintConfig
from glasses.stt import Grant
from glasses.stt import soniox_mint_worker as worker
from glasses.stt.soniox_token import WORKER_PATH, MintDeps, SonioxTokenMinter
from glasses.voice_session import VoiceSessions

import test_adapter
from test_voice_session_wiring import DEV, SESSION, Table

adapter_module = test_adapter.adapter_module  # the fixture of test_adapter, used by name as a test argument
_GLASSES = Path(worker.__file__).resolve().parents[1]
_HOST = re.compile(r"[a-z0-9.-]*soniox\.com", re.IGNORECASE)
# The values of the provider's data-residency docs (read 2026-11-16): mint URL, stream endpoint, default key env name.
_TABLE = {
    "us": (
        "https://api.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.soniox.com/transcribe-websocket",
        "SONIOX_API_KEY",
    ),
    "eu": (
        "https://api.eu.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.eu.soniox.com/transcribe-websocket",
        "SONIOX_EU_API_KEY",
    ),
    "jp": (
        "https://api.jp.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.jp.soniox.com/transcribe-websocket",
        "SONIOX_JP_API_KEY",
    ),
    "in": (
        "https://api.in.soniox.com/v1/auth/temporary-api-key",
        "wss://stt-rt.in.soniox.com/transcribe-websocket",
        "SONIOX_IN_API_KEY",
    ),
}
_FIELDS = {"expires_in_seconds": 60, "max_session_duration_seconds": 35, "client_reference_id": SESSION_ID}
_INVALID = ["main", "US", "Eu", "", " us", "us\n", "https://api.eu.soniox.com/", "stt-rt.soniox.com", 1, True, None, []]


class _Lookups(Mapping[str, str]):
    """An environment that records every name the worker looks up."""

    def __init__(self, values: dict[str, str]) -> None:
        self._values, self.seen = values, list[str]()

    def __getitem__(self, name: str) -> str:
        self.seen.append(name)
        return self._values[name]

    def __iter__(self) -> Iterator[str]:
        return iter(self._values)

    def __len__(self) -> int:
        return len(self._values)


def _run_worker(fields: object, environ: Mapping[str, str] | None = None) -> tuple[int, list[dict[str, Any]]]:
    opener = FakeSonioxAuth(["201"])
    stdin = io.StringIO(json.dumps(fields) + "\n")
    rc = worker.run((stdin, io.StringIO(), io.StringIO()), environ or {"K": PLACEHOLDER}, opener)
    return rc, opener.requests


def _minter(tmp_path: Path, region: str, key_env: str, placeholder_env: str) -> tuple[Any, SonioxTokenMinter]:
    """The real minter over the fake connect, which puts the placeholder into ``placeholder_env`` only."""
    rig = make_rig(tmp_path, "201")
    child_env = (*rig.settings.child_env, ("FAKE_MINT_KEY_ENV", placeholder_env))
    settings = VoiceMintConfig(**{**vars(rig.settings), "child_env": child_env, "key_env": key_env})
    return rig, SonioxTokenMinter(settings, MintDeps(worker=str(WORKER_PATH)), region=region)


def _mint_settings(rig: Any, placeholder_env: str) -> dict[str, Any]:
    """``voice.mint`` as a config mapping for the fake connect of ``rig``."""
    s = rig.settings
    return {
        "command": list(s.command),
        "child_env": {**dict(s.child_env), "FAKE_MINT_KEY_ENV": placeholder_env},
        "credentials_dir": s.credentials_dir,
        "secret_env_files": dict(s.secret_env_files),
        "home_dir": s.home_dir,
        "timeout_s": s.timeout_s,
    }


def _provider_hosts(path: Path) -> list[str]:
    if path.suffix == ".json":
        return _HOST.findall(path.read_text(encoding="utf-8"))
    nodes = ast.walk(ast.parse(path.read_text(encoding="utf-8")))
    texts = [n.value for n in nodes if isinstance(n, ast.Constant) and isinstance(n.value, str)]
    return [host for text in texts for host in _HOST.findall(text)]


def _region_label(url: str) -> str:
    """The region part of a provider host: ``api.eu.soniox.com`` -> ``eu``; the us hosts carry none."""
    labels = (urlsplit(url).hostname or "").split(".")
    return labels[1] if len(labels) == 4 else "us"


def test_the_table_holds_exactly_the_four_regions_and_their_twelve_values():
    assert {name: tuple(region) for name, region in worker.REGIONS.items()} == _TABLE
    assert list(worker.REGIONS) == ["us", "eu", "jp", "in"]


def test_the_mint_host_and_the_stream_host_of_each_row_are_of_its_region():
    # Independent of the pinned values above: a row that mints in one region and grants another region's stream host
    # (a key of one region is refused 401 by another region's stream host) fails here even if both tables are edited.
    pairs = {name: (_region_label(r.mint_url), _region_label(r.stream_url)) for name, r in worker.REGIONS.items()}
    assert pairs == {name: (name, name) for name in worker.REGIONS}


def test_no_plugin_source_outside_the_table_holds_a_provider_host():
    files = sorted([*_GLASSES.rglob("*.py"), *_GLASSES.rglob("*.json")])
    found = {str(p.relative_to(_GLASSES)): hosts for p in files if (hosts := _provider_hosts(p))}
    table_hosts = [host for region in worker.REGIONS.values() for host in _HOST.findall(" ".join(region[:2]))]
    assert list(found) == ["stt/soniox_mint_worker.py"]
    assert sorted(found["stt/soniox_mint_worker.py"]) == sorted(table_hosts)  # the table's eight hosts, nothing else


def test_the_schema_default_and_enum_are_the_table_names():
    voice = gcfg.schema()["properties"]["voice"]["properties"]
    assert voice["region"]["enum"] == list(worker.REGIONS)
    assert voice["region"]["default"] == VOICE_REGION_DEFAULT == "us"
    assert "soniox_region" not in voice


def test_an_absent_region_is_us():
    assert gcfg.load({}).voice_region == "us"
    assert gcfg.load({"voice": {}}).voice_region == "us"
    assert gcfg.load({"voice": {"stream_stt": "soniox"}}).voice_region == "us"


@pytest.mark.parametrize("region", list(_TABLE))
def test_each_table_region_loads(region):
    assert gcfg.check({"voice": {"region": region}}).errors == []
    assert gcfg.load({"voice": {"region": region}}).voice_region == region


@pytest.mark.parametrize("value", _INVALID)
def test_any_other_region_is_refused_by_the_schema_and_the_config_check(value):
    [error] = gcfg.check({"voice": {"region": value}}).errors
    assert error.startswith("voice.region: must be us, eu, jp or in")
    with pytest.raises(gcfg.ConfigError):
        gcfg.load({"voice": {"region": value}})


@pytest.mark.parametrize("value", ["main", "US", "", "https://api.eu.soniox.com/"])
def test_the_minter_refuses_a_region_outside_the_table_before_any_mint(value):
    with pytest.raises(ValueError, match="unknown voice.region"):
        SonioxTokenMinter(VoiceMintConfig(), MintDeps(), region=value)


@pytest.mark.parametrize("region", list(_TABLE))
def test_the_worker_posts_to_the_mint_url_of_the_region_on_stdin(region):
    rc, requests = _run_worker({**_FIELDS, "key_env": "K", "region": region})
    assert rc == 0 and [(r["method"], r["url"]) for r in requests] == [("POST", _TABLE[region][0])]


@pytest.mark.parametrize("region", [*_INVALID, {"us": 1}])
def test_a_region_outside_the_table_on_stdin_exits_2_without_a_request(region):
    assert _run_worker({**_FIELDS, "key_env": "K", "region": region}) == (2, [])


def test_a_missing_region_on_stdin_exits_2_without_a_request():
    assert _run_worker({**_FIELDS, "key_env": "K"}) == (2, [])


@pytest.mark.parametrize("region", list(_TABLE))
def test_without_key_env_the_minter_uses_the_default_key_env_of_its_region(tmp_path, region):
    rig, minter = _minter(tmp_path, region, "", _TABLE[region][2])
    assert isinstance(mint(minter), Grant)
    assert [r["url"] for r in rig.requests(0)] == [_TABLE[region][0]]


@pytest.mark.parametrize("region", list(_TABLE))
def test_a_set_key_env_wins_over_the_region_default(tmp_path, region):
    rig, minter = _minter(tmp_path, region, "MY_STT_KEY", "MY_STT_KEY")
    assert isinstance(mint(minter), Grant)
    assert [r["url"] for r in rig.requests(0)] == [_TABLE[region][0]]


def test_region_us_without_key_env_reads_no_other_regions_env_var(tmp_path):
    rig, minter = _minter(tmp_path, "us", "", "SONIOX_API_KEY")  # only the us name holds a placeholder
    assert isinstance(mint(minter), Grant) and rig.requests(0)[0]["url"] == _TABLE["us"][0]
    environ = _Lookups({name: PLACEHOLDER for _, _, name in _TABLE.values()})
    rc, _ = _run_worker({**_FIELDS, "key_env": worker.REGIONS["us"].key_env, "region": "us"}, environ)
    assert rc == 0 and environ.seen == ["SONIOX_API_KEY"]


@pytest.mark.parametrize("region", list(_TABLE))
def test_from_the_config_the_grant_names_the_stream_endpoint_of_the_region_that_minted_it(
    adapter_module, tmp_path, region
):
    rig = make_rig(tmp_path, "201")
    voice = {"stream_stt": "soniox", "region": region, "mint": _mint_settings(rig, _TABLE[region][2])}
    adapter = test_adapter.new_adapter(adapter_module, {"voice": voice})
    table = Table()
    adapter.router.bind(table, SCHEMA, None, set[str]().__contains__)

    async def _scenario() -> None:
        await adapter.router.on_frame(SimpleNamespace(device_id=DEV, lanes=("assistant",)), SESSION)
        await asyncio.gather(*adapter.router._tasks)

    asyncio.run(_scenario())
    [(to, text)] = table.sent
    grant = json.loads(text)["body"]["grant"]
    assert (to, grant["endpoint"]) == (DEV, _TABLE[region][1])
    assert [r["url"] for r in rig.requests(0)] == [_TABLE[region][0]]


def test_no_grant_endpoint_exists_apart_from_a_region():
    assert inspect.signature(VoiceSessions).parameters["endpoint"].default is inspect.Parameter.empty
    assert not hasattr(voice_session, "ENDPOINT") and not hasattr(worker, "MINT_URL")
    assert [voice_session.stream_endpoint(name) for name in _TABLE] == [v[1] for v in _TABLE.values()]
