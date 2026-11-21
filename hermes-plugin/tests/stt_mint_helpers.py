# SPDX-License-Identifier: Apache-2.0
"""Rig for the mint adapter tests: the fake ``connect`` command, a credentials dir with canary files, fake sleep."""

from __future__ import annotations

import asyncio
import json
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from glasses.config_core import VoiceMintConfig
from glasses.stt import Grant, MintRequest, Refusal
from glasses.stt.mint_limiter import MintLimiter
from glasses.stt.soniox_token import WORKER_PATH, MintDeps, SonioxTokenMinter

FAKE_CONNECT = Path(__file__).resolve().parent / "fakes" / "fake_mint_connect.py"
# Canaries built at run time (not secrets): they must never reach argv, a log or a file the plugin writes.
CLIENT_ID = "canary" + "-client-id-" + "4b1d"
CLIENT_SECRET = "canary" + "-client-secret-" + "9e2f6a7d"
SESSION_ID = "01HZY3K8M9N0P1Q2R3S4T5V6W7"
ID_VAR = "INFISICAL_UNIVERSAL_AUTH_CLIENT_ID"
SECRET_VAR = "INFISICAL_UNIVERSAL_AUTH_CLIENT_SECRET"


@dataclass
class Rig:
    root: Path
    record: Path
    creds: Path
    home: Path
    settings: VoiceMintConfig
    sleeps: list[float] = field(default_factory=list)

    def spawns(self) -> list[dict[str, Any]]:
        files = sorted(self.record.glob("spawn-*.json"), key=lambda p: int(p.stem.split("-")[1]))
        return [json.loads(p.read_text()) for p in files]

    def requests(self, n: int) -> list[dict[str, Any]]:
        loaded: list[dict[str, Any]] = json.loads((self.record / f"request-{n}.json").read_text())
        return loaded


def make_rig(root: Path, scenario: str, timeout_s: int = 10) -> Rig:
    record, creds, home = root / "record", root / "creds", root / "home"
    for d in (record, creds, home):
        d.mkdir(mode=0o700)
    (creds / "client-id").write_text(CLIENT_ID + "\n")
    (creds / "client-secret").write_text(CLIENT_SECRET + "\n")
    settings = VoiceMintConfig(
        command=(sys.executable, str(FAKE_CONNECT), "--silent", "--path=/Example_STT", "--"),
        child_env=(
            ("FAKE_MINT_RECORD", str(record)),
            ("FAKE_MINT_SCENARIO", scenario),
            ("INFISICAL_ENVIRONMENT", "prod"),
        ),
        credentials_dir=str(creds),
        secret_env_files=((ID_VAR, "client-id"), (SECRET_VAR, "client-secret")),
        home_dir=str(home),
        timeout_s=timeout_s,
    )
    return Rig(root, record, creds, home, settings)


def minter_for(rig: Rig, limiter: MintLimiter | None = None, **deps: Any) -> SonioxTokenMinter:
    async def fake_sleep(seconds: float) -> None:
        rig.sleeps.append(seconds)

    built = MintDeps(limiter=limiter or MintLimiter(), sleep=fake_sleep, worker=str(WORKER_PATH), **deps)
    return SonioxTokenMinter(rig.settings, built)


def mint(minter: SonioxTokenMinter, ttl_s: int = 60, cap_s: int = 35) -> Grant | Refusal:
    return asyncio.run(minter.mint(MintRequest(SESSION_ID, ttl_s, cap_s)))


def mint_lines(caplog: Any) -> list[str]:
    return [r.getMessage() for r in caplog.records if r.getMessage().startswith("minted ")]
