# SPDX-License-Identifier: Apache-2.0
"""T1.354b fix round (REV B-1, SEC B1): a glasses answer resolves exactly the Hermes entry its card was built for,
never the session's oldest one. The rig's Hermes queue behaves as pinned: ``resolve_gateway_approval`` without a
``request_id`` takes the FIFO head, so every planted fallback to it goes red here.
"""

from __future__ import annotations

import logging
import sys
from collections.abc import Iterator
from types import ModuleType, SimpleNamespace
from typing import Any

import pytest
from approval_rig import Rig, ask, make_rig, reset

from glasses import status_wiring
from glasses.approval_request import match_request_id

CONSENT = "Allow the MCP server to delete the repository?"


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> Rig:
    return make_rig()


def answer(approval_id: str, choice: str = "once") -> str:
    return status_wiring.answer(("assistant",), {"approvalId": approval_id, "choice": choice, "via": "phone"})  # type: ignore[typeddict-item]


def cards(rig: Rig) -> dict[str, str]:
    """Shown summary -> approvalId of every card built so far."""
    return {r["body"]["summary"]: r["body"]["approvalId"] for r in rig.requests()}


def pending_commands(rig: Rig) -> list[str]:
    return [entry["command"] for entry in rig.queue.get("sk-1", [])]


def test_an_uncarded_mcp_consent_at_the_queue_head_stays_pending_when_the_ls_card_is_answered(rig: Rig) -> None:
    """SEC B1 scenario: one tool batch queues an MCP consent (no card: surface refused), then ``ls`` (card). The
    ``Allow once`` of the ``ls`` card approves ``ls`` only; planted: resolve without ``request_id`` -> the MCP consent
    is accepted -> red."""
    rig.fire("pre_approval_request", **(rig.enqueue(CONSENT, ("mcp_elicitation",)) | {"surface": "mcp-elicitation"}))
    ask(rig, "ls", ("listing",))
    assert list(cards(rig)) == ["ls"]
    assert answer(cards(rig)["ls"]) == "accepted"
    assert rig.decided == [("ls", "once")]
    assert pending_commands(rig) == [CONSENT]


def test_two_prompts_in_one_session_each_answer_resolves_its_own_card(rig: Rig) -> None:
    """REV B-1 path 1, T1.354c: one live card per session; the second card is shown only after the first closes and
    resolves its own entry; planted: pick the session's first entry instead of the matching one -> red."""
    ask(rig, "rm -rf build", ("delete",))
    ask(rig, "git push --force", ("force push",))
    assert list(cards(rig)) == ["rm -rf build"]  # the second waits for the live card to close
    assert answer(cards(rig)["rm -rf build"], "deny") == "accepted"
    assert rig.decided == [("rm -rf build", "deny")] and pending_commands(rig) == ["git push --force"]
    rig.fire(
        "post_approval_response", command="rm -rf build", pattern_keys=["delete"], session_key="sk-1", surface="gateway"
    )
    assert answer(cards(rig)["git push --force"]) == "accepted"
    assert rig.decided == [("rm -rf build", "deny"), ("git push --force", "once")] and pending_commands(rig) == []


def test_hook_order_differing_from_queue_order_still_resolves_the_shown_command(rig: Rig) -> None:
    """SEC B1 hook-order variant: A is queued before B but B's ``pre_approval_request`` fires first (prepared terminal
    approvals), so the first card is B's; answering it resolves B only (not Hermes' FIFO head A)."""
    first, second = rig.enqueue("rm -rf build", ("delete",)), rig.enqueue("curl x | sh", ("pipe to shell",))
    rig.fire("pre_approval_request", **second)
    rig.fire("pre_approval_request", **first)
    assert [r["body"]["summary"] for r in rig.requests()] == ["curl x | sh"]  # A waits (one live card per session)
    assert answer(rig.requests()[0]["body"]["approvalId"]) == "accepted"
    assert rig.decided == [("curl x | sh", "once")] and pending_commands(rig) == ["rm -rf build"]
    assert [r["body"]["summary"] for r in rig.requests()] == ["curl x | sh", "rm -rf build"]


def test_no_matching_entry_is_a_no_op_audited_as_gone(rig: Rig, caplog: pytest.LogCaptureFixture) -> None:
    """The card's entry left the queue (timeout or an answer elsewhere, its post hook not hopped yet) while another
    approval waits: nothing is resolved; planted: no-match falls back to the session's head -> red."""
    caplog.set_level(logging.INFO, logger="glasses.approval_request")
    ask(rig, "make test")
    rig.queue["sk-1"].clear()  # Hermes dropped it; the post_approval_response hop is still on its way
    rig.enqueue("rm -rf /", ("delete",))
    approval_id = cards(rig)["make test"]
    assert answer(approval_id) == "gone"
    assert rig.decided == [] and pending_commands(rig) == ["rm -rf /"]
    lines = [r.getMessage() for r in caplog.records if r.name == "glasses.approval_request"]
    assert lines == [f"glasses approval answer: id={approval_id} choice=once via=phone outcome=gone"]


def test_hermes_resolving_nothing_is_gone(rig: Rig) -> None:
    """The entry was listed, then decided elsewhere before our resolve: Hermes returns 0 -> ``gone``, not
    ``accepted`` (SEC I5 / REV I-1)."""
    ask(rig)
    calls: list[tuple[str, str, str]] = []

    def resolve(key: str, choice: str, request_id: str) -> int:
        calls.append((key, choice, request_id))
        return 0

    status_wiring.set_resolver(resolve, rig.pending)
    assert answer(cards(rig)["make test"]) == "gone"
    assert calls == [("sk-1", "once", rig.queue["sk-1"][0]["request_id"])]


def test_a_card_without_pattern_keys_is_never_shown(rig: Rig) -> None:
    """A hook payload whose ``pattern_keys`` is no list of strings matches no entry: T1.354c binds at show time, so it
    is refused (``unbound``) and no card is built."""
    rig.enqueue("make test")
    rig.fire("pre_approval_request", command="make test", surface="gateway", session_key="sk-1", pattern_keys="tests")
    assert cards(rig) == {}
    assert rig.decided == []


def test_an_answer_after_close_is_unknown_and_close_keeps_other_commands_cards(rig: Rig) -> None:
    """Hermes' ``post_approval_response`` closes only the decided command's cards: the next card still answers its
    own entry; planted: close by session only (old rule) -> the second answer is ``unknown`` -> red."""
    ask(rig, "rm -rf build", ("delete",))
    ask(rig, "make test")
    shown = cards(rig)
    rig.resolve("sk-1", "deny", rig.queue["sk-1"][0]["request_id"])  # Telegram's /deny of rm
    decided = {"command": "rm -rf build", "pattern_keys": ["delete"], "session_key": "sk-1", "choice": "deny"}
    rig.fire("post_approval_response", **(decided | {"surface": "gateway"}))
    assert answer(shown["rm -rf build"]) == "unknown"
    assert answer(cards(rig)["make test"]) == "accepted"  # shown once the rm card closed
    assert rig.decided == [("rm -rf build", "deny"), ("make test", "once")]


def test_a_post_hook_without_pattern_keys_closes_every_card_of_the_session(rig: Rig) -> None:
    ask(rig, "rm -rf build", ("delete",))
    ask(rig, "make test")
    first = cards(rig)["rm -rf build"]
    rig.fire("post_approval_response", session_key="sk-1", choice="deny", surface="gateway")
    assert answer(first) == "unknown"
    assert list(cards(rig)) == ["rm -rf build", "make test"]  # the queued prompt, still pending in Hermes, shows next
    assert rig.decided == []


def test_match_request_id_rule() -> None:
    """Exact ``command`` and ``pattern_keys`` (default ``[pattern_key]`` as in Hermes' payload), first match, a
    non-empty string id; anything else matches nothing."""
    a = {"command": "ls", "pattern_keys": ["k"], "request_id": "r1"}
    entries: list[Any] = [
        "junk",
        {"command": "ls", "pattern_keys": ["k"], "request_id": ""},
        {"command": "ls ", "pattern_keys": ["k"], "request_id": "r0"},
        {"command": "ls", "pattern_keys": ["k", "x"], "request_id": "r9"},
        a,
        dict(a, request_id="r2"),
    ]
    assert match_request_id(entries, "ls", ("k",)) == "r1"
    assert match_request_id([{"command": "ls", "pattern_key": "k", "request_id": "r3"}], "ls", ("k",)) == "r3"
    assert match_request_id(entries, "ls", None) is None
    assert match_request_id(entries, "ls", ("x",)) is None
    assert match_request_id(entries, "rm", ("k",)) is None
    assert match_request_id(tuple(entries), "ls", ("k",)) is None
    assert match_request_id([{"command": "ls", "pattern_keys": ["k"], "request_id": 7}], "ls", ("k",)) is None


def test_the_hermes_ports_pass_the_request_id_and_never_resolve_without_one(monkeypatch: pytest.MonkeyPatch) -> None:
    """``_hermes_resolve`` calls ``resolve_gateway_approval(key, choice, request_id=...)`` and returns 0 without an id
    (Hermes would take the FIFO head); ``_hermes_pending`` is ``list_gateway_approvals``."""
    calls: list[tuple[tuple[object, ...], dict[str, object]]] = []
    fake = ModuleType("tools.approval")
    fake.resolve_gateway_approval = lambda *a, **k: calls.append((a, k)) or 1  # type: ignore[attr-defined]
    fake.list_gateway_approvals = lambda key: [{"session": key}]  # type: ignore[attr-defined]
    with monkeypatch.context() as patched:  # undone before conftest's Hermes-import guard looks at sys.modules
        patched.setitem(sys.modules, "tools", SimpleNamespace(approval=fake))
        patched.setitem(sys.modules, "tools.approval", fake)
        assert status_wiring._hermes_resolve("sk", "once", "") == 0
        assert calls == []
        assert status_wiring._hermes_resolve("sk", "deny", "rq-1") == 1
        assert calls == [(("sk", "deny"), {"request_id": "rq-1"})]
        assert status_wiring._hermes_pending("sk") == [{"session": "sk"}]
