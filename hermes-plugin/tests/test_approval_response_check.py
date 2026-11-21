# SPDX-License-Identifier: Apache-2.0
"""T1.354b: the hook call site, ``forText`` from the plugin's own ``msg.in``, the ``approval.response`` check and the
audit line, through ``glasses.status_wiring`` on a fake loop. SAT-GS-354-01 (call site), -03, -06, -09, -12; the
guarantee that an answer resolves Hermes' gateway approval only with an offered choice, never anything else.
"""

from __future__ import annotations

import dataclasses
import logging
from collections.abc import Iterator

import pytest
from approval_rig import CHAT, MARKER, Rig, ask, make_rig, reset, turn

from glasses import status_wiring


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> Rig:
    return make_rig()


def answer(rig: Rig, choice: str, lanes: tuple[str, ...] = ("assistant",), approval_id: str | None = None) -> str:
    approval_id = approval_id or rig.requests()[-1]["body"]["approvalId"]
    return status_wiring.answer(lanes, {"approvalId": approval_id, "choice": choice, "via": "phone"})  # type: ignore[typeddict-item]


def test_the_hook_stores_one_sequenced_request_for_the_lane(rig: Rig) -> None:
    ask(rig)
    assert [lane for lane, _b in rig.stored] == ["assistant"]
    frame = rig.requests()[0]
    assert frame["type"] == "approval.request" and frame["seq"] == 7
    assert frame["body"]["summary"] == "make test" and frame["body"]["choices"] == ["deny", "once"]
    assert rig.hub._limiter.current(CHAT) == "approval"


@pytest.mark.parametrize(
    ("platform", "chat_id"), [("telegram", CHAT), ("glasses", "glasses:unknown"), ("", ""), ("cron", CHAT)]
)
def test_no_request_outside_a_configured_glasses_session(rig: Rig, platform: str, chat_id: str) -> None:
    """SAT-GS-354-01 call site; planted: drop the session filter in ``_hop`` -> stored -> red."""
    rig.env.update(HERMES_SESSION_PLATFORM=platform, HERMES_SESSION_CHAT_ID=chat_id)
    ask(rig)
    assert rig.stored == []


@pytest.mark.parametrize("surface", ["smart", "cli", "mcp-trust/srv", "vault-payment", "root_side", "notify"])
def test_a_non_gateway_surface_never_reaches_the_link(rig: Rig, surface: str, caplog: pytest.LogCaptureFixture) -> None:
    """SAT-GS-354-01 call site: only a Hermes gateway prompt becomes a card; refused by code only."""
    caplog.set_level(logging.INFO, logger="glasses.status_wiring")
    rig.fire("pre_approval_request", command=MARKER, surface=surface, session_key="sk")
    assert rig.stored == []
    assert "not built (surface)" in caplog.text and MARKER not in caplog.text


def test_for_text_comes_only_from_the_msg_in_that_started_the_turn(rig: Rig) -> None:
    """SAT-GS-354-06; planted: take the chat's last noted text whatever started the turn -> red."""
    status_wiring.note_msg_in(CHAT, "m1", "run the tests")
    turn("turn_start", "m1")
    ask(rig, session_key="s0")  # one session per prompt: one live card per session (T1.354c)
    assert rig.requests()[-1]["body"]["forText"] == "run the tests"
    turn("turn_end")
    ask(rig, session_key="s1")  # after the turn: none
    status_wiring.note_msg_in(CHAT, "m2", "own text")
    turn("turn_start", "cron-or-handoff-id")  # a turn our msg.in did not start (cron run, agent hand-off)
    ask(rig, session_key="s2")
    status_wiring.note_msg_in("glasses:work", "m3", "other lane text")
    turn("turn_start", "m3")  # the id was noted for another chat
    ask(rig, session_key="s3")
    turn("turn_start", None)  # another platform's event carries no id of ours
    ask(rig, session_key="s4")
    assert ["forText" in frame["body"] for frame in rig.requests()] == [True, False, False, False, False]


def test_an_offered_answer_resolves_hermes_once_and_a_second_answer_is_a_no_op(rig: Rig) -> None:
    ask(rig)
    assert answer(rig, "once") == "accepted"
    assert answer(rig, "once") == "unknown"
    assert answer(rig, "deny") == "unknown"
    assert rig.resolved == [("sk-1", "once")]


def test_an_unoffered_choice_is_resolved_as_deny(rig: Rig) -> None:
    """SAT-GS-354-03: ``once`` for a deny-only request; planted: pass the asked choice to Hermes -> red."""
    ask(rig)
    approval_id = rig.requests()[-1]["body"]["approvalId"]
    desk = rig.hub.desk
    desk._pending[approval_id] = dataclasses.replace(desk._pending[approval_id], choices=("deny",), expires=9e12)
    assert answer(rig, "once", approval_id=approval_id) == "unoffered_denied"
    assert rig.resolved == [("sk-1", "deny")]


def test_unknown_foreign_and_expired_answers_never_resolve(rig: Rig) -> None:
    """SAT-GS-354-03 (unknown id, a device without the lane) and expiry; planted: skip the lane check -> red."""
    ask(rig)
    assert answer(rig, "once", approval_id="appr-never-issued") == "unknown"
    assert answer(rig, "once", lanes=("work",)) == "foreign"
    desk = rig.hub.desk
    desk._ports = dataclasses.replace(desk._ports, wall=lambda: 1e13)
    assert answer(rig, "once") == "expired"
    assert rig.resolved == []


def test_the_audit_line_names_id_choice_via_and_never_the_texts(rig: Rig, caplog: pytest.LogCaptureFixture) -> None:
    """SAT-GS-354-12; planted: log the summary or forText -> red."""
    caplog.set_level(logging.INFO, logger="glasses.approval_request")
    status_wiring.note_msg_in(CHAT, "m1", f"say {MARKER}-for")
    turn("turn_start", "m1")
    ask(rig, command=f"echo {MARKER}-cmd")
    approval_id = rig.requests()[-1]["body"]["approvalId"]
    answer(rig, "deny")
    answer(rig, "once", approval_id="forged-id")
    lines = [r.getMessage() for r in caplog.records if r.name == "glasses.approval_request"]
    assert lines == [
        f"glasses approval answer: id={approval_id} choice=deny via=phone outcome=accepted",
        "glasses approval answer: id=- choice=once via=phone outcome=unknown",
    ]
    assert MARKER not in caplog.text


def test_no_frame_on_the_hermes_link_carries_agent_or_root_side_text(rig: Rig) -> None:
    """SAT-GS-354-09 scrub over every frame sent; planted: copy ``description``/``reason`` into ``detail`` -> red."""
    turn("turn_start", "m0")
    ask(rig, description=MARKER, reason=MARKER, preview=MARKER, pattern_key=MARKER)
    rig.fire("pre_approval_request", command=MARKER, surface="root_side", session_key="sk", reason=MARKER)
    rig.fire("pre_approval_request", command=MARKER, surface="notify", session_key="sk", preview=MARKER)
    rig.fire("post_approval_response", command=MARKER, choice="deny", reason=MARKER)
    turn("turn_end")
    frames = rig.every_frame()
    assert frames and all(MARKER not in text for text in frames)


def test_an_answer_given_elsewhere_closes_the_card_so_a_later_glasses_answer_is_a_no_op(rig: Rig) -> None:
    """A card whose approval was decided elsewhere never answers another entry; planted: ``Desk.close`` keeps the
    entry -> the glasses answer reaches the resolver -> red. The next queued ``make test`` is a fresh entry."""
    ask(rig)
    rig.resolve("sk-1", "deny", rig.queue["sk-1"][0]["request_id"])  # Telegram's /deny of this entry
    rig.decided.clear()
    rig.resolved.clear()
    rig.enqueue("make test")  # an identical later prompt whose own card has not been built yet
    rig.fire(
        "post_approval_response",
        command="make test",
        pattern_keys=["tests"],
        session_key="sk-1",
        choice="deny",
        surface="gateway",
    )
    assert answer(rig, "once") == "unknown"
    assert rig.resolved == [] and rig.hub._limiter.current(CHAT) == "tool"


def test_without_a_bound_hub_an_answer_is_unknown_and_resolves_nothing() -> None:
    resolved: list[object] = []
    status_wiring.set_resolver(lambda *args: resolved.append(args))
    assert status_wiring.answer(("assistant",), {"approvalId": "a", "choice": "once", "via": "phone"}) == "unknown"  # type: ignore[typeddict-item]
    assert resolved == []
