# SPDX-License-Identifier: Apache-2.0
"""QA oracle for the plugin ``approval.request`` builder and the ``approval.response`` check.

The expected values below are written from the task text (T1.354b Covers and Acceptance) and the SEC delta rows
SAT-GS-354-01..09 and -12 (threat-model delta, section 8), not derived from the Developer's code or tests. The
harness is ``approval_qa_rig`` (public API only).
"""

from __future__ import annotations

import json
import logging
from collections.abc import Iterator
from typing import Any

import pytest
from approval_qa_rig import (
    ALLOWED_KEYS,
    CHAT,
    MARKER,
    OTHER_CHAT,
    SCHEMA,
    QaRig,
    make_rig,
    prompt,
    reset,
    respond,
    turn,
)

from glasses import status_wiring
from glasses.approval_request import Ask, BuildRefused
from glasses.envelope_encode import EncodeRefused, encode

FORBIDDEN_IN_SUMMARY = (
    "\n",
    "\r",
    "\u202e",
    "\u202d",
    "\u2066",
    "\u2069",
    "\u200b",
    "\u200d",
    "\ufeff",
    "\x85",
    "\x9b",
)
GLYPHS = ("▶", "▷", "━", "◆")


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> QaRig:
    return make_rig()


def hermes_ask(command: str = "ls", offered: tuple[str, ...] = ("once", "session", "always", "deny")) -> Ask:
    return Ask("hermes", "gateway", "sk-1", command, offered, ("k",))  # the Ask carries the pattern keys


# --- Goal: allowlist, source hermes only, schema-valid ------------------------------------------------------------


def test_the_request_is_a_schema_valid_frame_with_only_the_fillable_allowlist_fields(rig: QaRig) -> None:
    status_wiring.note_msg_in(CHAT, "m1", "please run the tests")
    turn("turn_start", "m1")
    prompt(rig, "make test")
    assert [lane for lane, _build in rig.stored] == ["assistant"]  # stored for the lane of the chat, nothing sent live
    (frame,) = rig.requests()
    assert SCHEMA.is_valid(frame) and frame["type"] == "approval.request" and frame["seq"] == 1
    body = frame["body"]
    assert set(body) <= ALLOWED_KEYS
    assert set(body) == {"approvalId", "source", "summary", "choices", "requestedAt", "expiresAt", "forText"}
    assert body["source"] == "hermes" and body["summary"] == "make test" and body["forText"] == "please run the tests"
    assert body["choices"] == ["deny", "once"]
    assert (
        body["requestedAt"] == "2026-10-26T07:33:20Z" and body["expiresAt"] == "2026-10-26T07:35:20Z"
    )  # TTL 120 s (T1.354c, SEC I7)


def test_the_stored_builder_stamps_the_seq_of_each_device(rig: QaRig) -> None:
    prompt(rig)
    build = rig.stored[0][1]
    assert [json.loads(build("d1", n))["seq"] for n in (5, 6)] == [5, 6]


@pytest.mark.parametrize("source", ["root_side", "rule_of_two", "notify", "phone_skill", "", "Hermes", "HERMES"])
def test_a_source_other_than_hermes_is_never_built_and_nothing_is_stored(rig: QaRig, source: str) -> None:
    """SAT-GS-354-01 builder half."""
    with pytest.raises(BuildRefused):
        rig.hub.desk.ask(CHAT, Ask(source, "gateway", "sk-1", "ls"))
    assert rig.stored == []


@pytest.mark.parametrize("source", ["root_side", "rule_of_two", "notify", "phone_skill", ""])
def test_a_body_relabelled_to_another_source_is_refused_by_the_encoder(rig: QaRig, source: str) -> None:
    """SAT-GS-354-01 encoder half."""
    prompt(rig)
    frame = rig.requests()[0]
    frame["body"]["source"] = source
    with pytest.raises(EncodeRefused):
        encode(frame, SCHEMA)


@pytest.mark.parametrize("claimed", ["root_side", "notify", "rule_of_two", "phone_skill"])
def test_hermes_hook_kwargs_cannot_choose_the_source(rig: QaRig, claimed: str) -> None:
    """SAT-GS-354-01 call site: the hook is Hermes'; a kwarg ``source`` is not read."""
    prompt(rig, "ls", source=claimed, kind=claimed, origin=claimed)
    (frame,) = rig.requests()
    assert frame["body"]["source"] == "hermes" and claimed not in json.dumps(frame["body"])


@pytest.mark.parametrize(
    "surface", ["smart", "cli", "mcp-trust/x", "vault-payment", "root_side", "notify", "", "GATEWAY"]
)
def test_only_the_gateway_surface_becomes_a_card(rig: QaRig, surface: str) -> None:
    """SAT-GS-354-01 call site / SAT-GS-354-02 (approval settings ``off`` / smart prompt no gateway card)."""
    rig.fire("pre_approval_request", command="ls", surface=surface, session_key="sk-1")
    assert rig.stored == []


@pytest.mark.parametrize(
    ("platform", "chat_id"),
    [("telegram", CHAT), ("glasses", "glasses:nolane"), ("", ""), ("cron", CHAT), ("glasses", "telegram:assistant")],
)
def test_no_card_for_a_session_that_is_not_a_glasses_lane(rig: QaRig, platform: str, chat_id: str) -> None:
    rig.env.update(HERMES_SESSION_PLATFORM=platform, HERMES_SESSION_CHAT_ID=chat_id)
    prompt(rig)
    assert rig.stored == []


def test_no_card_without_a_bound_hub() -> None:
    reset()
    status_wiring.CALLBACKS["pre_approval_request"](command="ls", surface="gateway", session_key="sk")  # no raise


# --- SAT-GS-354-02 / -04: choice filter ---------------------------------------------------------------------------

CHOICE_TABLE: list[tuple[tuple[str, ...], list[str]]] = [
    (("once", "session", "always", "deny"), ["deny", "once"]),
    (("session", "always", "deny"), ["deny"]),
    (("always",), ["deny"]),
    (("session",), ["deny"]),
    (("deny",), ["deny"]),
    (("once",), ["deny", "once"]),
    (("deny", "once"), ["deny", "once"]),
    ((), ["deny"]),
    (("ONCE", "Always"), ["deny"]),
    (("approve",), ["deny"]),
]


@pytest.mark.parametrize(("offered", "expected"), CHOICE_TABLE)
def test_choices_are_deny_first_never_session_or_always(
    rig: QaRig, offered: tuple[str, ...], expected: list[str]
) -> None:
    rig.enqueue("ls", keys=("k",))  # T1.354c: the card binds Hermes' pending entry at ask time
    body = rig.hub.desk.ask(CHAT, hermes_ask(offered=offered))
    assert body["choices"] == expected
    assert SCHEMA.is_valid({
        "v": 1,
        "id": "01J8ZQ00000000000000000001",
        "type": "approval.request",
        "ts": "2026-11-07T04:00:00Z",
        "seq": 1,
        "body": body,
    })
    assert "always" not in json.dumps(body) and "session" not in json.dumps(body)


@pytest.mark.parametrize("bad", [["once"], ["always"], ["deny", "always"], ["session", "deny"], [], ["deny", "deny"]])
def test_the_encoder_refuses_a_request_without_deny_or_with_always_session(rig: QaRig, bad: list[str]) -> None:
    """SAT-GS-354-04 / -02 encoder half."""
    prompt(rig)
    frame = rig.requests()[0]
    frame["body"]["choices"] = bad
    with pytest.raises(EncodeRefused):
        encode(frame, SCHEMA)


# --- SAT-GS-354-03: the response check ----------------------------------------------------------------------------


def test_an_unoffered_once_is_resolved_as_deny_never_as_once(rig: QaRig, caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.INFO, logger="glasses.approval_request")
    rig.enqueue("ls", "sk-1", ("k",))  # the answer needs the card's own Hermes entry (matched by request id)
    body = rig.hub.desk.ask(CHAT, hermes_ask(offered=("deny",)))
    assert body["choices"] == ["deny"]
    assert respond(body["approvalId"], "once") == "unoffered_denied"
    assert rig.resolved == [("sk-1", "deny")]
    assert "outcome=unoffered_denied" in caplog.text


def test_deny_is_always_accepted_while_the_request_is_live(rig: QaRig) -> None:
    rig.enqueue("ls", "sk-1", ("k",))
    rig.enqueue("ls", "sk-2", ("k",))
    once_too = rig.hub.desk.ask(CHAT, hermes_ask(offered=("once", "deny")))
    deny_only = rig.hub.desk.ask(CHAT, Ask("hermes", "gateway", "sk-2", "ls", ("deny",), ("k",)))
    assert respond(once_too["approvalId"], "deny") == "accepted"
    assert respond(deny_only["approvalId"], "deny") == "accepted"
    assert rig.resolved == [("sk-1", "deny"), ("sk-2", "deny")]


def test_an_offered_once_resolves_hermes_once_with_once(rig: QaRig) -> None:
    prompt(rig)
    (approval_id,) = rig.ids()
    assert respond(approval_id, "once") == "accepted"
    assert rig.resolved == [("sk-1", "once")]


def test_an_unknown_approval_id_is_a_no_op(rig: QaRig, caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.INFO, logger="glasses.approval_request")
    prompt(rig)
    assert respond("appr-never-issued", "once") == "unknown"
    assert rig.resolved == []
    assert "appr-never-issued" not in caplog.text  # an id we never issued is not echoed


def test_a_second_answer_is_a_no_op(rig: QaRig) -> None:
    prompt(rig)
    (approval_id,) = rig.ids()
    assert respond(approval_id, "once") == "accepted"
    assert respond(approval_id, "once") == "unknown" and respond(approval_id, "deny") == "unknown"
    assert rig.resolved == [("sk-1", "once")]


def test_an_answer_from_a_device_without_the_lane_is_refused_and_the_card_stays_answerable(rig: QaRig) -> None:
    prompt(rig)
    (approval_id,) = rig.ids()
    assert respond(approval_id, "once", lanes=("work",)) == "foreign"
    assert rig.resolved == []
    assert respond(approval_id, "once", lanes=("assistant",)) == "accepted"


# --- SAT-GS-354-05, -08, -09: no extra data -----------------------------------------------------------------------


def test_extra_hermes_keys_never_reach_a_frame(rig: QaRig) -> None:
    """SAT-GS-354-05."""
    extras = {k: MARKER for k in ("reason", "env", "argv_full", "description", "preview", "cwd", "detail", "tool")}
    prompt(rig, "ls", pattern_key=MARKER, pattern_keys=[MARKER], request_id=MARKER, **extras)
    (frame,) = rig.requests()
    assert set(frame["body"]) <= ALLOWED_KEYS and MARKER not in json.dumps(frame)
    assert {"cwd", "detail", "tool"}.isdisjoint(frame["body"])


@pytest.mark.parametrize("profile", ["2work", "RootSide", "root_side", "a" * 64, "röot_side", "ok_name"])
def test_profile_is_never_serialised(rig: QaRig, profile: str) -> None:
    """SAT-GS-354-08 and the 2026-11-06 decision (the builder omits ``profile``)."""
    rig.env["HERMES_SESSION_PROFILE"] = profile
    rig.env["HERMES_PROFILE"] = profile
    prompt(rig, "ls", profile=profile, hermes_profile=profile)
    (frame,) = rig.requests()
    assert "profile" not in frame["body"] and profile not in json.dumps(frame)


def test_no_frame_on_the_link_contains_agent_or_root_side_text(rig: QaRig) -> None:
    """SAT-GS-354-09: scrub over every frame sent and stored."""
    turn("turn_start", "m0")
    prompt(rig, "ls", description=MARKER, reason=MARKER, preview=MARKER, pattern_key=MARKER)
    rig.fire(
        "pre_approval_request", command=MARKER, surface="root_side", session_key="sk", reason=MARKER, preview=MARKER
    )
    rig.fire("pre_approval_request", command=MARKER, surface="notify", session_key="sk", reason=MARKER)
    rig.fire("pre_approval_request", command=MARKER, surface="rule_of_two", session_key="sk", preview=MARKER)
    rig.fire("post_approval_response", command=MARKER, session_key="sk-1", choice="deny", reason=MARKER)
    turn("turn_end")
    frames = rig.every_frame()
    assert frames and all(MARKER not in text for text in frames)


# --- forText ------------------------------------------------------------------------------------------------------


def test_for_text_is_present_only_for_the_device_msg_in_that_started_the_turn(rig: QaRig) -> None:
    """SAT-GS-354-06: own ``msg.in`` yes; after the turn, a cron run, a hand-off, another platform, another chat: no."""
    status_wiring.note_msg_in(CHAT, "m1", "run the tests")
    turn("turn_start", "m1")
    # one session per prompt: T1.354c shows a session's next card only after its live one closes
    prompt(rig, session_key="s0")  # 0: own msg.in
    turn("turn_end")
    prompt(rig, session_key="s1")  # 1: after the turn
    turn("turn_start", "cron-job-9")  # 2: a run no msg.in of ours started
    prompt(rig, session_key="s2")
    status_wiring.note_msg_in(CHAT, "m2", "an earlier text")
    turn("turn_start", "handoff-42")  # 3: agent hand-off; an earlier msg.in text of the chat must not leak in
    prompt(rig, session_key="s3")
    status_wiring.note_msg_in(OTHER_CHAT, "m3", "text of the other lane")
    turn("turn_start", "m3")  # 4: the id belongs to another chat
    prompt(rig, session_key="s4")
    turn("turn_start", None)  # 5: another platform's event has no id of ours
    prompt(rig, session_key="s5")
    assert ["forText" in f["body"] for f in rig.requests()] == [True, False, False, False, False, False]
    assert rig.requests()[0]["body"]["forText"] == "run the tests"


def test_for_text_never_comes_from_the_agent(rig: QaRig) -> None:
    turn("turn_start", "m-unknown")
    prompt(rig, "ls", for_text=MARKER, forText=MARKER, user_text=MARKER, task=MARKER)
    assert "forText" not in rig.requests()[0]["body"] and MARKER not in json.dumps(rig.requests())


# --- SAT-GS-354-07: summary filter --------------------------------------------------------------------------------

HOSTILE = "make\ntest\r\u202e\u200b\x85\x9b   a  ▶ ▷ ━ ◆ \u2066z\u2069\ufeff\u00ad\ud800 ｍａｋｅ"


def test_a_hostile_command_becomes_one_clean_line(rig: QaRig) -> None:
    prompt(rig, HOSTILE)
    summary = rig.requests()[0]["body"]["summary"]
    for bad in (*FORBIDDEN_IN_SUMMARY, *GLYPHS, "  ", "\u00ad", "\ud800"):
        assert bad not in summary
    assert summary == summary.strip() and summary.startswith("make test") and summary.endswith("make")
    assert "ｍ" not in summary  # NFKC folded


def test_whitespace_runs_and_line_breaks_collapse_to_single_spaces(rig: QaRig) -> None:
    prompt(rig, "  echo\thi\r\nthere\u2028now\u2029 end  ")
    assert rig.requests()[0]["body"]["summary"] == "echo hi there now end"


def test_a_summary_of_exactly_300_bytes_is_kept_and_301_is_cut_with_the_marker(rig: QaRig) -> None:
    prompt(rig, "x" * 300)
    prompt(rig, "x" * 301, session_key="sk-2")  # own session: one live card per session (T1.354c)
    exact, over = (f["body"]["summary"] for f in rig.requests())
    assert exact == "x" * 300
    assert over.endswith("…") and len(over.encode()) <= 300 and over.startswith("x" * 290)


@pytest.mark.parametrize("command", ["é" * 400, "漢" * 200, "😀" * 150, "a" + "😀" * 149 + "b", "ж" * 151])
def test_a_multibyte_summary_is_cut_on_a_character_boundary_within_300_bytes(rig: QaRig, command: str) -> None:
    prompt(rig, command)
    summary = rig.requests()[0]["body"]["summary"]
    assert len(summary.encode("utf-8")) <= 300 and summary.endswith("…")
    summary.encode("utf-8")  # strict: no lone surrogate from a cut inside a pair


def test_a_command_of_nothing_displayable_builds_no_card(rig: QaRig, caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.INFO)
    for command in ("", " ", "\n\t\r", "\u200b\u202e\ufeff", "\x00\x1f\x7f", "\ud800"):
        prompt(rig, command)
    assert rig.stored == []


def test_for_text_passes_the_same_filter_and_the_200_byte_cut(rig: QaRig) -> None:
    status_wiring.note_msg_in(CHAT, "m1", "run \u202etests\nnow ▶ ◆ " + "ж" * 150)
    turn("turn_start", "m1")
    prompt(rig)
    text = rig.requests()[0]["body"]["forText"]
    assert text.startswith("run tests now") and text.endswith("…") and len(text.encode()) <= 200
    for bad in (*FORBIDDEN_IN_SUMMARY, *GLYPHS):
        assert bad not in text


# --- SAT-GS-354-12: audit -----------------------------------------------------------------------------------------


def test_the_audit_line_has_id_choice_via_and_never_the_summary_or_for_text(
    rig: QaRig, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.DEBUG)
    status_wiring.note_msg_in(CHAT, "m1", f"{MARKER}-for")
    turn("turn_start", "m1")
    prompt(rig, f"echo {MARKER}-cmd")
    (approval_id,) = rig.ids()
    respond(approval_id, "deny", via="phone")
    respond("forged-id", "once")
    audit: list[Any] = [r.getMessage() for r in caplog.records if r.name == "glasses.approval_request"]
    assert audit == [
        f"glasses approval answer: id={approval_id} choice=deny via=phone outcome=accepted",
        "glasses approval answer: id=- choice=once via=phone outcome=unknown",
    ]
    assert MARKER not in caplog.text
