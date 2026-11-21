# SPDX-License-Identifier: Apache-2.0
"""Stands in for the secrets-broker wrapper (``voice.mint.command``) in the mint tests (no network, no broker).

Run as ``<python> fake_mint_connect.py [options] -- <python> -I <worker>``. Per spawn it records its argv, the argv
after ``--``, its env, pid, process group and session to ``spawn-<n>.json`` in ``$FAKE_MINT_RECORD`` (a test dir),
then plays step ``n`` of the comma-separated ``$FAKE_MINT_SCENARIO`` (the last step repeats):

* a ``fake_soniox_auth`` step (``201``, ``401``, ``500``, ``neterr``, ``201-past`` ...): loads the worker from the
  path after ``--`` and runs it in this process with the placeholder in ``$<key_env>`` and the fake opener; the
  request the opener saw goes to ``request-<n>.json``;
* ``hang``: starts the command after ``--`` as a grandchild (its stdin never written), writes both pids to
  ``pids-<n>.json`` and sleeps;
* ``stderr-canary`` / ``stdout-canary``: writes the sentinel key to stderr (with ``http=500``) or stdout, exit 3 / 1.
"""

from __future__ import annotations

import importlib.util
import json
import os
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from fake_soniox_auth import PLACEHOLDER, SENTINEL_KEY, FakeSonioxAuth


def _record(directory: Path, argv: list[str], inner: list[str]) -> int:
    n = len(list(directory.glob("spawn-*.json")))
    data = {
        "argv": argv,
        "inner": inner,
        "env": dict(os.environ),
        "pid": os.getpid(),
        "pgid": os.getpgid(0),
        "sid": os.getsid(0),
        "t": time.monotonic(),
    }
    (directory / f"spawn-{n}.json").write_text(json.dumps(data))
    return n


def _run_worker(inner: list[str], step: str, directory: Path, n: int) -> int:
    spec = importlib.util.spec_from_file_location("mint_worker_under_test", inner[-1])
    assert spec is not None and spec.loader is not None
    worker = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(worker)
    env = dict(os.environ)
    env[os.environ.get("FAKE_MINT_KEY_ENV", "SONIOX_API_KEY")] = PLACEHOLDER
    opener = FakeSonioxAuth([step])
    rc = int(worker.run((sys.stdin, sys.stdout, sys.stderr), env, opener))
    (directory / f"request-{n}.json").write_text(json.dumps(opener.requests))
    return rc


def _hang(inner: list[str], directory: Path, n: int) -> int:
    grandchild = subprocess.Popen(inner, stdin=subprocess.PIPE)  # the test's own worker command
    (directory / f"pids-{n}.json").write_text(json.dumps({"child": os.getpid(), "grandchild": grandchild.pid}))
    time.sleep(120)
    return 0


def main() -> int:
    argv = list(sys.argv)
    inner = argv[argv.index("--") + 1 :]
    directory = Path(os.environ["FAKE_MINT_RECORD"])
    n = _record(directory, argv, inner)
    steps = os.environ["FAKE_MINT_SCENARIO"].split(",")
    step = steps[min(n, len(steps) - 1)]
    if step == "hang":
        return _hang(inner, directory, n)
    if step == "stderr-canary":
        sys.stderr.write(f"error body {SENTINEL_KEY} http=500\n")
        return 3
    if step == "stdout-canary":
        sys.stdout.write(SENTINEL_KEY + "\n")
        return 1
    return _run_worker(inner, step, directory, n)


if __name__ == "__main__":
    sys.exit(main())
