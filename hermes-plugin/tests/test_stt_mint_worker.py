# SPDX-License-Identifier: Apache-2.0
"""The mint worker in-process over the fake auth endpoint: request shape, input allowlist, fixed URL, exit codes."""

from __future__ import annotations

import ast
import io
import json
import re
import subprocess
import sys
from pathlib import Path

import pytest
from fakes.fake_soniox_auth import PLACEHOLDER, SENTINEL_KEY, FakeSonioxAuth

from glasses.stt import soniox_mint_worker as worker

STT_DIR = Path(worker.__file__).resolve().parent
SESSION = "01HZY3K8M9N0P1Q2R3S4T5V6W7"
GOOD = {
    "expires_in_seconds": 60,
    "max_session_duration_seconds": 35,
    "client_reference_id": SESSION,
    "key_env": "K",
    "region": "us",
}
ENV = {"K": PLACEHOLDER}


def run(fields: object, script: list[str], environ: dict[str, str] | None = None) -> tuple[int, str, str, list]:
    opener = FakeSonioxAuth(script)
    stdin = io.StringIO(json.dumps(fields) + "\n" if not isinstance(fields, str) else fields)
    out, err = io.StringIO(), io.StringIO()
    rc = worker.run((stdin, out, err), ENV if environ is None else environ, opener)
    return rc, out.getvalue(), err.getvalue(), opener.requests


def test_request_shape_is_fixed_and_allowlisted():
    rc, out, err, requests = run(GOOD, ["201"])
    assert (rc, err) == (0, "")
    assert len(requests) == 1
    req = requests[0]
    assert (req["method"], req["url"]) == ("POST", worker.REGIONS["us"].mint_url)
    assert worker.REGIONS["us"].mint_url == "https://api.soniox.com/v1/auth/temporary-api-key"
    assert req["body"] == {
        "usage_type": "transcribe_websocket",
        "expires_in_seconds": 60,
        "single_use": True,
        "max_session_duration_seconds": 35,
        "client_reference_id": SESSION,
    }
    assert req["headers"]["authorization"] == "Bearer " + PLACEHOLDER
    assert req["headers"]["content-type"] == "application/json"
    assert req["timeout"] == worker.HTTP_TIMEOUT_S
    granted = json.loads(out)
    assert set(granted) == {"api_key", "expires_at"} and granted["api_key"] == SENTINEL_KEY


@pytest.mark.parametrize(
    "change",
    [
        {"expires_in_seconds": 0},
        {"expires_in_seconds": 61},
        {"expires_in_seconds": 3600},
        {"expires_in_seconds": True},
        {"expires_in_seconds": "60"},
        {"max_session_duration_seconds": 0},
        {"max_session_duration_seconds": 18001},
        {"max_session_duration_seconds": 10**6},
        {"client_reference_id": "not-a-ulid"},
        {"client_reference_id": "81HZY3K8M9N0P1Q2R3S4T5V6W7"},
        {"key_env": "lower"},
        {"key_env": "K\n"},
        {"usage_type": "transcribe_async"},
        {"single_use": False},
        {"url": "https://other.example.com/"},
    ],
)
def test_out_of_range_or_extra_field_exits_2_without_a_request(change):
    rc, out, err, requests = run({**GOOD, **change}, ["201"])
    assert (rc, out, err, requests) == (2, "", "", [])


@pytest.mark.parametrize(
    "stdin", ["", "not json\n", "[]\n", json.dumps({k: v for k, v in GOOD.items() if k != "key_env"})]
)
def test_bad_stdin_exits_2_without_a_request(stdin):
    assert run(stdin, ["201"])[0::3] == (2, [])


def test_missing_placeholder_exits_2_without_a_request():
    assert run(GOOD, ["201"], environ={})[0::3] == (2, [])


@pytest.mark.parametrize(
    ("step", "rc", "line"),
    [
        ("401", 3, "http=401\n"),
        ("500", 3, "http=500\n"),
        ("neterr", 4, "http=none\n"),
        ("201-garbage", 3, "http=201\n"),
    ],
)
def test_failures_print_only_the_code(step, rc, line):
    got_rc, out, err, requests = run(GOOD, [step])
    assert (got_rc, out, err, len(requests)) == (rc, "", line, 1)
    assert SENTINEL_KEY not in out + err


def test_a_url_in_the_environment_is_never_used():
    environ = {**ENV, "MINT_URL": "https://other.example.com/", "SONIOX_URL": "https://other.example.com/"}
    assert run(GOOD, ["201"], environ)[3][0]["url"] == worker.REGIONS["us"].mint_url


def test_the_region_table_holds_the_only_url_literals_under_stt():
    found = []
    for path in sorted(STT_DIR.glob("*.py")):
        for node in ast.walk(ast.parse(path.read_text())):
            if isinstance(node, ast.Constant) and isinstance(node.value, str) and re.search(r"\w+://", node.value):
                found.append((path.name, node.value))
    table = [(r.mint_url, r.stream_url) for r in worker.REGIONS.values()]
    assert found == [("soniox_mint_worker.py", url) for pair in table for url in pair]


def test_worker_imports_only_the_standard_library():
    tree = ast.parse(Path(worker.__file__).read_text())
    names = {a.name.split(".")[0] for n in ast.walk(tree) if isinstance(n, ast.Import) for a in n.names}
    names |= {n.module.split(".")[0] for n in ast.walk(tree) if isinstance(n, ast.ImportFrom) and n.module}
    assert not any(isinstance(n, ast.ImportFrom) and n.level for n in ast.walk(tree))
    assert names <= set(sys.stdlib_module_names) | {"__future__"}


def test_worker_runs_isolated_and_refuses_bad_input_as_a_process():
    proc = subprocess.run(  # our own worker, no network: the input is refused before any request
        [sys.executable, "-I", worker.__file__], input=b'{"x": 1}\n', capture_output=True, timeout=30, env={}
    )
    assert (proc.returncode, proc.stdout, proc.stderr) == (2, b"", b"")
