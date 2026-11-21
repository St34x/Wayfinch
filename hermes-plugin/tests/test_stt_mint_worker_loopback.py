# SPDX-License-Identifier: Apache-2.0
"""The mint worker with the real urllib opener against loopback stub servers (never the real provider)."""

from __future__ import annotations

import io
import json
import threading
from collections.abc import Iterator
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.request import urlopen

import pytest
from fakes.fake_soniox_auth import PLACEHOLDER, SENTINEL_KEY, grant_body

from glasses.stt import soniox_mint_worker as worker

SESSION = "01HZY3K8M9N0P1Q2R3S4T5V6W7"
GOOD = {
    "expires_in_seconds": 60,
    "max_session_duration_seconds": 35,
    "client_reference_id": SESSION,
    "key_env": "K",
    "region": "us",
}


class Stub:
    """A loopback HTTP server that answers every request with one canned (status, headers, body)."""

    def __init__(self, status: int, headers: dict[str, str] | None = None, body: bytes = b"") -> None:
        self.seen: list[dict[str, Any]] = []
        stub = self

        class Handler(BaseHTTPRequestHandler):
            def _answer(self) -> None:
                length = int(self.headers.get("Content-Length") or 0)
                stub.seen.append({
                    "method": self.command,
                    "path": self.path,
                    "auth": self.headers.get("Authorization"),
                    "body": self.rfile.read(length) if length else b"",
                })
                self.send_response(status)
                for name, value in (headers or {}).items():
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            do_GET = do_POST = _answer

            def log_message(self, *_args: object) -> None:
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}/mint"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self) -> None:
        self.server.shutdown()
        self.server.server_close()


@pytest.fixture
def stubs() -> Iterator[list[Stub]]:
    made: list[Stub] = []
    yield made
    for stub in made:
        stub.close()


@pytest.fixture(autouse=True)
def _no_proxy(monkeypatch):
    for name in ("http_proxy", "https_proxy", "HTTP_PROXY", "HTTPS_PROXY", "all_proxy", "ALL_PROXY"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv("no_proxy", "*")


def run_worker(monkeypatch, url: str) -> tuple[int, str, str]:
    monkeypatch.setitem(worker.REGIONS, "us", worker.REGIONS["us"]._replace(mint_url=url))
    out, err = io.StringIO(), io.StringIO()
    rc = worker.run((io.StringIO(json.dumps(GOOD) + "\n"), out, err), {"K": PLACEHOLDER}, urlopen)  # noqa: S310 - loopback stub URL
    return rc, out.getvalue(), err.getvalue()


def test_a_201_over_real_http_is_a_two_field_grant_and_the_request_is_the_allowlist(monkeypatch, stubs):
    stubs.append(Stub(201, {"Content-Type": "application/json"}, grant_body("201")))
    rc, out, err = run_worker(monkeypatch, stubs[0].url)
    assert (rc, err) == (0, "")
    assert set(json.loads(out)) == {"api_key", "expires_at"} and json.loads(out)["api_key"] == SENTINEL_KEY
    (seen,) = stubs[0].seen
    assert (seen["method"], seen["auth"]) == ("POST", "Bearer " + PLACEHOLDER)
    assert json.loads(seen["body"]) == {
        "usage_type": "transcribe_websocket",
        "expires_in_seconds": 60,
        "single_use": True,
        "max_session_duration_seconds": 35,
        "client_reference_id": SESSION,
    }


@pytest.mark.parametrize("status", [400, 401, 403, 429, 500, 503])
def test_an_http_error_over_real_http_is_exit_3_with_the_code_only(monkeypatch, stubs, status):
    stubs.append(Stub(status, body=SENTINEL_KEY.encode()))
    rc, out, err = run_worker(monkeypatch, stubs[0].url)
    assert (rc, out, err) == (3, "", f"http={status}\n")
    assert len(stubs[0].seen) == 1  # no retry inside the worker


def test_a_refused_connection_is_exit_4_http_none(monkeypatch, stubs):
    dead = Stub(201)
    url = dead.url
    dead.close()
    assert run_worker(monkeypatch, url) == (4, "", "http=none\n")


def test_a_201_body_that_is_not_a_grant_is_exit_3_and_never_echoed(monkeypatch, stubs):
    stubs.append(Stub(201, body=b"<html>" + SENTINEL_KEY.encode() + b"</html>"))
    rc, out, err = run_worker(monkeypatch, stubs[0].url)
    assert (rc, out, err) == (3, "", "http=201\n")


@pytest.mark.parametrize("code", [301, 302, 303])
@pytest.mark.xfail(
    strict=True,
    reason="known gap: urllib's default opener follows a 301/302/303 answer to the POST as a GET to the Location "
    "URL and keeps the Authorization header; the worker should refuse every redirect",
)
def test_a_redirect_answer_is_not_followed_and_the_authorization_header_goes_nowhere_else(monkeypatch, stubs, code):
    target = Stub(200, body=b"{}")
    stubs.extend([target, Stub(code, {"Location": target.url})])
    rc, out, err = run_worker(monkeypatch, stubs[1].url)
    assert target.seen == []
    assert (rc, out, err) == (3, "", f"http={code}\n")


@pytest.mark.parametrize("code", [307, 308])
def test_a_307_or_308_answer_to_the_post_is_not_followed(monkeypatch, stubs, code):
    target = Stub(200, body=b"{}")
    stubs.extend([target, Stub(code, {"Location": target.url})])
    rc, out, err = run_worker(monkeypatch, stubs[1].url)
    assert target.seen == []
    assert (rc, out, err) == (3, "", f"http={code}\n")
