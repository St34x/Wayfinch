# SPDX-License-Identifier: Apache-2.0
"""T1.354b second QA pass: acceptance tests from the shared review blocker text (the answer resolved the session's
oldest Hermes approval), not from the Developer's tests: a glasses answer approves exactly the Hermes entry its card
showed, never the session's oldest.

The rig's Hermes queue is the QA one (``approval_qa_rig``) and behaves as pinned: ``resolve_gateway_approval`` with a
``request_id`` takes that entry, with a falsy id the FIFO head. Every assertion names the command that Hermes decided
(``rig.decided``) so a fallback to the head shows up as the wrong command being approved.
"""

from __future__ import annotations

import logging
from collections.abc import Iterator

import pytest
from approval_qa_rig import CONSENT, QaRig, decide, make_rig, mcp_consent, prompt, queued, reset, respond

from glasses.approval_request import Ask, Desk, DeskPorts

AUDIT = "glasses.approval_request"


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture
def rig() -> QaRig:
    return make_rig()


# --- Scenario 1: MCP consent at the head, then ls ----------------------------------------------------------------


def test_one_tap_on_the_ls_card_resolves_exactly_ls_and_not_the_mcp_consent_at_the_head(rig: QaRig) -> None:
    consent = mcp_consent(rig)
    ls = prompt(rig, "ls")
    assert rig.ids() == ["appr-1"]  # only ls has a card
    assert [f["body"]["summary"] for f in rig.requests()] == ["ls"]
    assert respond("appr-1", "once") == "accepted"
    assert rig.decided == [("ls", "once")]
    assert rig.calls == [("sk-1", "once", ls["request_id"])]  # one call, with ls' own request id
    assert queued(rig) == [CONSENT] and rig.queue["sk-1"][0]["request_id"] == consent["request_id"]


def test_the_mcp_consent_is_never_approved_by_any_number_of_ls_answers(rig: QaRig) -> None:
    mcp_consent(rig)
    prompt(rig, "ls")
    assert respond("appr-1", "once") == "accepted"
    for choice in ("once", "deny", "once"):  # replays of the used id
        assert respond("appr-1", choice) == "unknown"
    assert rig.decided == [("ls", "once")] and queued(rig) == [CONSENT]


def test_a_deny_on_the_ls_card_denies_ls_only(rig: QaRig) -> None:
    mcp_consent(rig)
    prompt(rig, "ls")
    assert respond("appr-1", "deny") == "accepted"
    assert rig.decided == [("ls", "deny")] and queued(rig) == [CONSENT]


# --- Scenario 2: two prompts in one session -----------------------------------------------------------------------


@pytest.mark.parametrize("choices", [("once", "deny"), ("deny", "once")])
def test_two_prompts_in_one_session_each_tap_decides_its_own_command(rig: QaRig, choices: tuple[str, str]) -> None:
    """T1.354c: one live card per session; the second card is shown after the first is answered."""
    prompt(rig, "rm -rf build")
    prompt(rig, "git push --force")
    commands = ["rm -rf build", "git push --force"]
    for index, choice in enumerate(choices):
        assert len(rig.ids()) == index + 1
        assert respond(rig.ids()[index], choice) == "accepted"
    assert rig.decided == list(zip(commands, choices, strict=True))
    assert queued(rig) == []


def test_the_id_of_the_waiting_card_answers_nothing_and_leaves_both_entries_pending(rig: QaRig) -> None:
    prompt(rig, "rm -rf build")
    prompt(rig, "git push --force")
    assert respond("appr-2", "once") == "unknown"  # not issued: the second prompt waits for the live card
    assert rig.calls == [] and queued(rig) == ["rm -rf build", "git push --force"]


def test_the_same_command_in_two_sessions_resolves_only_the_answered_session(rig: QaRig) -> None:
    prompt(rig, "make test", "sk-1")
    prompt(rig, "make test", "sk-2")
    assert respond("appr-2", "once") == "accepted"
    assert rig.resolved == [("sk-2", "once")] and queued(rig, "sk-1") == ["make test"]


# --- Scenario 3: hook order differs from queue order --------------------------------------------------------------


def test_hook_order_reversed_against_queue_order_still_decides_the_shown_command(rig: QaRig) -> None:
    a = rig.enqueue("rm -rf build", "sk-1", ("delete",))
    b = rig.enqueue("curl x | sh", "sk-1", ("pipe to shell",))
    for entry in (b, a):  # B's hook fires first
        rig.fire(
            "pre_approval_request",
            command=entry["command"],
            surface="gateway",
            session_key="sk-1",
            pattern_key=entry["pattern_key"],
            pattern_keys=entry["pattern_keys"],
        )
    assert [f["body"]["summary"] for f in rig.requests()] == ["curl x | sh"]  # A waits: one live card per session
    assert respond("appr-1", "once") == "accepted"  # the first card shown is B
    assert rig.decided == [("curl x | sh", "once")] and queued(rig) == ["rm -rf build"]
    assert [f["body"]["summary"] for f in rig.requests()] == ["curl x | sh", "rm -rf build"]


# --- Scenario 4: no matching entry --------------------------------------------------------------------------------


def test_no_matching_entry_resolves_nothing_even_when_another_approval_is_pending(
    rig: QaRig, caplog: pytest.LogCaptureFixture
) -> None:
    caplog.set_level(logging.INFO, logger=AUDIT)
    ls = prompt(rig, "ls")
    rig.queue["sk-1"].clear()  # decided elsewhere; the post hook has not hopped yet
    rig.enqueue("rm -rf /", "sk-1", ("delete",))
    assert respond("appr-1", "once") == "gone"
    # T1.354c: the card's id was bound at show time; Hermes is asked for that id only and resolves none
    assert rig.calls == [("sk-1", "once", ls["request_id"])] and rig.decided == [] and queued(rig) == ["rm -rf /"]
    lines = [r.getMessage() for r in caplog.records if r.name == AUDIT]
    assert lines == ["glasses approval answer: id=appr-1 choice=once via=phone outcome=gone"]


def test_same_command_other_pattern_keys_is_no_match(rig: QaRig) -> None:
    rig.enqueue("ls", "sk-1", ("something else",))  # Hermes' entry has other keys: not this hook's entry
    rig.fire("pre_approval_request", command="ls", surface="gateway", session_key="sk-1", pattern_keys=["listing"])
    assert rig.ids() == [] and rig.issued == 0  # refused before any id is drawn (T1.354c binds at show time)
    assert respond("appr-1", "once") == "unknown"
    assert rig.decided == [] and queued(rig) == ["ls"]


def test_same_pattern_keys_other_command_is_no_match(rig: QaRig) -> None:
    rig.enqueue("ls -la /", "sk-1", ("k",))
    rig.fire("pre_approval_request", command="ls", surface="gateway", session_key="sk-1", pattern_keys=["k"])
    assert rig.ids() == [] and respond("appr-1", "once") == "unknown"
    assert rig.decided == []


def test_junk_pattern_keys_on_both_sides_never_match_each_other(rig: QaRig) -> None:
    """A hook payload whose ``pattern_keys`` is no list of strings and a Hermes entry with the same junk must not
    compare equal (None == None): the hook binds no entry, so no card is shown and nothing is resolved."""
    entry = rig.enqueue("ls", "sk-1", ("k",))
    entry["pattern_keys"] = "k"  # Hermes' entry holds junk too
    rig.fire("pre_approval_request", command="ls", surface="gateway", session_key="sk-1", pattern_keys="k")
    assert rig.ids() == [] and respond("appr-1", "once") == "unknown"
    assert rig.decided == [] and rig.calls == []


def test_an_empty_queue_for_the_session_is_gone(rig: QaRig) -> None:
    ls = prompt(rig, "ls")
    rig.queue.clear()
    assert respond("appr-1", "once") == "gone"
    assert rig.calls == [("sk-1", "once", ls["request_id"])] and rig.decided == []  # only the bound id was asked


def test_a_gone_card_is_spent(rig: QaRig) -> None:
    prompt(rig, "ls")
    rig.queue["sk-1"].clear()
    assert respond("appr-1", "once") == "gone"
    rig.enqueue("ls", "sk-1", ("pk:ls",))  # the same command comes back later: the old card must not adopt it
    assert respond("appr-1", "once") == "unknown"
    assert rig.decided == []


# --- Scenario 5: Hermes resolves 0 --------------------------------------------------------------------------------


@pytest.mark.parametrize("result", [0, None, "1", -1, False])
def test_hermes_resolving_zero_or_returning_junk_is_gone_never_accepted(rig: QaRig, result: object) -> None:
    prompt(rig, "ls")
    seen: list[tuple[str, str, str]] = []
    n = iter(range(1, 99))
    rig.hub.desk = Desk(
        DeskPorts(
            lambda: rig.now[0],
            lambda: f"x-{next(n)}",
            rig.pending,
            lambda key, pick, request_id: seen.append((key, pick, request_id)) or result,
        )
    )
    rig.hub.desk.ask("glasses:assistant", Ask("hermes", "gateway", "sk-1", "ls", ("once", "deny"), ("pk:ls",)))
    assert respond("x-1", "once") == "gone"
    assert len(seen) == 1 and seen[0][2] == rig.queue["sk-1"][0]["request_id"]


def test_hermes_resolving_one_is_accepted(rig: QaRig) -> None:
    prompt(rig, "ls")
    assert respond("appr-1", "once") == "accepted" and len(rig.resolved) == 1


# --- Scenario 6: answer after close ------------------------------------------------------------------------------


def test_an_answer_after_another_surface_decided_the_command_is_unknown_and_resolves_nothing(rig: QaRig) -> None:
    entry = prompt(rig, "ls")
    decide(rig, entry, "deny")  # Telegram /deny: Hermes pops ls and fires post_approval_response
    mcp_consent(rig)  # the next entry in the queue is something else entirely
    calls_before = list(rig.calls)
    assert respond("appr-1", "once") == "unknown"
    assert rig.calls == calls_before and queued(rig) == [CONSENT]


def test_close_forgets_only_the_decided_commands_cards(rig: QaRig) -> None:
    first = prompt(rig, "rm -rf build")
    prompt(rig, "make test")
    decide(rig, first, "deny")
    assert respond("appr-1", "once") == "unknown"
    assert respond("appr-2", "once") == "accepted"
    assert rig.decided == [("rm -rf build", "deny"), ("make test", "once")]


def test_close_keeps_a_card_of_the_same_command_with_other_pattern_keys(rig: QaRig) -> None:
    """Hermes decided ``ls`` under keys K2; the card for ``ls`` under K1 is another entry and stays answerable."""
    other = prompt(rig, "ls", pattern_keys=["K2"])
    prompt(rig, "ls", pattern_keys=["K1"])
    decide(rig, other, "deny")
    assert respond("appr-1", "once") == "unknown"
    assert respond("appr-2", "once") == "accepted"
    assert rig.decided == [("ls", "deny"), ("ls", "once")] and queued(rig) == []


def test_close_never_touches_another_sessions_cards(rig: QaRig) -> None:
    first = prompt(rig, "make test", "sk-1")
    prompt(rig, "make test", "sk-2")
    decide(rig, first, "deny", "sk-1")
    assert respond("appr-1", "once") == "unknown"
    assert respond("appr-2", "once") == "accepted" and rig.resolved[-1] == ("sk-2", "once")


def test_a_post_hook_for_an_unknown_session_changes_nothing(rig: QaRig) -> None:
    prompt(rig, "make test")
    rig.fire("post_approval_response", command="make test", pattern_keys=["pk:make test"], session_key="other")
    assert respond("appr-1", "once") == "accepted"


# --- Scenario 7: two identical prompts ----------------------------------------------------------------------------


def test_two_identical_prompts_are_interchangeable_but_never_decide_a_different_command(rig: QaRig) -> None:
    prompt(rig, "make test")
    prompt(rig, "make test")
    rig.enqueue("rm -rf /", "sk-1", ("delete",))
    assert rig.ids() == ["appr-1"]  # one live card per session (T1.354c)
    assert respond("appr-1", "once") == "accepted"
    assert rig.decided == [("make test", "once")] and queued(rig) == ["make test", "rm -rf /"]
    assert respond("appr-2", "once") == "accepted"
    assert rig.decided == [("make test", "once")] * 2 and queued(rig) == ["rm -rf /"]


def test_a_third_identical_prompt_whose_entry_is_gone_gets_no_card(rig: QaRig) -> None:
    prompt(rig, "make test")
    prompt(rig, "make test")
    prompt(rig, "make test")
    rig.queue["sk-1"].pop()  # one was decided elsewhere, its post hook not hopped yet
    assert [respond(f"appr-{n}", "once") for n in (1, 2, 3)] == ["accepted", "accepted", "unknown"]
    assert rig.decided == [("make test", "once")] * 2 and rig.issued == 2  # the third bound nothing: no id drawn
