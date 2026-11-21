# SPDX-License-Identifier: Apache-2.0
"""The approval card's life is the setting ``approval_ttl_s``: absent = 120 s; 30-900 s set the window
(``expiresAt`` - ``requestedAt``) and the expiry timer; 0, a negative number, < 30, > 900, a non-integer, a string,
a boolean or null are config errors (the plugin does not start with them: there is no 'off' value). ``config check
--live`` warns, without the number, when the setting is longer than a routed profile's ``approvals.timeout``."""

from __future__ import annotations

from collections.abc import Callable, Iterator
from dataclasses import replace
from datetime import datetime
from types import SimpleNamespace
from typing import Any, cast

import pytest
from approval_rig import SCHEMA, Rig, ask, make_rig, reset

from glasses import admin, status_wiring
from glasses import config as gcfg
from glasses.status_wiring import EXPIRY_SLACK_S, HubDeps, StatusHub

from test_config_check_live_fakes import GOOD, facts, probes, write_home

_PUBLIC = {"public_url": "wss://glasses.example.com/ws", "lanes": ["assistant", "work"]}


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


def _rig(ttl_s: int) -> tuple[Rig, list[float]]:
    """A rig whose hub has the setting *ttl_s*; the delays of its loop's ``call_later`` (the expiry timers)."""
    rig, delays = make_rig(), []

    def _later(delay: float, _fn: Callable[[], None]) -> SimpleNamespace:
        delays.append(delay)
        return SimpleNamespace(cancel=lambda: None)

    loop = SimpleNamespace(call_soon_threadsafe=lambda fn, *args: fn(*args), call_later=_later)
    old = rig.hub.deps
    cfg = cast(Any, SimpleNamespace(lanes=("assistant", "work"), approval_ttl_s=ttl_s))
    deps = HubDeps(cfg, old.schema, old.devices, old.header, old.clock, old.store)
    rig.hub = StatusHub(deps, lambda _d, text: rig.sent.append(text) is None, cast(Any, loop))
    status_wiring.bind(rig.hub)
    return rig, delays


def _window(rig: Rig) -> float:
    (frame,) = rig.requests()
    assert SCHEMA.is_valid(frame)
    body = frame["body"]
    stamp = "%Y-%m-%dT%H:%M:%SZ"
    return (datetime.strptime(body["expiresAt"], stamp) - datetime.strptime(body["requestedAt"], stamp)).total_seconds()


def test_absent_means_120_seconds() -> None:
    assert gcfg.load(_PUBLIC).approval_ttl_s == 120
    assert gcfg.DEFAULTS["approval_ttl_s"] == 120


@pytest.mark.parametrize("ttl_s", [30, 120, 300, 900])
def test_the_setting_sets_the_window_and_the_expiry_timer(ttl_s: int) -> None:
    assert gcfg.load({**_PUBLIC, "approval_ttl_s": ttl_s}).approval_ttl_s == ttl_s
    rig, delays = _rig(ttl_s)
    ask(rig)
    assert _window(rig) == ttl_s
    assert rig.hub.desk.ttl_s == ttl_s and delays[-1] == ttl_s + EXPIRY_SLACK_S


@pytest.mark.parametrize("value", [0, -1, -120, 29, 901, 86_400, 120.0, 120.5, "120", True, False, None, [120]])
def test_a_value_outside_30_to_900_or_not_an_integer_is_a_config_error(value: object) -> None:
    result = gcfg.check({**_PUBLIC, "approval_ttl_s": value})
    assert result.config is None
    assert any(line.startswith("approval_ttl_s: must be an integer 30-900") for line in result.errors), result.errors
    with pytest.raises(gcfg.ConfigError):
        gcfg.load({**_PUBLIC, "approval_ttl_s": value})


def test_live_check_warns_when_the_card_outlives_the_profile_approvals_timeout(tmp_path: Any) -> None:
    write_home(tmp_path)
    config = gcfg.load({**_PUBLIC, "approval_ttl_s": 600})
    late = replace(GOOD, approvals_timeout=900)  # the default profile's timeout is longer: no warning for it
    hermes = facts(default=late, work=replace(GOOD, approvals_timeout=599))
    report = admin.live_problems(config, tmp_path, probes(lambda _c: hermes))
    assert report.errors == []
    (line,) = report.warnings
    assert line.startswith("profile work: glasses.approval_ttl_s is longer than approvals.timeout")
    assert "599" not in line and "600" not in line


@pytest.mark.parametrize(("ttl_s", "timeout"), [(120, 300), (300, 300), (900, 900)])
def test_no_warning_when_the_card_expires_first_or_together(tmp_path: Any, ttl_s: int, timeout: int) -> None:
    write_home(tmp_path)
    config = gcfg.load({**_PUBLIC, "approval_ttl_s": ttl_s})
    profile = replace(GOOD, approvals_timeout=timeout)
    report = admin.live_problems(config, tmp_path, probes(lambda _c: facts(default=profile, work=profile)))
    assert report.errors == [] and report.warnings == []


def test_an_unchecked_or_non_positive_approvals_timeout_adds_no_ttl_warning(tmp_path: Any) -> None:
    write_home(tmp_path)
    config = gcfg.load({**_PUBLIC, "approval_ttl_s": 900})
    late = replace(GOOD, approvals_timeout=900)
    unchecked = replace(GOOD, approvals_timeout=1, unchecked=("approvals.timeout",))
    report = admin.live_problems(config, tmp_path, probes(lambda _c: facts(default=late, work=unchecked)))
    assert not any("approval_ttl_s" in line for line in report.warnings + report.errors)
    zero = replace(GOOD, approvals_timeout=0)
    report = admin.live_problems(config, tmp_path, probes(lambda _c: facts(default=late, work=zero)))
    assert [line for line in report.errors if "approvals.timeout resolves to 0" in line]
    assert not any("approval_ttl_s" in line for line in report.warnings)
