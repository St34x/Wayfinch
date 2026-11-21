# SPDX-License-Identifier: Apache-2.0
"""The ``profile`` of an ``approval.request``: taken from Hermes' session context (chat and user id of the asking
session) through the gateway's route table, sent only when the name is served, matches the wire pattern and is not a
reserved word; a ``profile`` in the hook's kwargs is never read. Hermes' route matcher and profile list are stand-ins
here (``sys.modules`` for the test only); ``test_approval_profile_pinned_hermes.py`` runs the same against the pinned
Hermes."""

from __future__ import annotations

import sys
from collections.abc import Iterator
from types import SimpleNamespace
from typing import Any

import pytest
from approval_rig import Rig, ask, make_rig, reset

from glasses import approval_profile
from glasses.approval_request import PROFILE_PATTERN, RESERVED_PROFILES, wire_profile

_DEVICE = "0123456789abcdef"


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture(name="rig")
def _rig_fixture() -> Rig:
    rig = make_rig()
    rig.env["HERMES_SESSION_USER_ID"] = _DEVICE
    return rig


def _route(platform: str, chat_id: str, profile: str, user_id: str | None = None) -> SimpleNamespace:
    return SimpleNamespace(platform=platform, chat_id=chat_id, profile=profile, user_id=user_id)


def _match(routes: list[Any], platform: str, chat_id: str | None = None, user_id: str | None = None) -> Any:
    """Stand-in for the pinned ``match_profile_route``: the first route whose platform, chat and user match."""
    for route in routes:
        if route.platform == platform and route.chat_id == chat_id and route.user_id in (None, user_id):
            return route
    return None


@pytest.fixture(name="hermes")
def _hermes_fixture() -> Iterator[SimpleNamespace]:
    """Stand-ins for ``gateway.profile_routing`` and ``hermes_cli.profiles``; ``served`` and ``home`` are settable.
    Its own patch context, so they are gone before the no-Hermes-import check of conftest.py runs."""
    state = SimpleNamespace(served=["default", "alpha", "work"], home="default", match=_match)
    routing = SimpleNamespace(match_profile_route=lambda *a, **k: state.match(*a, **k))
    profiles = SimpleNamespace(
        profiles_to_serve=lambda multiplex: [(name, f"/p/{name}") for name in state.served],
        get_active_profile_name=lambda: state.home,
    )
    with pytest.MonkeyPatch.context() as patch:
        for name, module in (
            ("gateway", SimpleNamespace()),
            ("gateway.profile_routing", routing),
            ("hermes_cli", SimpleNamespace()),
            ("hermes_cli.profiles", profiles),
        ):
            patch.setitem(sys.modules, name, module)
        yield state


def _runner(*routes: SimpleNamespace, multiplex: bool = True) -> SimpleNamespace:
    return SimpleNamespace(config=SimpleNamespace(multiplex_profiles=multiplex, profile_routes=list(routes)))


def _body(rig: Rig) -> dict[str, Any]:
    (frame,) = rig.requests()
    return frame["body"]


def test_the_session_profile_of_a_routed_lane_is_sent(rig: Rig, hermes: SimpleNamespace) -> None:
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:assistant", "alpha")))
    ask(rig)
    assert _body(rig)["profile"] == "alpha"


def test_a_lane_no_route_claims_carries_the_gateway_s_own_profile(rig: Rig, hermes: SimpleNamespace) -> None:
    hermes.home = "work"
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:other", "alpha")))
    ask(rig)
    assert _body(rig)["profile"] == "work"


def test_routes_count_only_when_the_gateway_multiplexes(rig: Rig, hermes: SimpleNamespace) -> None:
    runner = _runner(_route("glasses", "glasses:assistant", "alpha"), multiplex=False)
    rig.hub.deps.profile = approval_profile.profile_reader(runner)
    ask(rig)
    assert _body(rig)["profile"] == "default"


def test_a_route_for_one_user_matches_with_the_session_s_user_id(rig: Rig, hermes: SimpleNamespace) -> None:
    other, mine = (
        _route("glasses", "glasses:assistant", "work", "fedcba9876543210"),
        _route("glasses", "glasses:assistant", "alpha", _DEVICE),
    )
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(other, mine))
    ask(rig)
    assert _body(rig)["profile"] == "alpha"


@pytest.mark.parametrize("name", ["Dev", "9lives", "a" * 33, "alpha.x", "alpha ", "-alpha", "dév"])
def test_a_served_name_outside_the_wire_pattern_is_left_out(rig: Rig, hermes: SimpleNamespace, name: str) -> None:
    hermes.served.append(name)
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:assistant", name)))
    ask(rig)
    assert "profile" not in _body(rig) and rig.requests()[0]["body"]["summary"] == "make test"


def test_a_name_this_gateway_does_not_serve_is_left_out(rig: Rig, hermes: SimpleNamespace) -> None:
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:assistant", "ghost")))
    ask(rig)
    assert "profile" not in _body(rig)


@pytest.mark.parametrize("name", sorted(RESERVED_PROFILES))
def test_a_reserved_word_is_left_out_even_when_served(rig: Rig, hermes: SimpleNamespace, name: str) -> None:
    hermes.served.append(name)
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:assistant", name)))
    ask(rig)
    assert "profile" not in _body(rig)


def test_the_reserved_words_are_exactly_the_five_and_all_fit_the_pattern() -> None:
    assert {"root_side", "rule_of_two", "notify", "hermes", "system"} == RESERVED_PROFILES
    assert all(PROFILE_PATTERN.fullmatch(name) for name in RESERVED_PROFILES)  # the pattern alone lets them through


@pytest.mark.parametrize("claimed", ["alpha", "root_side", "work"])
def test_a_profile_in_the_hook_kwargs_is_never_read(rig: Rig, hermes: SimpleNamespace, claimed: str) -> None:
    ask(rig, profile=claimed)  # no route table: nothing may come from the kwargs
    assert "profile" not in _body(rig)


def test_the_kwargs_cannot_override_the_routed_profile(rig: Rig, hermes: SimpleNamespace) -> None:
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:assistant", "alpha")))
    ask(rig, profile="work", HERMES_SESSION_PROFILE="work", agent="work")
    assert _body(rig)["profile"] == "alpha"


def test_a_failing_route_match_sends_the_card_without_a_profile(rig: Rig, hermes: SimpleNamespace) -> None:
    def _broken(*_a: object, **_k: object) -> None:
        raise ValueError("matcher")

    hermes.match = _broken
    rig.hub.deps.profile = approval_profile.profile_reader(_runner(_route("glasses", "glasses:assistant", "alpha")))
    ask(rig)
    assert "profile" not in _body(rig) and _body(rig)["choices"] == ["deny", "once"]


def test_no_runner_or_an_unreadable_table_gives_no_profile_at_all(hermes: SimpleNamespace) -> None:
    assert approval_profile.profile_reader(None) is None
    assert approval_profile.profile_reader(SimpleNamespace()) is None
    hermes_profiles = sys.modules["hermes_cli.profiles"]
    hermes_profiles.profiles_to_serve = lambda multiplex: 1 / 0  # type: ignore[attr-defined]
    assert approval_profile.profile_reader(_runner()) is None


@pytest.mark.parametrize("platform", ["telegram", "", "cron"])
def test_outside_a_glasses_session_the_lookup_is_not_asked(platform: str) -> None:
    asked: list[tuple[str, str]] = []
    env = {"HERMES_SESSION_PLATFORM": platform, "HERMES_SESSION_CHAT_ID": "glasses:assistant"}
    found = approval_profile.session_profile(env.get, lambda chat, user: asked.append((chat, user)) or "alpha")  # type: ignore[arg-type,func-returns-value]
    assert found == "" and asked == []


def test_the_lookup_gets_the_session_s_chat_and_user_id_and_a_raising_lookup_gives_nothing() -> None:
    env = {
        "HERMES_SESSION_PLATFORM": "glasses",
        "HERMES_SESSION_CHAT_ID": "glasses:work",
        "HERMES_SESSION_USER_ID": _DEVICE,
    }
    asked: list[tuple[str, str]] = []

    def _lookup(chat: str, user: str) -> str:
        asked.append((chat, user))
        return "work"

    assert approval_profile.session_profile(lambda name: env.get(name, ""), _lookup) == "work"
    assert asked == [("glasses:work", _DEVICE)]
    assert approval_profile.session_profile(lambda name: env.get(name, ""), lambda _c, _u: 1 / 0) == ""  # type: ignore[arg-type,return-value]


@pytest.mark.parametrize(
    ("name", "kept"),
    [
        ("alpha", "alpha"),
        ("default", "default"),
        ("a" * 32, "a" * 32),
        ("a" * 33, ""),
        ("system", ""),
        (None, ""),
        (7, ""),
    ],
)
def test_wire_profile_keeps_only_pattern_valid_non_reserved_names(name: object, kept: str) -> None:
    assert wire_profile(name) == kept
