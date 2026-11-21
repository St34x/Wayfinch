# SPDX-License-Identifier: Apache-2.0
"""``glasses.weather_fetch``: the urllib GET against a fake opener (no network): 200 JSON, HTTP errors, timeouts,
network errors, an oversize or non-JSON body, no redirect followed, and no URL in any error text."""

from __future__ import annotations

import asyncio
import email.message
import io
import json
import time
import urllib.error
import urllib.request
from typing import Any

import pytest

from glasses.weather_fetch import MAX_RESPONSE_BYTES, UpstreamError, _NoRedirect, fetcher, get_json

URL = "https://api.open-meteo.com/v1/forecast?latitude=48.86&longitude=2.35"


class Response(io.BytesIO):
    def __init__(self, body: bytes, status: int = 200) -> None:
        super().__init__(body)
        self.status = status


def opener_of(outcome: Any) -> Any:
    seen: list[Any] = []

    def open_(request: urllib.request.Request, timeout: float) -> Any:
        seen.append((request, timeout))
        if isinstance(outcome, BaseException):
            raise outcome
        return outcome

    open_.seen = seen  # type: ignore[attr-defined]
    return open_


def failure(outcome: Any) -> UpstreamError:
    with pytest.raises(UpstreamError) as caught:
        get_json(URL, 5, opener_of(outcome))
    error = caught.value
    assert "48.86" not in str(error) and "open-meteo" not in str(error)
    assert error.__cause__ is None and (error.__context__ is None or error.__suppress_context__)
    return error


def test_a_200_json_body_is_parsed_and_the_request_is_a_plain_get() -> None:
    opener = opener_of(Response(json.dumps({"current": {"temperature_2m": 1.5}}).encode()))
    assert get_json(URL, 5, opener) == {"current": {"temperature_2m": 1.5}}
    [(request, timeout)] = opener.seen
    assert request.get_method() == "GET" and request.full_url == URL and timeout == 5
    assert request.get_header("Accept") == "application/json"


def http_error(code: int) -> urllib.error.HTTPError:
    body = io.BytesIO(b"body " + URL.encode())
    return urllib.error.HTTPError(URL, code, "boom " + URL, email.message.Message(), body)


@pytest.mark.parametrize("code", [500, 503, 404, 429, 301, 302])
def test_http_errors_carry_the_status_only(code: int) -> None:
    error = failure(http_error(code))
    assert (error.code, error.kind) == (code, "status")


def test_a_non_200_success_status_is_an_error() -> None:
    assert (failure(Response(b"{}", 204)).code, "status") == (204, "status")


@pytest.mark.parametrize(
    ("outcome", "kind"),
    [
        (TimeoutError("timed out"), "timeout"),
        (urllib.error.URLError(TimeoutError("timed out " + URL)), "timeout"),
        (urllib.error.URLError("Name or service not known " + URL), "network"),
        (ConnectionResetError("reset"), "network"),
    ],
)
def test_timeouts_and_network_errors(outcome: BaseException, kind: str) -> None:
    error = failure(outcome)
    assert (error.code, error.kind) == (0, kind)


@pytest.mark.parametrize(
    ("body", "kind"),
    [
        (b"x" * (MAX_RESPONSE_BYTES + 1), "size"),
        (b"<html>busy</html>", "body"),
        (b'{"current": {"temperature_2m": NaN}}', "body"),
        (b'{"t": Infinity}', "body"),
        (b"\xff\xfe", "body"),
        (b"[" * 5_000, "body"),
    ],
    ids=["oversize", "html", "nan", "infinity", "not-utf8", "too-deep"],
)
def test_oversize_and_bad_bodies(body: bytes, kind: str) -> None:
    error = failure(Response(body))
    assert (error.code, error.kind) == (200, kind)


def test_no_redirect_is_followed() -> None:
    handler = _NoRedirect()
    request = urllib.request.Request(URL)
    assert handler.redirect_request(request, None, 302, "Found", {}, "https://example.com/") is None


def test_fetcher_runs_in_a_thread_and_gives_up_after_the_timeout_plus_slack(monkeypatch: pytest.MonkeyPatch) -> None:
    import glasses.weather_fetch as module

    monkeypatch.setattr(module, "THREAD_SLACK_S", 0.05)

    def slow(request: Any, timeout: float) -> Any:
        time.sleep(0.5)
        return Response(b"{}")

    with pytest.raises(UpstreamError) as caught:
        asyncio.run(fetcher(0.01, slow)(URL))
    assert (caught.value.code, caught.value.kind) == (0, "timeout")
    assert asyncio.run(fetcher(1, opener_of(Response(b"[1]")))(URL)) == [1]
