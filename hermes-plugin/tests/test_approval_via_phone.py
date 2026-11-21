# SPDX-License-Identifier: Apache-2.0
"""Who may answer: an ``approval.response`` whose ``via`` is not ``phone`` resolves nothing, keeps the card and
writes one audit line with outcome ``via`` (approvals on the glasses are not built); the answer rules for a phone
answer hold on the new code: a second answer and an answer after a plugin restart (a new ``Desk``) are ``unknown``
with Hermes resolved once, a late one is ``expired`` with no resolve, a device without the lane is ``foreign`` and
the card stays."""

from __future__ import annotations

import dataclasses
import logging
from collections.abc import Iterator
from typing import Any

import pytest
from approval_rig import Rig, ask, make_rig, reset

from glasses import status_wiring
from glasses.approval_request import Desk

_AUDIT = "glasses.approval_request"


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture(name="rig")
def _rig_fixture() -> Rig:
    return make_rig()


def _id(rig: Rig) -> str:
    return str(rig.requests()[-1]["body"]["approvalId"])


def _answer(approval_id: str, via: str, choice: str = "once", lanes: tuple[str, ...] = ("assistant",)) -> str:
    body: Any = {"approvalId": approval_id, "choice": choice, "via": via}
    return status_wiring.answer(lanes, body)


def _card_states(rig: Rig) -> list[str]:
    frames = [build("d1", 1) for _lane, build in rig.stored]
    return [frame for frame in frames if '"card.state"' in frame]


def test_a_glasses_answer_resolves_nothing_keeps_the_card_and_is_audited(
    rig: Rig, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.INFO, logger=_AUDIT)
    ask(rig)
    approval_id = _id(rig)
    assert _answer(approval_id, "glasses") == "via"
    assert rig.resolved == [] and rig.hub.desk.card(approval_id) is not None and _card_states(rig) == []
    lines = [r.getMessage() for r in caplog.records if r.name == _AUDIT]
    assert lines == [f"glasses approval answer: id={approval_id} choice=once via=glasses outcome=via"]
    assert _answer(approval_id, "phone") == "accepted" and rig.resolved == [("sk-1", "once")]


@pytest.mark.parametrize("choice", ["once", "deny"])
def test_neither_choice_from_the_glasses_reaches_hermes(rig: Rig, choice: str) -> None:
    ask(rig)
    assert _answer(_id(rig), "glasses", choice) == "via" and rig.resolved == []


def test_a_second_phone_answer_is_unknown_and_hermes_is_resolved_once(rig: Rig) -> None:
    ask(rig)
    approval_id = _id(rig)
    assert _answer(approval_id, "phone") == "accepted"
    assert _answer(approval_id, "phone", "deny") == "unknown"
    assert rig.resolved == [("sk-1", "once")]


def test_an_answer_after_a_new_desk_is_unknown(rig: Rig) -> None:
    ask(rig)
    approval_id = _id(rig)
    rig.hub.desk = Desk(rig.hub.desk._ports)  # the plugin restarted: the cards are gone
    assert _answer(approval_id, "phone") == "unknown" and rig.resolved == []


def test_an_answer_past_expires_at_is_expired_and_resolves_nothing(rig: Rig) -> None:
    ask(rig)
    approval_id = _id(rig)
    expires = rig.hub.desk.card(approval_id).expires  # type: ignore[union-attr]
    rig.hub.desk._ports = dataclasses.replace(rig.hub.desk._ports, wall=lambda: expires)  # the clock reached it
    assert _answer(approval_id, "phone") == "expired" and rig.resolved == []


def test_a_device_without_the_lane_is_foreign_and_the_card_stays(rig: Rig) -> None:
    ask(rig)
    approval_id = _id(rig)
    assert _answer(approval_id, "phone", lanes=("work",)) == "foreign"
    assert rig.hub.desk.card(approval_id) is not None and rig.resolved == []
    assert _answer(approval_id, "phone") == "accepted"
