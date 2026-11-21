# SPDX-License-Identifier: Apache-2.0
"""A closed ``/enroll`` relay answers what the README says: the peer check, the 405, the body checks and the rate limit
all still come before the 503, the 503 is a fixed text that carries nothing of the request, and no status outside the
documented set (plus the 405 of the request row) is ever produced after ``close()``."""

from __future__ import annotations

import asyncio
import json
import logging
import re
import threading
from pathlib import Path

import enroll_helpers
import pytest
from enroll_helpers import BODY, CODE, SIG, SPKI, mocked, post, relay_for, send, status_of
from fake_signer import Script

from glasses import signer_protocol as proto
from glasses.enroll import BODY_CAP, EnrollRelay, RateLimiter
from glasses.signer_client import SignerClient, Timeouts

fake = enroll_helpers.fake

README = (Path(__file__).resolve().parents[2] / "protocol" / "README.md").read_text(encoding="utf-8")
STATUS_TABLE = README.split("| status | meaning |", 1)[1].split("\n\n", 1)[0]
DOCUMENTED = {int(code) for code in re.findall(r"^\| `(\d{3})` \|", STATUS_TABLE, re.MULTILINE)}
OUTSIDE = ("192.0.2.7", 40000)


def closed(fake: object, **kwargs: object) -> EnrollRelay:
    relay = relay_for(fake, **kwargs)  # type: ignore[arg-type]
    relay.close()
    return relay


@pytest.mark.parametrize("method", ["GET", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS"])
def test_a_closed_relay_answers_any_method_but_post_405_with_allow_post_not_503(fake, method):
    reply = enroll_helpers.exchange(enroll_helpers.app_with(closed(fake)), {"method": method})[0]
    assert reply.status == 405 and reply.headers["Allow"] == "POST"
    assert fake.requests == []


@pytest.mark.parametrize("method", ["GET", "POST", "PUT", "DELETE"])
def test_a_closed_relay_answers_a_refused_peer_404_whatever_the_method(fake, method):
    relay = closed(fake)

    async def main() -> int:
        return await status_of(relay, mocked(method=method, peer=OUTSIDE, body=json.dumps(BODY).encode()))

    assert asyncio.run(main()) == 404 and fake.requests == []


def test_the_405_precedes_the_rate_limit_and_the_peer_check_precedes_the_405(fake):
    relay = closed(fake, limiter=RateLimiter(per_minute=1))

    async def main() -> list[int]:
        codes = [
            await status_of(relay, mocked(method="POST", body=json.dumps(BODY).encode()))
        ]  # 503, takes the one token
        codes += [await status_of(relay, mocked(method="GET")) for _ in range(3)]  # not limited: 405 comes first
        codes += [await status_of(relay, mocked(method="GET", peer=OUTSIDE))]  # refused peer: 404 before the 405
        codes += [await status_of(relay, mocked(method="POST", body=json.dumps(BODY).encode()))]  # now limited
        return codes

    assert asyncio.run(main()) == [503, 405, 405, 405, 404, 429]


def test_every_check_of_the_request_still_precedes_the_503_after_close(fake):
    relay = closed(fake)
    good = json.dumps(BODY).encode()

    async def main() -> list[int]:
        cases = [
            mocked(body=good, headers={"Content-Type": "text/plain"}),  # 400
            mocked(body=b"x" * (BODY_CAP + 1)),  # 413 by the body read
            mocked(body=b"{}", headers={"Content-Length": str(BODY_CAP + 1)}),  # 413 by the declared length
            mocked(body=b'{"spki": "a", "spki": "b", "code": "c", "signature": "d"}'),  # repeated key: 400
            mocked(body=json.dumps({**BODY, "name": "x"}).encode()),  # an extra key: 400
            mocked(body=json.dumps({**BODY, "code": 5}).encode()),  # a non-string value: 400
            mocked(body=b"\xff\xfe"),  # not UTF-8: 400
            mocked(body=b"[" * 2000 + b"]" * 2000),  # nesting too deep for the JSON parser, under the cap: 400
            mocked(body=good),  # valid: 503
        ]
        return [await status_of(relay, request) for request in cases]

    assert asyncio.run(main()) == [400, 413, 413, 400, 400, 400, 400, 400, 503]
    assert fake.requests == []


def test_the_503_after_close_is_a_fixed_text_with_nothing_of_the_request_and_no_log_line(fake, caplog):
    caplog.set_level(logging.DEBUG)
    reply = post(closed(fake))
    assert reply.status == 503 and reply.body == b"503: Service Unavailable"
    wire = reply.body + repr(dict(reply.headers)).encode()
    assert not any(secret.encode() in wire for secret in (SPKI, CODE, SIG))
    assert "Cache-Control" not in reply.headers or reply.headers["Cache-Control"] != "no-store"
    assert [r for r in caplog.records if r.name.startswith("glasses")] == []


def test_closing_one_relay_does_not_close_another(fake):
    first, second = relay_for(fake), relay_for(fake)
    first.close()
    assert post(first).status == 503
    assert post(second).status == 200
    second.close()


def test_a_closed_relay_never_creates_a_worker_thread_or_holds_a_slot_however_often_it_is_asked(fake):
    before = {t for t in threading.enumerate() if t.name.startswith("glasses-enroll")}  # idle pools of earlier tests
    relay = closed(fake)
    for _ in range(5):
        assert post(relay).status == 503
    assert relay._in_flight == 0
    assert not [t for t in threading.enumerate() if t.name.startswith("glasses-enroll") and t not in before]


def test_a_call_running_at_close_still_answers_200_and_the_next_request_is_503(fake):
    fake.scripts["enrol"] = Script(delay_s=0.6)
    relay = relay_for(fake, enrol_s=5.0)

    async def main() -> tuple[int, int]:
        from aiohttp.test_utils import TestClient, TestServer

        async with TestClient(TestServer(enroll_helpers.app_with(relay), host="127.0.0.1")) as client:
            running = asyncio.create_task(send(client))
            for _ in range(300):
                if fake.requests:
                    break
                await asyncio.sleep(0.01)
            relay.close()
            after = await send(client)
            return (await running).status, after.status

    assert asyncio.run(main()) == (200, 503)
    assert relay._in_flight == 0


def test_the_request_row_says_a_405_only_follows_the_peer_check_and_the_status_paragraph_agrees():
    section = README.split("## HTTP `/enroll`", 1)[1].split("\n## ", 1)[0]
    row = next(line for line in section.splitlines() if line.startswith("| request |"))
    assert "once the server has admitted the peer" in row  # a 405 is only for an admitted peer (test above: 404 first)
    assert "a peer the server refuses gets the unknown-path `404` for every method" in section


def test_the_documented_wait_and_the_client_deadline_are_the_same_number(fake):
    """The README says the answer can take up to N s; N must be what the relay's signer client really waits."""
    waits = re.findall(r"up to (\d+) s", README.split("## HTTP `/enroll`", 1)[1].split("\n## ", 1)[0])
    assert [int(w) for w in waits] == [int(Timeouts().enrol_s)] == [int(proto.ENROL_TIMEOUT_S)]
    client = enroll_helpers.factory(fake)()
    assert client.timeouts.enrol_s == 2.0  # the factory shortens it for tests only; the default is the documented one
    assert SignerClient(fake.socket_path, 0).timeouts.enrol_s == Timeouts().enrol_s


def test_every_status_a_closed_relay_can_produce_is_documented_or_the_405_of_the_request_row(fake):
    relay = closed(fake, limiter=RateLimiter(per_minute=4))
    good = json.dumps(BODY).encode()

    async def main() -> set[int]:
        cases = [
            mocked(body=good),
            mocked(method="GET"),
            mocked(body=good, peer=OUTSIDE),
            mocked(body=b"x" * (BODY_CAP + 1)),
            mocked(body=good, headers={"Content-Type": "text/plain"}),
            mocked(body=good),
            mocked(body=good),
            mocked(body=good),
        ]
        return {await status_of(relay, request) for request in cases}

    seen = asyncio.run(main())
    assert seen <= DOCUMENTED | {405} and {503, 405, 404, 429, 413, 400} <= seen
    assert 405 not in DOCUMENTED  # the status table lists no 405: the request row owns it
