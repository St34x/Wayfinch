# SPDX-License-Identifier: Apache-2.0
"""T1.154: the session read of the hand-off guard (_session_context) and the private Hermes function behind it, against
fake Hermes modules (handoff_hermes_fake.py).
"""

from __future__ import annotations

import logging

import pytest
from handoff_hermes_fake import HAND_OFF, session, warnings_of
from handoff_hermes_fake import hermes as hermes

from glasses import handoff_guard as hg
from glasses import handoff_policy as hp

# --------------------------------------------------------------------------------------------
# the session read (_session_context) and the private Hermes function behind it
# --------------------------------------------------------------------------------------------


def test_glasses_session_context_carries_profile_and_list(hermes):
    hermes.platform, hermes.profile, hermes.allowed = "glasses", "assistant", frozenset({"work", "default"})
    assert hg._session_context() == hp.Context(
        worker=False, glasses=True, own_profile="assistant", dispatch_profiles=frozenset({"work", "default"})
    )


@pytest.mark.parametrize(
    ("allowed", "expected"), [(None, None), (frozenset(), frozenset()), (["a", "b"], frozenset("ab"))]
)
def test_dispatch_list_values_map_to_the_context(hermes, allowed, expected):
    hermes.allowed = allowed
    assert hg._session_context().dispatch_profiles == expected


@pytest.mark.parametrize("platform", ["telegram", "", "cli", "GLASSES"])
def test_session_of_another_platform_is_not_a_glasses_session(hermes, platform):
    hermes.platform = platform
    assert hg._session_context() == hp.Context(worker=False, glasses=False)


def test_a_session_hand_off_to_the_own_profile_is_refused_through_the_real_reader(hermes, monkeypatch):
    session(monkeypatch)
    hermes.profile, hermes.allowed = "Assistant", frozenset({"work"})
    assert hg.pre_tool_call("kanban_create", {"assignee": "assistant"})["message"].startswith(
        "loop-guard: kanban_create"
    )
    assert hg.pre_tool_call("kanban_create", {"assignee": "work"}) is None
    assert not hermes.dispatched


def test_the_private_allow_list_function_gone_turns_only_that_rule_off_loudly(hermes, monkeypatch, caplog):
    session(monkeypatch)
    del hermes.modules["cli"].kanban_db_dispatch._dispatch_profile_allowlist
    with caplog.at_level(logging.DEBUG):
        assert hg.pre_tool_call(*HAND_OFF) is None  # no list to check against: the dispatch_profiles rule is off
        own = hg.pre_tool_call("kanban_create", {"assignee": "assistant"})
    assert own and own["message"].startswith("loop-guard: kanban_create to your own profile")  # this rule stays
    assert all("dispatch_profiles rule is off" in r.getMessage() for r in warnings_of(caplog)) and warnings_of(caplog)


@pytest.mark.parametrize("failure", ["signature", "boom"])
def test_the_private_allow_list_function_failing_refuses_the_glasses_hand_off_loudly(
    hermes, monkeypatch, caplog, failure
):
    session(monkeypatch)
    dispatch_module = hermes.modules["cli"].kanban_db_dispatch
    if failure == "signature":
        dispatch_module._dispatch_profile_allowlist = lambda: None
    else:
        hermes.allowlist_error = RuntimeError("secret-config-path")
    with caplog.at_level(logging.DEBUG):
        directive = hg.pre_tool_call(*HAND_OFF)
    assert directive == {"action": "block", "message": hg.UNVERIFIED_MESSAGE}
    (record,) = warnings_of(caplog)
    assert record.levelno == logging.WARNING and "refused" in record.getMessage()
    assert "secret-config-path" not in caplog.text


def test_a_missing_private_function_does_not_stop_other_tools(hermes, monkeypatch):
    session(monkeypatch)
    del hermes.modules["cli"].kanban_db_dispatch._dispatch_profile_allowlist
    assert hg.pre_tool_call("web_search", {"query": "q"}) is None
    assert hg.pre_tool_call("terminal", {"command": "ls"}) is None


def test_a_missing_private_function_does_not_refuse_a_session_of_another_platform(hermes, monkeypatch):
    session(monkeypatch)
    hermes.platform = "telegram"
    del hermes.modules["cli"].kanban_db_dispatch._dispatch_profile_allowlist
    assert hg.pre_tool_call(*HAND_OFF) is None
