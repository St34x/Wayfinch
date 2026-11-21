# SPDX-License-Identifier: Apache-2.0
"""One live approval card per session: edge cases around the card life cycle (bursts, expiry, answers racing other
surfaces, closed sessions, forged / replayed / malformed answers, consent surfaces that never get a card).

The oracle is Hermes' queue in the rig (``rig.queue`` / ``rig.decided``): what a tap resolves, and what it never
touches. Cards are asked through the real hooks and answered through ``status_wiring.answer`` as the router does."""

from __future__ import annotations

import json
import logging
from collections.abc import Iterator
from typing import Any, cast

import pytest
from approval_rig import SCHEMA, Rig, make_rig, reset

from glasses import status_wiring
from glasses.approval_cards import MAX_WAITING
from glasses.approval_request import MAX_PENDING, Desk, DeskPorts
from glasses.envelope import FrameRejected, decode

TTL = 120.0
ROOT_SIDE_ID = "01ROOTSDCARDIDZQX0000000001"


@pytest.fixture
def rig() -> Iterator[Rig]:
    rig = make_rig()
    rig.now = [1000.0]  # type: ignore[attr-defined]
    rig.minted = []  # type: ignore[attr-defined]

    def new_id() -> str:
        rig.minted.append(rig.hub.deps.header()[0])  # type: ignore[attr-defined]
        return cast(str, rig.minted[-1])  # type: ignore[attr-defined]

    bound = status_wiring._bound
    ports = DeskPorts(
        lambda: rig.now[0],  # type: ignore[attr-defined]
        new_id,
        lambda key: bound.pending(key),
        lambda key, choice, request_id: bound.resolve(key, choice, request_id),
    )
    rig.hub.desk = Desk(ports)
    yield rig
    reset()


def frames(rig: Rig) -> list[dict[str, Any]]:
    return [json.loads(build("d1", 1 + n)) for n, (_lane, build) in enumerate(rig.stored)]


def kinds(rig: Rig) -> list[tuple[str, str]]:
    return [(f["type"], f["body"].get("summary") or f["body"].get("state")) for f in frames(rig)]


def ask(rig: Rig, command: str, session_key: str = "sk-1") -> None:
    rig.fire("pre_approval_request", **rig.enqueue(command, ("k",), session_key))


def shown(rig: Rig) -> list[str]:
    """The approval ids of every ``approval.request`` stored so far, in order."""
    return [f["body"]["approvalId"] for f in frames(rig) if f["type"] == "approval.request"]


def summary_of(rig: Rig, approval_id: str) -> str:
    return str(next(f["body"]["summary"] for f in frames(rig) if f["body"].get("approvalId") == approval_id))


def last_id(rig: Rig) -> str:
    return shown(rig)[-1]


def answer(
    approval_id: str,
    choice: object = "once",
    lanes: tuple[str, ...] = ("assistant",),
    extra: dict[str, object] | None = None,
) -> str:
    body = cast(Any, {"approvalId": approval_id, "choice": choice, "via": "phone"} | (extra or {}))
    return status_wiring.answer(lanes, body)


def live(rig: Rig) -> int:
    return rig.hub.cards.count(["assistant", "work"])


def post_hook(rig: Rig, session_key: str = "sk-1", surface: str = "gateway") -> None:
    rig.fire(
        "post_approval_response",
        command="x",
        pattern_keys=["k"],
        session_key=session_key,
        surface=surface,
        choice="once",
    )


# --- bursts -------------------------------------------------------------------------------------------------------


def test_a_burst_of_20_prompts_in_one_session_never_shows_two_cards_and_resolves_only_tapped_entries(rig: Rig) -> None:
    commands = [f"cmd-{n}" for n in range(20)]
    for command in commands:
        ask(rig, command)
        assert live(rig) == 1
    tapped: list[str] = []
    while True:
        before = len(shown(rig))
        tapped.append(summary_of(rig, last_id(rig)))
        assert answer(last_id(rig)) == "accepted"
        assert live(rig) <= 1
        if len(shown(rig)) == before:
            break
    assert tapped == [c for c in commands if c in tapped]  # shown in the order they were asked
    assert len(tapped) <= MAX_WAITING + 1
    assert rig.decided == [(c, "once") for c in tapped]
    assert [e["command"] for e in rig.queue["sk-1"]] == [c for c in commands if c not in tapped]
    assert live(rig) == 0


@pytest.mark.xfail(strict=True, reason="known gap: a prompt dropped by the full waiting queue leaves no log line")
def test_a_prompt_dropped_by_a_full_waiting_queue_is_logged_by_code(rig: Rig, caplog: pytest.LogCaptureFixture) -> None:
    caplog.set_level(logging.INFO)
    for n in range(MAX_WAITING + 4):
        ask(rig, f"cmd-{n}")
    answered_all = 0
    while len(shown(rig)) > answered_all:
        answered_all = len(shown(rig))
        answer(last_id(rig))
    unsent = (MAX_WAITING + 4) - len(shown(rig))
    assert unsent == 3
    refusals = [r for r in caplog.records if "approval request not built" in r.getMessage()]
    assert len(refusals) >= unsent  # every prompt that never became a card leaves one line


def test_20_sessions_each_hold_one_card_and_a_tap_resolves_only_its_own_session(rig: Rig) -> None:
    for n in range(20):
        ask(rig, "make test", f"sk-{n}")
    assert live(rig) == 20 and len(shown(rig)) == 20
    for n in reversed(range(0, 20, 2)):
        assert answer(shown(rig)[n]) == "accepted"
    assert [len(rig.queue[f"sk-{n}"]) for n in range(20)] == [0, 1] * 10
    assert live(rig) == 10
    assert answer(shown(rig)[0]) == "unknown"  # already answered


def test_more_cards_than_the_desk_holds_keep_the_count_capped_and_the_evicted_tap_resolves_nothing(rig: Rig) -> None:
    for n in range(MAX_PENDING + 6):
        ask(rig, f"cmd-{n}", f"sk-{n}")
    assert live(rig) == MAX_PENDING
    assert answer(shown(rig)[0]) == "unknown" and rig.decided == []
    assert answer(shown(rig)[-1]) == "accepted" and rig.decided == [(f"cmd-{MAX_PENDING + 5}", "once")]


@pytest.mark.xfail(strict=True, reason="known gap: a card evicted at the desk limit gets no card.state")
def test_an_evicted_card_is_closed_on_the_phone(rig: Rig) -> None:
    for n in range(MAX_PENDING + 1):
        ask(rig, f"cmd-{n}", f"sk-{n}")
    first = shown(rig)[0]
    assert {"approvalId": first, "state": "answered_elsewhere"} in [
        f["body"] for f in frames(rig) if f["type"] == "card.state"
    ]


# --- expiry -------------------------------------------------------------------------------------------------------


def test_an_answer_just_before_expires_at_is_accepted(rig: Rig) -> None:
    ask(rig, "make test")
    rig.now[0] += TTL - 0.001  # type: ignore[attr-defined]
    assert answer(last_id(rig)) == "accepted"
    assert rig.decided == [("make test", "once")]


def test_the_expiry_sweep_closes_only_due_cards_resolves_nothing_and_shows_the_next(rig: Rig) -> None:
    ask(rig, "rm -rf build")
    ask(rig, "git push --force")
    rig.now[0] += TTL - 1  # type: ignore[attr-defined]
    rig.hub.approval_expire()
    assert kinds(rig) == [("approval.request", "rm -rf build")]  # not due: nothing happens
    rig.now[0] += 1  # type: ignore[attr-defined]
    rig.hub.approval_expire()
    first = shown(rig)[0]
    assert kinds(rig) == [
        ("approval.request", "rm -rf build"),
        ("card.state", "expired"),
        ("approval.request", "git push --force"),
    ]
    assert frames(rig)[1]["body"]["approvalId"] == first
    assert rig.decided == [] and len(rig.queue["sk-1"]) == 2  # Hermes' own timeout decides its entries
    assert answer(first) == "unknown"
    assert answer(last_id(rig)) == "accepted" and rig.decided == [("git push --force", "once")]
    rig.hub.approval_expire()
    assert live(rig) == 0 and kinds(rig)[-1] == ("card.state", "answered")


@pytest.mark.xfail(
    strict=True, reason="known gap: the card of an identical twin binds the expired card's still pending entry"
)
def test_the_second_card_of_a_twin_binds_its_own_entry_after_the_first_expired(rig: Rig) -> None:
    ask(rig, "make test")
    ask(rig, "make test")
    rig.now[0] += TTL  # type: ignore[attr-defined]
    rig.hub.approval_expire()
    assert answer(last_id(rig)) == "accepted"
    assert [e["request_id"] for e in rig.queue["sk-1"]] == ["rq-0"]  # entry 2 was resolved, not the expired entry 1


# --- another surface answered / the session closed -----------------------------------------------------------------


def test_a_tap_after_hermes_resolved_the_entry_elsewhere_resolves_nothing_and_spares_the_twin(rig: Rig) -> None:
    ask(rig, "make test")
    ask(rig, "make test")
    first = last_id(rig)
    rig.queue["sk-1"].pop(0)  # decided on Telegram: the post hook is still on its way
    assert answer(first) == "gone"
    assert rig.decided == [] and [e["request_id"] for e in rig.queue["sk-1"]] == ["rq-1"]
    assert kinds(rig) == [
        ("approval.request", "make test"),
        ("card.state", "answered_elsewhere"),
        ("approval.request", "make test"),
    ]
    post_hook(rig)  # the late hook of entry 1 changes nothing
    assert len(frames(rig)) == 3 and live(rig) == 1
    assert answer(last_id(rig)) == "accepted" and rig.queue["sk-1"] == []


def test_a_closed_session_drops_its_waiting_prompts_without_a_card_or_an_id(rig: Rig) -> None:
    ask(rig, "one")
    ask(rig, "two")
    ask(rig, "other", "sk-2")
    rig.queue["sk-1"] = []  # the session ended: Hermes cleared its queue
    post_hook(rig)
    assert kinds(rig)[2:] == [("card.state", "answered_elsewhere")]
    assert live(rig) == 1 and len(rig.minted) == 2  # type: ignore[attr-defined]  # "two" never got an id
    ask(rig, "fresh")
    assert kinds(rig)[-1] == ("approval.request", "fresh") and live(rig) == 2  # no stale prompt follows it
    assert answer(shown(rig)[0]) == "unknown" and answer(shown(rig)[1]) == "accepted"
    assert rig.decided == [("other", "once")]


def test_an_unreadable_pending_list_on_the_post_hook_closes_every_card_of_that_session_only(rig: Rig) -> None:
    ask(rig, "one")
    ask(rig, "other", "sk-2")

    def broken(key: str) -> object:
        if key == "sk-1":
            raise RuntimeError("queue gone")
        return rig.pending(key)

    status_wiring.set_resolver(rig.resolve, broken)
    post_hook(rig)
    assert kinds(rig)[2:] == [("card.state", "answered_elsewhere")] and live(rig) == 1


# --- forged, replayed and malformed answers ------------------------------------------------------------------------


def test_extra_keys_in_an_answer_never_choose_the_entry_that_is_resolved(rig: Rig) -> None:
    ask(rig, "mine", "sk-1")
    ask(rig, "victim", "sk-2")
    forged = {
        "request_id": "rq-1",
        "requestId": "rq-1",
        "session_key": "sk-2",
        "sessionKey": "sk-2",
        "command": "victim",
    }
    assert answer(shown(rig)[0], extra=forged) == "accepted"
    assert rig.decided == [("mine", "once")] and [e["command"] for e in rig.queue["sk-2"]] == ["victim"]


@pytest.mark.parametrize(
    "forged",
    ["rq-0", "rq-1", ROOT_SIDE_ID, "01JABCDEFGHJKMNPQRSTV99999", "approval-1", "A" * 64],
)
def test_an_id_the_plugin_never_issued_resolves_nothing(rig: Rig, forged: str) -> None:
    ask(rig, "make test")
    assert answer(forged) == "unknown" and rig.decided == [] and len(frames(rig)) == 1 and live(rig) == 1


def test_a_replayed_answer_resolves_once_and_sends_one_card_state(rig: Rig) -> None:
    ask(rig, "make test")
    ask(rig, "make test")
    first = last_id(rig)
    assert [answer(first) for _ in range(4)] == ["accepted", "unknown", "unknown", "unknown"]
    assert answer(first, "deny") == "unknown"
    assert rig.decided == [("make test", "once")] and [e["request_id"] for e in rig.queue["sk-1"]] == ["rq-1"]
    assert [k for k, _v in kinds(rig)].count("card.state") == 1


@pytest.mark.parametrize("how", ["expired", "elsewhere"])
def test_a_card_closed_by_expiry_or_another_surface_cannot_be_answered_later(rig: Rig, how: str) -> None:
    ask(rig, "make test")
    first = last_id(rig)
    if how == "expired":
        rig.now[0] += TTL + 5  # type: ignore[attr-defined]
        rig.hub.approval_expire()
    else:
        rig.queue["sk-1"].clear()
        post_hook(rig)
    assert answer(first) == "unknown" and answer(first, "deny") == "unknown"
    assert rig.decided == [] and live(rig) == 0 and len(frames(rig)) == 2


def test_a_device_without_the_lane_cannot_answer_and_leaves_the_card_live(rig: Rig) -> None:
    ask(rig, "make test")
    assert answer(last_id(rig), lanes=("work",)) == "foreign"
    assert answer(last_id(rig), "deny", lanes=()) == "foreign"
    assert rig.decided == [] and live(rig) == 1 and len(frames(rig)) == 1
    assert answer(last_id(rig)) == "accepted"


@pytest.mark.parametrize("choice", ["session", "always", "ONCE", "", None, 1, True, ["once"], {"once": 1}])
def test_a_malformed_choice_is_a_deny_never_an_approval(rig: Rig, choice: object) -> None:
    ask(rig, "make test")
    assert answer(last_id(rig), choice) == "unoffered_denied"
    assert rig.decided == [("make test", "deny")]
    assert kinds(rig)[-1] == ("card.state", "answered")


def _frame(body: dict[str, object]) -> str:
    return json.dumps({
        "v": 1,
        "id": "01JABCDEFGHJKMNPQRSTV00001",
        "type": "approval.response",
        "ts": "2026-11-08T09:00:00Z",
        "body": body,
    })


@pytest.mark.parametrize(
    "body",
    [
        {"approvalId": "x", "choice": "once"},
        {"choice": "once", "via": "phone"},
        {"approvalId": ["x"], "choice": "once", "via": "phone"},
        {"approvalId": {"a": 1}, "choice": "once", "via": "phone"},
        {"approvalId": 7, "choice": "once", "via": "phone"},
        {"approvalId": "x", "choice": "session", "via": "phone"},
        {"approvalId": "x", "choice": "always", "via": "phone"},
        {"approvalId": "x", "choice": "once", "via": "watch"},
        {"approvalId": "x", "choice": "once", "via": "phone", "request_id": "rq-0"},
        {"approvalId": "x", "choice": "once", "via": "phone", "sessionKey": "sk-1"},
        {"approvalId": "x" * 200, "choice": "once", "via": "phone"},
    ],
)
def test_the_frame_decoder_rejects_a_malformed_answer_before_it_reaches_a_card(body: dict[str, object]) -> None:
    with pytest.raises(FrameRejected):
        decode(_frame(body), cast(Any, SCHEMA))


def test_a_well_formed_answer_passes_the_frame_decoder() -> None:
    frame = decode(
        _frame({"approvalId": "01JABCDEFGHJKMNPQRSTV00009", "choice": "once", "via": "phone"}), cast(Any, SCHEMA)
    )
    assert frame["type"] == "approval.response"


# --- consent surfaces never get a card ------------------------------------------------------------------------------


@pytest.mark.parametrize(
    "surface",
    ["mcp-elicitation", "mcp-trust/srv", "vault-payment", "vault", "mcp", "", "GATEWAY", "gateway ", "gateway\n"],
)
def test_a_consent_surface_gets_no_card_no_count_and_no_state(rig: Rig, surface: str) -> None:
    ask(rig, "keep going")  # a real card is live in the same session
    live_id = last_id(rig)
    rig.fire(
        "pre_approval_request",
        **(rig.enqueue("Allow the server to delete the repo?", ("mcp_elicitation",)) | {"surface": surface}),
    )
    assert kinds(rig) == [("approval.request", "keep going")] and live(rig) == 1
    assert answer(live_id) == "accepted"  # the tap resolves its own entry, not the consent at the head
    assert kinds(rig) == [("approval.request", "keep going"), ("card.state", "answered")] and live(rig) == 0
    assert rig.decided == [("keep going", "once")]
    assert [e["command"] for e in rig.queue["sk-1"]] == ["Allow the server to delete the repo?"]


@pytest.mark.parametrize("surface", ["mcp-elicitation", "vault-payment", "cli", "", "GATEWAY"])
def test_the_post_hook_of_another_surface_never_closes_a_card(rig: Rig, surface: str) -> None:
    ask(rig, "make test")
    rig.queue["sk-1"].clear()
    post_hook(rig, surface=surface)
    assert live(rig) == 1 and len(frames(rig)) == 1
