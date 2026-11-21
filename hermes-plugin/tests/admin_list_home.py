# SPDX-License-Identifier: Apache-2.0
"""Shared setup of the `glasses-admin list` edge tests: a published dir, a state dir and a config under one tmp dir,
the real CLI as a subprocess (also behind a stand-in signer uid), and the registry entry builder."""

from __future__ import annotations

import io
import json
import os
import subprocess
import sys
from pathlib import Path

from glasses import admin
from glasses.registry_parse import FILE_NAME

from conftest import PLUGIN_ROOT

HASH = "5e" * 32
HEADER = "deviceId  state  last seen (UTC)  created  lanes  name"
NOTE = " - revoke any you do not recognise"
SECRETS = (
    "-----BEGIN PRIVATE KEY-----",
    "-----BEGIN EC PRIVATE KEY-----",
    "ghp_QaSecretTokenValue0123456789",
    "Bearer qa-secret-bearer-value",
)
RUNNER = (
    "import os, sys\n"
    "from glasses import registry_signer_file\n"
    "registry_signer_file.signer_user_uid = lambda _cfg: int(os.environ['QA_SIGNER_UID'])\n"
    "from glasses import admin\n"
    "sys.exit(admin.main())\n"
)


def dev_id(n: int) -> str:
    return f"{n:016x}"


def entry(n: int, name: str = "glasses", **fields: object) -> dict:
    base = {
        "deviceId": dev_id(n),
        "name": name,
        "tokenSha256": HASH,
        "certFingerprint": f"{n:064x}",
        "lanes": ["main"],
        "features": [],
        "createdAt": "2026-10-01T08:00:00Z",
        "lastSeen": None,
        "revokedAt": None,
    }
    return {**base, **fields}


class Home:
    """A published dir (0750), a state dir (0700) and a config file under one tmp dir."""

    def __init__(self, tmp_path: Path) -> None:
        self.root, self.public, self.state = tmp_path, tmp_path / "public", tmp_path / "state"
        self.public.mkdir(mode=0o750)
        self.state.mkdir(mode=0o700)
        self.config = tmp_path / "config.yaml"
        self.write_config(f"          public_dir: {self.public}", "          user: nobody")

    def write_config(self, *signer: str, extra: tuple[str, ...] = ()) -> None:
        lines = ["gateway:", "  platforms:", "    glasses:", "      extra:", f"        state_dir: {self.state}"]
        lines += list(extra) + (["        signer:", *signer] if signer else [])
        self.config.write_text("\n".join(lines) + "\n", encoding="utf-8")

    def publish(self, *devices: dict, mode: int = 0o640) -> Path:
        path = self.public / FILE_NAME
        path.unlink(missing_ok=True)
        path.write_text(json.dumps({"version": 1, "devices": list(devices)}), encoding="utf-8")
        path.chmod(mode)
        return path

    def raw(self, directory: Path, name: str, data: bytes, mode: int) -> Path:
        path = directory / name
        path.unlink(missing_ok=True)
        path.write_bytes(data)
        path.chmod(mode)
        return path

    def state_file(self, name: str, key: str, records: dict[str, str]) -> Path:
        return self.raw(self.state, name, json.dumps({"version": 1, key: records}).encode(), 0o600)

    def snapshot(self) -> dict[str, tuple]:
        """Every entry under the root: type/mode, size, mtime, inode, owner, and the bytes of a regular file."""
        tree = {}
        for path in [self.root, *sorted(self.root.rglob("*"))]:
            st = path.lstat()
            data = path.read_bytes() if path.is_file() and not path.is_symlink() else None
            tree[str(path.relative_to(self.root))] = (
                st.st_mode,
                st.st_size,
                st.st_mtime_ns,
                st.st_ino,
                st.st_uid,
                data,
            )
        return tree

    def run(self) -> tuple[int, str]:
        out = io.StringIO()
        return admin.main(["list", "--config", str(self.config)], env={}, out=out), out.getvalue()

    def cli(self, *args: str, signer_uid: int | None = None, env: dict[str, str] | None = None, timeout: int = 60):
        """The real entrypoint in a fresh interpreter: ``python -m glasses.admin`` (default) or, with *signer_uid*,
        the same ``admin.main()`` behind the stand-in signer uid."""
        environment = {"PATH": "/usr/bin:/bin", "HOME": str(self.root), **(env or {})}
        if signer_uid is None:
            command = [sys.executable, "-m", "glasses.admin", "list", *args]
        else:
            command = [sys.executable, "-c", RUNNER, "list", *args]
            environment["QA_SIGNER_UID"] = str(signer_uid)
        return subprocess.run(
            command, cwd=PLUGIN_ROOT, env=environment, capture_output=True, text=True, timeout=timeout, check=False
        )


def real(home: Home, *extra: str) -> subprocess.CompletedProcess[str]:
    return home.cli("--config", str(home.config), *extra, signer_uid=os.geteuid())
