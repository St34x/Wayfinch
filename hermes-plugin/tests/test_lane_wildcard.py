# SPDX-License-Identifier: Apache-2.0
"""The wildcard device lane ``*`` (AC-2): the signer stores ``["*"]`` for a device, the plugin reads it as every lane
of the config ``lanes``, through one function (``registry_parse.granted_lanes``) applied where the signer's registry
is read (``SignerFileRegistry`` with ``grant``). Checked at the three places that use a device's lanes: the inbound
lane check (``lane_forbidden``), the outbound ``recipients`` and ``welcome`` (``lanes`` and ``agents``)."""

from __future__ import annotations

import json
from pathlib import Path

import pytest
from server_helpers import SCHEMA
from signer_registry_helpers import FP, SIGNER_UID, publish

from glasses import inbound, outbound, registry_signer_file, server_session
from glasses.config_values import build
from glasses.lane_agents import AgentNames
from glasses.registry import Device
from glasses.registry_parse import WILDCARD_LANE, InvalidDeviceError, check_lanes, granted_lanes
from glasses.registry_signer_file import SignerFileRegistry

from test_lane_agents import ROUTES

_CONFIG = ("assistant", "work", "lab")
_OUTSIDE = "elsewhere"  # a valid lane name that is not in the config lanes


def _cfg(lanes: tuple[str, ...]) -> object:
    return build({"lanes": list(lanes), "home_lane": lanes[0] if lanes else ""})


def _device(tmp_path: Path, device_lanes: tuple[str, ...], config_lanes: tuple[str, ...] | None) -> Device:
    """The published device as the plugin reads it: the signer's file, granted against *config_lanes*."""
    _target, _device, token = publish(tmp_path, lanes=device_lanes)
    found, _tombstoned = SignerFileRegistry(tmp_path / "public", SIGNER_UID, grant=config_lanes).lookup(token, FP)
    assert found is not None
    return found


def _lane_ok(device: Device, lane: str | None, config_lanes: tuple[str, ...]) -> bool:
    frame = {"type": "msg.in", "body": {"text": "q"}, **({"lane": lane} if lane else {})}
    return inbound.lane_of(frame, device.lanes, _cfg(config_lanes)) == (lane or config_lanes[0])


# ---------------------------------------------------------------------------------------------------------------------
# the one function
# ---------------------------------------------------------------------------------------------------------------------


@pytest.mark.parametrize(
    ("device_lanes", "config_lanes", "granted"),
    [
        (("*",), _CONFIG, _CONFIG),  # every config lane, in config order
        (("*",), (), ()),  # nothing to grant: never "everything"
        ((), _CONFIG, ()),  # no lanes stays no lanes
        ((), (), ()),
        (("work", _OUTSIDE), (), ("work", _OUTSIDE)),  # explicit list, config lanes []: as today
        (("work", _OUTSIDE), _CONFIG, ("work",)),  # explicit list: only lanes the config also has
        ((_OUTSIDE, "*", "work"), _CONFIG, _CONFIG),  # mixed: the wildcard expands, names intersect, no repeats
        ((_OUTSIDE, "*"), (), (_OUTSIDE,)),  # mixed, config lanes []: the wildcard adds nothing
    ],
)
def test_granted_lanes(device_lanes, config_lanes, granted):
    assert granted_lanes(device_lanes, config_lanes) == granted


def test_the_registry_accepts_the_wildcard_and_still_refuses_every_other_non_lane():
    assert WILDCARD_LANE == "*"
    assert check_lanes(["*"]) == ["*"] and check_lanes(["*", "work"]) == ["*", "work"]
    for bad in (["**"], ["*", "*"], ["work*"], [" *"], ["Work"]):
        with pytest.raises(InvalidDeviceError):
            check_lanes(bad)


def test_the_signers_file_is_granted_against_the_config_lanes_and_raw_without_grant(tmp_path):
    _target, _device, token = publish(tmp_path, lanes=("*",))
    granted = SignerFileRegistry(tmp_path / "public", SIGNER_UID, grant=_CONFIG)
    raw = SignerFileRegistry(tmp_path / "public", SIGNER_UID)
    assert granted.lookup(token, FP)[0].lanes == _CONFIG
    assert [d.lanes for d in granted.list()] == [_CONFIG]
    assert [d.lanes for d in raw.list()] == [("*",)]  # glasses-admin list shows what the signer stored


def test_the_factory_grants_against_the_config_lanes_unless_asked_for_the_raw_file(tmp_path, monkeypatch):
    _target, _device, _token = publish(tmp_path, lanes=("*",))
    monkeypatch.setattr(registry_signer_file, "signer_user_uid", lambda _cfg: SIGNER_UID)
    monkeypatch.setattr(registry_signer_file, "public_file", lambda _cfg, name: tmp_path / "public" / name)
    cfg = _cfg(_CONFIG)
    assert [d.lanes for d in registry_signer_file.signer_file_registry(cfg).list()] == [_CONFIG]
    raw = registry_signer_file.signer_file_registry(cfg, grant=False)
    assert [d.lanes for d in raw.list()] == [("*",)]


# ---------------------------------------------------------------------------------------------------------------------
# (i) the inbound lane check: lane_forbidden
# ---------------------------------------------------------------------------------------------------------------------


def test_inbound_the_wildcard_reaches_every_config_lane_and_no_other(tmp_path):
    device = _device(tmp_path, ("*",), _CONFIG)
    assert all(_lane_ok(device, lane, _CONFIG) for lane in (*_CONFIG, None))  # None: the home lane
    assert not _lane_ok(device, _OUTSIDE, _CONFIG)


def test_inbound_the_wildcard_with_empty_config_lanes_is_refused(tmp_path):
    device = _device(tmp_path, ("*",), ())
    assert device.lanes == ()
    assert inbound.lane_of({"type": "msg.in", "lane": "work", "body": {}}, device.lanes, _cfg(())) is None
    assert inbound.lane_of({"type": "msg.in", "lane": _OUTSIDE, "body": {}}, device.lanes, _cfg(())) is None


def test_inbound_no_device_lanes_is_refused_as_today(tmp_path):
    device = _device(tmp_path, (), _CONFIG)
    assert not any(_lane_ok(device, lane, _CONFIG) for lane in (*_CONFIG, _OUTSIDE, None))


@pytest.mark.parametrize(
    ("config_lanes", "allowed", "refused"),
    [(_CONFIG, ("work",), ("lab", _OUTSIDE)), ((), ("work", _OUTSIDE), ("lab",))],
)
def test_inbound_an_explicit_list_works_as_today(tmp_path, config_lanes, allowed, refused):
    device = _device(tmp_path, ("work", _OUTSIDE), config_lanes)
    cfg = _cfg(config_lanes)
    for lane in allowed:
        assert inbound.lane_of({"type": "msg.in", "lane": lane, "body": {}}, device.lanes, cfg) == lane
    for lane in refused:
        assert inbound.lane_of({"type": "msg.in", "lane": lane, "body": {}}, device.lanes, cfg) is None


# ---------------------------------------------------------------------------------------------------------------------
# (ii) the outbound recipients
# ---------------------------------------------------------------------------------------------------------------------


def _recipients(tmp_path: Path, device_lanes: tuple[str, ...], config_lanes: tuple[str, ...], lane: str) -> list[str]:
    _target, _device, _token = publish(tmp_path, lanes=device_lanes)
    devices = SignerFileRegistry(tmp_path / "public", SIGNER_UID, grant=config_lanes).list()
    return outbound.recipients(devices, lane)[0]


@pytest.mark.parametrize("lane", _CONFIG)
def test_recipients_the_wildcard_gets_every_config_lane(tmp_path, lane):
    assert len(_recipients(tmp_path, ("*",), _CONFIG, lane)) == 1


@pytest.mark.parametrize(
    ("device_lanes", "config_lanes", "lane"),
    [
        (("*",), _CONFIG, _OUTSIDE),  # a lane outside the config is never reached through the wildcard
        (("*",), (), "work"),  # nothing to grant
        (("*",), (), "*"),  # the wildcard itself is no lane
        ((), _CONFIG, "work"),  # no lanes, as today
    ],
)
def test_recipients_refused(tmp_path, device_lanes, config_lanes, lane):
    assert _recipients(tmp_path, device_lanes, config_lanes, lane) == []


@pytest.mark.parametrize(("config_lanes", "lane", "count"), [((), _OUTSIDE, 1), ((), "work", 1), (_CONFIG, "lab", 0)])
def test_recipients_an_explicit_list_works_as_today(tmp_path, config_lanes, lane, count):
    assert len(_recipients(tmp_path, ("work", _OUTSIDE), config_lanes, lane)) == count


# ---------------------------------------------------------------------------------------------------------------------
# (iii) welcome: lanes and agents
# ---------------------------------------------------------------------------------------------------------------------


def _welcome_body(device: Device) -> dict:
    names = AgentNames(ROUTES)
    names.hello(device.device_id, 2)
    frame = server_session._welcome(device, 1, 30, names)
    assert SCHEMA.is_valid(json.loads(json.dumps(frame)))
    body: dict = frame["body"]
    return body


def test_welcome_with_the_wildcard_lists_exactly_the_config_lanes_and_their_agents(tmp_path):
    body = _welcome_body(_device(tmp_path, ("*",), _CONFIG))
    assert body["lanes"] == list(_CONFIG)
    assert body["agents"] == [
        {"lane": "assistant", "profile": "default"},
        {"lane": "work", "profile": "work"},
        {"lane": "lab", "profile": "lab"},
    ]


def test_welcome_with_the_wildcard_and_empty_config_lanes_has_no_lane_and_no_agent(tmp_path):
    body = _welcome_body(_device(tmp_path, ("*",), ()))
    assert body["lanes"] == [] and "agents" not in body


def test_welcome_without_device_lanes_is_as_today(tmp_path):
    body = _welcome_body(_device(tmp_path, (), _CONFIG))
    assert body["lanes"] == [] and "agents" not in body


def test_welcome_an_explicit_list_with_empty_config_lanes_is_as_today(tmp_path):
    body = _welcome_body(_device(tmp_path, ("work", _OUTSIDE), ()))
    assert body["lanes"] == ["work", _OUTSIDE]
    assert body["agents"] == [{"lane": "work", "profile": "work"}, {"lane": _OUTSIDE, "profile": "default"}]


def test_ac35_welcome_agents_are_the_device_lanes_times_the_config_lanes_and_the_rest_is_refused(tmp_path):
    config_lanes = ("assistant", "work", "lab")  # a, b, c
    device = _device(tmp_path, ("assistant", "work", _OUTSIDE), config_lanes)  # a, b, x
    body = _welcome_body(device)
    assert [item["lane"] for item in body["agents"]] == ["assistant", "work"]
    for lane in ("lab", _OUTSIDE):  # c and x: lane_forbidden, whatever the phone's switches say
        assert inbound.lane_of({"type": "msg.in", "lane": lane, "body": {}}, device.lanes, _cfg(config_lanes)) is None


# ---------------------------------------------------------------------------------------------------------------------
# the setup note states what the code does
# ---------------------------------------------------------------------------------------------------------------------

_NOTE = Path(__file__).resolve().parents[2] / "docs" / "agent-lanes.md"


def _cell(text: str) -> tuple[str, ...]:
    """A granted-lanes cell of the note's table: ``none...`` or comma-separated names, each before any ``(``."""
    text = text.strip()
    return () if text.startswith("none") else tuple(part.split("(")[0].strip() for part in text.split(","))


def test_s3_the_setup_note_table_is_what_granted_lanes_gives():
    rows = [line for line in _NOTE.read_text(encoding="utf-8").splitlines() if line.startswith("| `[")]
    assert len(rows) == 5
    for row in rows:
        stored, with_config, without = (cell.strip() for cell in row.strip("|").split("|"))
        device_lanes = tuple(json.loads(stored.strip("`")))
        assert granted_lanes(device_lanes, ("assistant", "default", "work")) == _cell(with_config), row
        assert granted_lanes(device_lanes, ()) == _cell(without), row


def test_s3_the_setup_note_needs_no_re_enrolment_and_names_nothing_of_a_host():
    text = " ".join(_NOTE.read_text(encoding="utf-8").split())
    assert "No re-enrolment and no new key are needed" in text and "plan one re-enrolment" not in text
    assert "glasses.example.com" in text and "front" + "desk" not in text
