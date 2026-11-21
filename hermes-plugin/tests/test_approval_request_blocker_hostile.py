# SPDX-License-Identifier: Apache-2.0
"""T1.354b second QA pass, part 2 (hostile answers, no leaks, seeded interleavings): acceptance tests from the shared
review blocker text (the answer resolved the session's oldest Hermes approval), not from the Developer's tests: a
glasses answer approves exactly the Hermes entry its card showed, never the session's oldest.

The rig's Hermes queue is the QA one (``approval_qa_rig``) and behaves as pinned: ``resolve_gateway_approval`` with a
``request_id`` takes that entry, with a falsy id the FIFO head. Every assertion names the command that Hermes decided
(``rig.decided``) so a fallback to the head shows up as the wrong command being approved.
"""

from __future__ import annotations

import logging
import random
from collections.abc import Iterator

import pytest
from approval_qa_rig import CONSENT, MARKER, T0, QaRig, make_rig, mcp_consent, prompt, queued, reset, respond

AUDIT = "glasses.approval_request"


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> QaRig:
    return make_rig()


# --- Scenario 8: hostile answers ----------------------------------------------------------------------------------


@pytest.mark.parametrize("forged", ["rq-1", "rq-2", "appr-0", "appr-99", "", " appr-1", "APPR-1", "appr-1\n", "-"])
def test_a_forged_approval_id_resolves_nothing_and_is_not_echoed(
    rig: QaRig, forged: str, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.INFO, logger=AUDIT)
    mcp_consent(rig)
    prompt(rig, "ls")
    assert respond(forged, "once") == "unknown"
    assert rig.calls == [] and rig.decided == []
    assert [r.getMessage() for r in caplog.records if r.name == AUDIT] == [
        "glasses approval answer: id=- choice=once via=phone outcome=unknown"
    ]


@pytest.mark.parametrize(
    "choice", ["always", "session", "ONCE", "once ", "once\nid=appr-9 outcome=accepted", "", "all"]
)
def test_a_choice_outside_the_offered_set_is_denied_never_approved(
    rig: QaRig, choice: str, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.INFO, logger=AUDIT)
    mcp_consent(rig)
    prompt(rig, "ls")
    assert respond("appr-1", choice) == "unoffered_denied"
    assert rig.decided == [("ls", "deny")] and queued(rig) == [CONSENT]
    assert all(pick in ("once", "deny") for _key, pick, _id in rig.calls)
    (line,) = [r.getMessage() for r in caplog.records if r.name == AUDIT]
    assert "outcome=unoffered_denied" in line and "\n" not in line.split(" choice=")[0]


def test_a_foreign_lane_device_cannot_answer_and_the_card_stays_answerable(rig: QaRig) -> None:
    prompt(rig, "ls")
    assert respond("appr-1", "once", lanes=("work",)) == "foreign"
    assert rig.calls == [] and queued(rig) == ["ls"]
    assert respond("appr-1", "once", lanes=("assistant",)) == "accepted"


def test_an_expired_card_never_reaches_hermes(rig: QaRig) -> None:
    prompt(rig, "ls")
    rig.now[0] = T0 + 300
    assert respond("appr-1", "once") == "expired"
    assert rig.calls == [] and queued(rig) == ["ls"]


def test_a_card_cannot_be_answered_through_another_cards_id_for_the_same_command_text(rig: QaRig) -> None:
    prompt(rig, "ls", "sk-1")
    prompt(rig, "pwd", "sk-1")
    assert rig.ids() == ["appr-1"]  # T1.354c: pwd waits until the ls card closes
    assert respond("appr-2", "once") == "unknown" and rig.decided == []  # an id not issued yet answers nothing
    assert respond("appr-1", "once") == "accepted" and rig.decided == [("ls", "once")]
    assert respond("appr-2", "once") == "accepted"
    assert rig.decided == [("ls", "once"), ("pwd", "once")]
    assert respond("appr-2", "once") == "unknown" and rig.decided == [("ls", "once"), ("pwd", "once")]


def test_no_resolve_call_ever_lacks_a_request_id(rig: QaRig) -> None:
    mcp_consent(rig)
    for command in ("a", "b", "c"):
        prompt(rig, command)
    rig.queue["sk-1"].pop(2)  # b decided elsewhere before its card was shown: it binds nothing, no card, no id
    assert respond("appr-1", "once") == "accepted"
    assert [f["body"]["summary"] for f in rig.requests()] == ["a", "c"]
    rig.queue["sk-1"].pop(1)  # c decided elsewhere while its card is live (its post hook not hopped yet)
    outcomes = [respond(f"appr-{n}", choice) for n, choice in ((2, "always"), (9, "once"))]
    assert outcomes == ["gone", "unknown"]
    assert rig.calls and all(call[2] for call in rig.calls)
    assert queued(rig) == [CONSENT]


# --- Scenario 9: the request id and pattern keys never reach the device -------------------------------------------


def test_request_id_pattern_keys_and_hermes_text_never_appear_in_any_frame(rig: QaRig) -> None:
    entry = mcp_consent(rig)
    ls = prompt(rig, "ls", pattern_keys=["PKEY-LEAK-7"], description=MARKER, reason=MARKER, request_id="rq-hook-9")
    frames = "\n".join(rig.every_frame())
    for secret in (
        entry["request_id"],
        ls["request_id"],
        "rq-hook-9",
        "PKEY-LEAK-7",
        "mcp_elicitation",
        MARKER,
        CONSENT,
    ):
        assert str(secret) not in frames
    (request,) = rig.requests()
    assert set(request["body"]) <= {"approvalId", "source", "summary", "choices", "requestedAt", "expiresAt", "forText"}
    assert request["body"]["approvalId"] == "appr-1"


def test_the_audit_lines_carry_no_request_id_command_or_pattern_key(
    rig: QaRig, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.DEBUG)
    entry = prompt(rig, "ls -la SECRET-ARG", pattern_keys=["PKEY-LEAK-7"])
    respond("appr-1", "once")
    prompt(rig, "other SECRET-ARG")
    respond("appr-2", "always")
    text = caplog.text
    for secret in (entry["request_id"], "SECRET-ARG", "PKEY-LEAK-7", "ls -la"):
        assert secret not in text


# --- Seeded interleavings: every answer decides exactly its own command -------------------------------------------


@pytest.mark.parametrize("seed", range(25))
def test_random_interleavings_decide_only_the_answered_commands(seed: int) -> None:
    """T1.354c: one live card per session; each step answers the live card or first lets another surface take a
    random pending entry (no post hook yet). Every answer decides exactly its card's command or nothing."""
    rng = random.Random(seed)  # noqa: S311 - a seeded interleaving, not a secret
    rig = make_rig()
    try:
        names = [f"cmd-{i % 4}" for i in range(rng.randint(2, 7))]  # duplicates on purpose
        if rng.random() < 0.5:
            mcp_consent(rig)
        for name in names:
            prompt(rig, name)
        answered: set[str] = set()
        while live := [i for i in rig.ids() if i not in answered]:
            assert len(live) == 1  # never two live cards of one session
            approval_id = live[0]
            summary = rig.requests()[rig.ids().index(approval_id)]["body"]["summary"]
            others = [e for e in rig.queue.get("sk-1", []) if e["command"] != CONSENT]
            if others and rng.random() < 0.3:
                rig.queue["sk-1"].remove(rng.choice(others))  # decided elsewhere
            choice = rng.choice(["once", "deny"])
            before = len(rig.decided)
            outcome = respond(approval_id, choice)
            answered.add(approval_id)
            if outcome == "accepted":
                assert rig.decided[before:] == [(summary, choice)]
            else:
                assert outcome == "gone" and len(rig.decided) == before
        assert len(rig.ids()) <= len(names)
        assert all(call[2] for call in rig.calls)
        assert CONSENT in queued(rig) or all(c != CONSENT for c, _ in rig.decided)
        assert all(command != CONSENT for command, _pick in rig.decided)
    finally:
        reset()
