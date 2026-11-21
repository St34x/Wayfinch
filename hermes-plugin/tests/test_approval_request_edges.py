# SPDX-License-Identifier: Apache-2.0
"""QA edge and failure cases of the plugin ``approval.request`` builder and ``approval.response`` check: malformed
responses (refused by the real decoder before they reach the check), wrong and replayed ids, a choice outside the
allowlist handed to the check directly, oversize and hostile text, a missing profile, two cards at once, and an
answer after the expiry. Harness: ``approval_qa_rig`` (public API only)."""

from __future__ import annotations

import json
from collections.abc import Iterator
from typing import Any

import pytest
from approval_qa_rig import CHAT, OTHER_CHAT, SCHEMA, T0, QaRig, make_rig, prompt, reset, respond

from glasses.approval_request import Ask
from glasses.envelope import FrameRejected, decode

ULID = "01J8ZQ0000000000000000AAAA"
TS = "2026-11-07T04:00:00Z"
BAD_CATEGORIES = {"Cc", "Cf", "Cs", "Zl", "Zp"}


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> QaRig:
    return make_rig()


def raw_response(**body: Any) -> str:
    return json.dumps({"v": 1, "id": ULID, "type": "approval.response", "ts": TS, "body": body})


GOOD = {"approvalId": "appr-1", "choice": "once", "via": "glasses"}


# --- malformed approval.response: refused by the decoder, so it never reaches the check -----------------------------


def test_the_baseline_response_decodes() -> None:
    frame = decode(raw_response(**GOOD), SCHEMA)
    assert frame["type"] == "approval.response" and frame["body"]["choice"] == "once"  # type: ignore[typeddict-item]


@pytest.mark.parametrize(
    "mutation",
    [
        {"choice": "always"},
        {"choice": "session"},
        {"choice": ""},
        {"choice": "ONCE"},
        {"choice": None},
        {"choice": ["once"]},
        {"choice": 1},
        {"via": "root_side"},
        {"via": ""},
        {"via": None},
        {"approvalId": ""},
        {"approvalId": "appr 1"},
        {"approvalId": "appr-1\n"},
        {"approvalId": "a" * 129},
        {"approvalId": 7},
        {"approvalId": None},
        {"approvalId": ["appr-1"]},
        {"extra": "x"},
        {"reason": "because"},
    ],
)
def test_a_malformed_response_body_is_refused_by_the_decoder(mutation: dict[str, Any]) -> None:
    with pytest.raises(FrameRejected):
        decode(raw_response(**(GOOD | mutation)), SCHEMA)


@pytest.mark.parametrize("missing", ["approvalId", "choice", "via"])
def test_a_response_missing_a_field_is_refused_by_the_decoder(missing: str) -> None:
    body = {k: v for k, v in GOOD.items() if k != missing}
    with pytest.raises(FrameRejected):
        decode(raw_response(**body), SCHEMA)


def test_a_response_with_a_seq_or_an_unknown_envelope_key_is_refused() -> None:
    frame = json.loads(raw_response(**GOOD))
    for extra in ({"seq": 1}, {"nonce": "x"}):
        with pytest.raises(FrameRejected):
            decode(json.dumps(frame | extra), SCHEMA)


@pytest.mark.parametrize(
    "raw", ["", "null", "[]", '{"type":"approval.response"}', "{", '{"v":1,"type":"approval.response","body":7}']
)
def test_garbage_is_refused_by_the_decoder(raw: str) -> None:
    with pytest.raises(FrameRejected):
        decode(raw, SCHEMA)


def test_the_router_hands_a_decoded_response_to_the_check_and_resolves_hermes(rig: QaRig) -> None:
    """End to end through the real router ``on_frame`` (stand-in gateway modules, as the router tests do)."""
    import asyncio
    import importlib
    import sys
    from types import SimpleNamespace

    from test_adapter import ADAPTER_MODULE, ROUTER_MODULE, _fake_hermes_modules, _forget_adapter_modules, new_adapter

    prompt(rig)
    (approval_id,) = rig.ids()
    with pytest.MonkeyPatch.context() as mp:
        for name, module in _fake_hermes_modules().items():
            mp.setitem(sys.modules, name, module)
        for name in (ADAPTER_MODULE, ROUTER_MODULE):
            mp.delitem(sys.modules, name, raising=False)
        try:
            adapter = new_adapter(
                importlib.import_module(ADAPTER_MODULE), {"lanes": ["assistant"], "home_lane": "assistant"}
            )
            device = SimpleNamespace(device_id="0123456789abcdef", lanes=("assistant",))
            frame = decode(raw_response(approvalId=approval_id, choice="once", via="phone"), SCHEMA)
            asyncio.run(adapter.router.on_frame(device, frame))
            asyncio.run(adapter.router.on_frame(device, frame))  # the replay
        finally:
            _forget_adapter_modules()
    assert rig.resolved == [("sk-1", "once")]


# --- wrong id, replay, choice outside the allowlist handed to the check ------------------------------------------


@pytest.mark.parametrize(
    "wrong", ["", "appr-0", "APPR-1", " appr-1", "appr-1 ", "appr-1\n", "appr-11", "appr-", "-", "ａｐｐｒ-1"]
)
def test_a_wrong_id_resolves_nothing_and_the_real_card_stays_answerable(rig: QaRig, wrong: str) -> None:
    prompt(rig)
    assert rig.ids() == ["appr-1"]
    assert respond(wrong, "once") == "unknown"
    assert rig.resolved == []
    assert respond("appr-1", "once") == "accepted"


def test_the_id_of_another_sessions_card_answers_only_that_card(rig: QaRig) -> None:
    prompt(rig, "ls", session_key="sk-1")
    prompt(rig, "pwd", session_key="sk-2")
    ids = rig.ids()
    assert respond(ids[1], "once") == "accepted"
    assert rig.resolved == [("sk-2", "once")]  # the key of the card answered, not of the other one


def test_a_replay_after_a_close_by_hermes_is_a_no_op(rig: QaRig) -> None:
    prompt(rig)
    rig.fire(
        "post_approval_response",
        command="ls",
        session_key="sk-1",
        choice="once",
        decided_by="telegram",
        surface="gateway",
    )
    for choice in ("once", "deny"):
        assert respond("appr-1", choice) == "unknown"
    assert rig.resolved == []


def test_a_close_names_a_session_and_closes_only_its_cards(rig: QaRig) -> None:
    prompt(rig, "ls", session_key="sk-1")
    prompt(rig, "pwd", session_key="sk-2")
    rig.fire("post_approval_response", command="ls", session_key="sk-1", choice="deny", surface="gateway")
    assert respond("appr-1", "once") == "unknown"
    assert respond("appr-2", "once") == "accepted" and rig.resolved == [("sk-2", "once")]


@pytest.mark.parametrize(
    "kwargs", [{}, {"session_key": None}, {"session_key": 7}, {"session_key": ""}, {"session_key": ["sk-1"]}]
)
def test_a_close_without_a_usable_session_key_closes_nothing_and_does_not_raise(
    rig: QaRig, kwargs: dict[str, Any]
) -> None:
    prompt(rig)
    rig.fire("post_approval_response", choice="deny", **kwargs)
    assert respond("appr-1", "once") == "accepted"


@pytest.mark.parametrize(
    "choice", ["always", "session", "", "ONCE", "once ", "once\n", "approve", "yes", "all", "Deny"]
)
def test_a_choice_outside_the_allowlist_given_to_the_check_resolves_as_deny_never_as_itself(
    rig: QaRig, choice: str
) -> None:
    """The decoder refuses these first; the check must hold on its own as well (defence in depth)."""
    prompt(rig)
    respond("appr-1", choice)
    assert rig.resolved == [("sk-1", "deny")]
    assert all(pick in ("once", "deny") for _key, pick in rig.resolved)


def test_a_once_answer_for_a_request_that_offered_only_once_is_still_possible_but_deny_is_listed(rig: QaRig) -> None:
    rig.enqueue("ls", keys=("k",))  # T1.354c: bound to Hermes' pending entry at ask time
    body = rig.hub.desk.ask(CHAT, Ask("hermes", "gateway", "sk-1", "ls", ("once",), ("k",)))
    assert body["choices"] == ["deny", "once"]


# --- missing profile ----------------------------------------------------------------------------------------------


def test_a_session_without_any_profile_still_builds_and_omits_the_field(rig: QaRig) -> None:
    for key in [k for k in rig.env if "PROFILE" in k]:
        del rig.env[key]
    prompt(rig)
    (frame,) = rig.requests()
    assert "profile" not in frame["body"] and SCHEMA.is_valid(frame)


# --- two cards at once --------------------------------------------------------------------------------------------


def test_two_cards_of_different_sessions_are_independent(rig: QaRig) -> None:
    prompt(rig, "ls", session_key="sk-1")
    prompt(rig, "pwd", session_key="sk-2")
    a, b = rig.ids()
    assert a != b
    assert respond(a, "deny") == "accepted" and respond(b, "once") == "accepted"
    assert rig.resolved == [("sk-1", "deny"), ("sk-2", "once")]


def test_two_cards_of_two_lanes_go_to_their_own_lane(rig: QaRig) -> None:
    prompt(rig, "ls", session_key="sk-1")
    rig.env["HERMES_SESSION_CHAT_ID"] = OTHER_CHAT
    prompt(rig, "pwd", session_key="sk-2")
    assert [lane for lane, _build in rig.stored] == ["assistant", "work"]
    assert respond("appr-2", "once", lanes=("assistant",)) == "foreign"  # a device of the other lane
    assert respond("appr-2", "once", lanes=("work",)) == "accepted"


def test_two_prompts_of_one_session_show_one_card_at_a_time_each_bound_to_its_own_entry(rig: QaRig) -> None:
    """T1.354c: one live card per session; the second prompt is shown only after the first card closes. Each card
    carries the request id of its own Hermes entry, so an answer never resolves the session's oldest entry blindly
    (the FIFO review blocker this guards)."""
    prompt(rig, "first command")
    prompt(rig, "second command")
    assert rig.ids() == ["appr-1"]  # the second waits
    assert respond("appr-1", "once") == "accepted"
    assert rig.decided == [("first command", "once")]
    assert [e["command"] for e in rig.queue["sk-1"]] == ["second command"]
    first, second = rig.ids()
    assert first != second
    assert [f["body"]["summary"] for f in rig.requests()] == ["first command", "second command"]
    assert respond(second, "deny") == "accepted"
    assert rig.decided == [("first command", "once"), ("second command", "deny")] and rig.queue["sk-1"] == []


def test_hermes_closing_the_session_closes_its_live_card_and_shows_the_next(rig: QaRig) -> None:
    prompt(rig, "first command")
    prompt(rig, "second command")
    rig.fire("post_approval_response", command="first command", session_key="sk-1", choice="deny", surface="gateway")
    first, second = rig.ids()  # no pattern keys: every card of the session closed; the queued one is shown next
    assert respond(first, "once") == "unknown" and rig.resolved == []
    assert rig.card_states() == [{"approvalId": first, "state": "answered_elsewhere"}]
    assert rig.requests()[1]["body"]["summary"] == "second command"


# --- the expiry ---------------------------------------------------------------------------------------------------


def test_an_answer_before_the_expiry_is_accepted_and_at_or_after_it_is_refused(rig: QaRig) -> None:
    prompt(rig, "ls", session_key="sk-1")
    prompt(rig, "pwd", session_key="sk-2")
    prompt(rig, "id", session_key="sk-3")
    rig.now[0] = T0 + 119.999  # TTL 120 s (T1.354c)
    assert respond("appr-1", "once") == "accepted"
    rig.now[0] = T0 + 120.0
    assert respond("appr-2", "once") == "expired"
    rig.now[0] = T0 + 10_000
    assert respond("appr-3", "deny") == "expired"  # even deny after the expiry: Hermes has already timed out
    assert rig.resolved == [("sk-1", "once")]


def test_an_expired_card_is_dropped_so_a_replay_is_unknown(rig: QaRig) -> None:
    prompt(rig)
    rig.now[0] = T0 + 301
    assert respond("appr-1", "once") == "expired"
    rig.now[0] = T0
    assert respond("appr-1", "once") == "unknown"
    assert rig.resolved == []


def test_a_clock_that_goes_backwards_does_not_extend_a_card_beyond_its_stamp(rig: QaRig) -> None:
    prompt(rig)
    (frame,) = rig.requests()
    assert frame["body"]["expiresAt"] == "2026-10-26T07:35:20Z"
    rig.now[0] = T0 - 3_600
    assert respond("appr-1", "once") == "accepted"  # documented: the wall clock is trusted (no monotonic floor)


def test_hermes_timeout_closes_the_card(rig: QaRig) -> None:
    prompt(rig)
    rig.fire("post_approval_response", command="ls", session_key="sk-1", choice="timeout", surface="gateway")
    assert respond("appr-1", "once") == "unknown" and rig.resolved == []
