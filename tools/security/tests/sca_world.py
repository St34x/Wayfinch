# SPDX-License-Identifier: Apache-2.0
"""A throw-away git repository, a fake OSV database and a stub scanner binary for the sca.py tests (not a test file)."""

import hashlib
import json
import subprocess
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from datetime import date, timedelta
from pathlib import Path
from typing import Any

import sca

TODAY = date(2026, 10, 31)
PINS = ("pyyaml==5.3.1", "urllib3==1.25.8", "idna==3.7")
DB_BYTES = b"not a real zip, the stub never reads it"


def group(ids: Sequence[str], severity: str, aliases: Sequence[str] = ()) -> dict[str, Any]:
    return {"ids": list(ids), "aliases": [*ids, *aliases], "max_severity": severity}


class World:
    """`requirements.txt` with PINS in a git repo, a database fetched `age` days ago, a stub osv-scanner."""

    def __init__(self, tmp: Path, files: dict[str, str] | None = None, age: int = 1) -> None:
        self.tmp = tmp
        self.repo = tmp / "repo"
        self.repo.mkdir()
        subprocess.run(["git", "-C", str(self.repo), "init", "-q"], check=True)
        body = "".join(f"{pin} \\\n    --hash=sha256:{'ab' * 32}\n" for pin in PINS)
        for name, text in (files if files is not None else {"requirements.txt": body}).items():
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
        subprocess.run(["git", "-C", str(self.repo), "add", "-A"], check=True)
        self.db = tmp / "osv-db"
        self.write_db(age)
        self.triage = tmp / "triage.toml"
        self.triage.write_text("", encoding="utf-8")
        self.marker = tmp / "stub-ran"
        self.stub = tmp / "stub.sh"

    def write_db(self, age: int, digest: str | None = None, zipped: bool = True, manifest: bool = True) -> None:
        archive = self.db / "osv-scanner" / "PyPI" / "all.zip"
        archive.parent.mkdir(parents=True, exist_ok=True)
        if zipped:
            archive.write_bytes(DB_BYTES)
        fetched = (TODAY - timedelta(days=age)).isoformat()
        sha = digest or hashlib.sha256(DB_BYTES).hexdigest()
        text = f"sha256={sha}\nbytes={len(DB_BYTES)}\nfetched_utc={fetched}T18:32:07Z\nsource=https://example.invalid/all.zip\n"
        if manifest:
            (self.db / "manifest.txt").write_text(text, encoding="utf-8")

    def packages(self, found: dict[str, list[dict[str, Any]]] | None = None) -> list[dict[str, Any]]:
        out = []
        for pin in PINS:
            name, version = pin.split("==")
            item: dict[str, Any] = {"package": {"name": name, "version": version, "ecosystem": "PyPI"}}
            if found and pin in found:
                item["vulnerabilities"] = [{"id": ids} for ids in found[pin][0]["ids"]]
                item["groups"] = found[pin]
            out.append(item)
        return out

    def raw_report(self, packages: list[dict[str, Any]]) -> str:
        return json.dumps({"results": [{"source": {"path": "x", "type": "lockfile"}, "packages": packages}]})

    def report(self, found: dict[str, list[dict[str, Any]]] | None = None, name: str = "requirements.txt") -> str:
        source = {"path": str(self.repo / name), "type": "lockfile"}
        return json.dumps({"results": [{"source": source, "packages": self.packages(found)}]})

    def config(self, report: str | None = None, rc: int | None = None, pause: float = 0) -> sca.Config:
        text = self.report() if report is None else report
        code = rc if rc is not None else (1 if '"groups"' in text else 0)
        (self.tmp / "report.json").write_text(text, encoding="utf-8")
        script = (
            f"#!/bin/sh\necho ran > '{self.marker}'\nprintf '%s\\n' \"$@\" > '{self.tmp}/argv.txt'\n"
            f"env > '{self.tmp}/env.txt'\n"
            f"for a; do case $a in requirements.txt:*) echo \"$a\" >> '{self.tmp}/locks.txt';; esac; done\n"
            'test -f "$OSV_SCANNER_LOCAL_DB_CACHE_DIRECTORY/osv-scalibr/PyPI/all.zip" || exit 9\n'
            f"sleep {pause}\ncat '{self.tmp}/report.json'\nexit {code}\n"
        )
        self.stub.write_text(script, encoding="utf-8")
        self.stub.chmod(0o700)

        @contextmanager
        def copy() -> Iterator[Path]:
            yield self.stub

        return sca.Config(self.triage, self.db, copy, 30)

    def run(self, config: sca.Config) -> int:
        return sca.run(self.repo, config, TODAY)

    def argv(self) -> list[str]:
        return (self.tmp / "argv.txt").read_text(encoding="utf-8").split("\n")[:-1]
