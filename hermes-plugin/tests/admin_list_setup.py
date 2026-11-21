# SPDX-License-Identifier: Apache-2.0
"""Setup shared by the `glasses-admin list` tests (T1.15f): registry entries and a published dir, a state dir and
a config file under one tmp dir. A stand-in signer user (the test process itself) owns every published file."""

from __future__ import annotations

import io
import json
from pathlib import Path

from glasses import admin
from glasses.registry_parse import FILE_NAME

FP_A, FP_B, FP_C, FP_D = (f"{n:02x}" * 32 for n in (0xA1, 0xB2, 0xC3, 0xD4))
HASH_A, HASH_B = (f"{n:02x}" * 32 for n in (0x5E, 0x6F))
ID_A, ID_B, ID_C, ID_D = "aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb", "cccccccccccccccc", "dddddddddddddddd"
MARKER = "planted-secret-must-not-show"
ARABIC_INDIC = "\u0662\u0660\u0662\u0666-\u0661\u0660-\u0660\u0661"  # 2026-10-01 in Arabic-Indic digits
HEADER = "deviceId  state  last seen (UTC)  created  lanes  name"
NOTE = " - revoke any you do not recognise"


def entry(device_id: str, name: str, fingerprint: str, **fields) -> dict:
    base = {
        "deviceId": device_id,
        "name": name,
        "tokenSha256": HASH_A,
        "certFingerprint": fingerprint,
        "lanes": ["main"],
        "features": [],
        "createdAt": "2026-10-01T08:00:00Z",
        "lastSeen": None,
        "revokedAt": None,
    }
    return {**base, **fields}


def revoked(device_id: str, name: str, fingerprint: str) -> dict:
    return entry(device_id, name, fingerprint, tokenSha256=None, revokedAt="2026-10-05T10:00:00Z")


class Setup:
    """A published dir (``public``), a state dir and a config file under one tmp dir."""

    def __init__(self, tmp_path: Path) -> None:
        self.root = tmp_path
        self.public = tmp_path / "public"
        self.state = tmp_path / "state"
        self.public.mkdir(mode=0o750)
        self.state.mkdir(mode=0o700)
        self.config = tmp_path / "config.yaml"
        self.write_config("          public_dir: " + str(self.public), "          user: nobody")

    def write_config(self, *signer: str) -> None:
        lines = ["gateway:", "  platforms:", "    glasses:", "      extra:", f"        state_dir: {self.state}"]
        lines += ["        signer:", *signer] if signer else []
        self.config.write_text("\n".join(lines) + "\n", encoding="utf-8")

    def publish(self, *devices: dict, mode: int = 0o640) -> Path:
        path = self.public / FILE_NAME
        path.unlink(missing_ok=True)
        path.write_text(json.dumps({"version": 1, "devices": list(devices)}), encoding="utf-8")
        path.chmod(mode)
        return path

    def state_file(self, name: str, key: str, records: dict[str, str]) -> None:
        path = self.state / name
        path.write_text(json.dumps({"version": 1, key: records}), encoding="utf-8")
        path.chmod(0o600)

    def run(self) -> tuple[int, str]:
        out = io.StringIO()
        return admin.main(["list", "--config", str(self.config)], env={}, out=out), out.getvalue()
