# SPDX-License-Identifier: Apache-2.0
"""The expiry timer of a shown approval card on a real event loop (the rigs fake ``call_later``): it fires after the
card TTL, closes the card with ``card.state`` ``expired``, shows the session's next card; an answer leaves no second
``card.state`` behind."""

from __future__ import annotations

import asyncio
import json
import time
from collections.abc import Iterator
from typing import Any, cast

import pytest
from approval_rig import Rig, make_rig, reset

from glasses import status_wiring
from glasses.approval_request import Desk, DeskPorts

TTL_S, SLACK_S = 0.05, 0.01


@pytest.fixture
def rig(monkeypatch: pytest.MonkeyPatch) -> Iterator[Rig]:
    rig = make_rig()
    bound = status_wiring._bound
    ids = iter(range(1, 100))
    ports = DeskPorts(
        time.time,
        lambda: f"01JABCDEFGHJKMNPQRSTV{next(ids):05d}",
        lambda key: bound.pending(key),
        lambda key, choice, request_id: bound.resolve(key, choice, request_id),
        TTL_S,
    )
    rig.hub.desk = Desk(ports)
    monkeypatch.setattr(status_wiring, "EXPIRY_SLACK_S", SLACK_S)
    yield rig
    reset()


def states(rig: Rig) -> list[tuple[str, str]]:
    seen = [json.loads(build("d1", 1 + n)) for n, (_lane, build) in enumerate(rig.stored)]
    return [(f["type"], f["body"].get("summary") or f["body"].get("state")) for f in seen]


async def prompt(rig: Rig, command: str) -> None:
    rig.fire("pre_approval_request", **rig.enqueue(command, ("k",)))
    await asyncio.sleep(0)  # the hook's hop runs on the loop


def run(rig: Rig, scenario: Any) -> None:
    async def main() -> None:
        loop = asyncio.get_running_loop()
        rig.hub.loop = loop
        status_wiring._bound.loop = loop
        await scenario(rig)

    asyncio.run(main())


def test_the_timer_expires_the_live_card_and_shows_the_next_prompt(rig: Rig) -> None:
    async def scenario(rig: Rig) -> None:
        await prompt(rig, "rm -rf build")
        await prompt(rig, "git push --force")
        assert states(rig) == [("approval.request", "rm -rf build")]
        await asyncio.sleep(TTL_S + SLACK_S + 0.1)
        assert states(rig)[:3] == [
            ("approval.request", "rm -rf build"),
            ("card.state", "expired"),
            ("approval.request", "git push --force"),
        ]
        await asyncio.sleep(TTL_S + SLACK_S + 0.1)
        assert states(rig)[3:] == [("card.state", "expired")] and rig.decided == []

    run(rig, scenario)


def test_an_answer_leaves_no_second_card_state_behind(rig: Rig) -> None:
    async def scenario(rig: Rig) -> None:
        await prompt(rig, "make test")
        first = json.loads(rig.stored[0][1]("d1", 1))["body"]["approvalId"]
        body = cast(Any, {"approvalId": first, "choice": "once", "via": "phone"})
        assert status_wiring.answer(["assistant"], body) == "accepted"
        await asyncio.sleep(TTL_S + SLACK_S + 0.1)
        assert states(rig) == [("approval.request", "make test"), ("card.state", "answered")]

    run(rig, scenario)
