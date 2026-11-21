# SPDX-License-Identifier: Apache-2.0
"""T1.354b: the ``approval.request`` builder (``glasses.approval_request``): source, surface, choice filter, allowlist,
``profile`` never serialised, ``summary`` and ``forText`` filters. SAT-GS-354-01/-02/-04 (builder and encoder
halves), -05, -07, -08. Each test names its planted negative.
"""

from __future__ import annotations

import json
from typing import Any

import pytest
from approval_rig import ALLOWLIST, MARKER, SCHEMA

from glasses.approval_request import (
    HERMES_GATEWAY_CHOICES,
    SUMMARY_MAX,
    Ask,
    BuildRefused,
    ask_of,
    build_request,
    filter_choices,
    filter_line,
    request_frame,
)
from glasses.envelope_encode import EncodeRefused, encode

WINDOW = (1_793_000_000.0, 1_793_000_300.0)
HEADER = ("01JABCDEFGHJKMNPQRSTVWXYZ0", "2026-11-07T02:00:00Z")


def built(ask: Ask, for_text: str | None = None) -> dict[str, Any]:
    body = build_request(ask, "appr-1", for_text, WINDOW)
    return json.loads(encode(request_frame(body, 3, HEADER), SCHEMA))["body"]


def gateway(command: str = "make test", offered: tuple[str, ...] = HERMES_GATEWAY_CHOICES) -> Ask:
    return Ask("hermes", "gateway", "sk-1", command, offered)


@pytest.mark.parametrize("source", ["root_side", "rule_of_two", "notify", "phone_skill", "", "Hermes"])
def test_a_source_other_than_hermes_is_refused_by_the_builder(source: str) -> None:
    """SAT-GS-354-01 builder half; planted: drop the source check -> builds -> red."""
    with pytest.raises(BuildRefused) as caught:
        build_request(Ask(source, "gateway", "sk", "ls"), "appr-1", None, WINDOW)
    assert caught.value.reason == "source"


@pytest.mark.parametrize("source", ["root_side", "rule_of_two", "notify", "phone_skill"])
def test_the_encoder_refuses_a_built_body_relabelled_with_another_source(source: str) -> None:
    """SAT-GS-354-01 encoder half: even a body patched after the builder never leaves."""
    body: Any = build_request(gateway(), "appr-1", None, WINDOW)
    body["source"] = source
    with pytest.raises(EncodeRefused):
        encode(request_frame(body, 3, HEADER), SCHEMA)


OFFERED = [
    HERMES_GATEWAY_CHOICES,
    ("once", "deny"),
    ("deny",),
    ("once",),
    ("always",),
    ("session", "always"),
    ("always", "session", "once"),
    (),
]


@pytest.mark.parametrize("offered", OFFERED)
@pytest.mark.parametrize("surface", ["gateway", "smart", "cli", "mcp-trust/x", "vault-payment", ""])
def test_choice_table_source_hermes_by_surface_and_offered_set(surface: str, offered: tuple[str, ...]) -> None:
    """SAT-GS-354-02 table (approval settings off/smart: Hermes then prompts no gateway card, surface ``smart`` is
    refused); planted: ``filter_choices`` returns the offered list -> ``always`` reaches the frame -> red."""
    ask = Ask("hermes", surface, "sk", "rm -rf build", offered)
    if surface != "gateway":
        with pytest.raises(BuildRefused):
            build_request(ask, "appr-1", None, WINDOW)
        return
    choices = built(ask)["choices"]
    assert choices[0] == "deny" and set(choices) <= {"deny", "once"}
    assert choices == (["deny", "once"] if "once" in offered else ["deny"])


@pytest.mark.parametrize("bad", [["deny", "always"], ["deny", "session"], ["once"], ["always", "once"]])
def test_always_session_or_no_deny_is_refused_at_encode(bad: list[str]) -> None:
    """SAT-GS-354-02/-04 encoder half: a body whose choices were changed after the filter is refused."""
    body: Any = build_request(gateway(), "appr-1", None, WINDOW)
    body["choices"] = bad
    with pytest.raises(EncodeRefused):
        encode(request_frame(body, 3, HEADER), SCHEMA)


def test_filter_choices_always_holds_deny() -> None:
    """SAT-GS-354-04; planted: drop the leading ``deny`` -> ``["once"]`` -> red."""
    for offered in OFFERED:
        assert "deny" in filter_choices(offered)


def test_extra_hermes_keys_never_reach_the_frame() -> None:
    """SAT-GS-354-05; planted: copy ``description`` into the body -> extra field / marker in the frame -> red."""
    kwargs = {"command": "make test", "surface": "gateway", "session_key": "sk", "reason": MARKER, "env": MARKER}
    kwargs |= {"argv_full": MARKER, "description": MARKER, "pattern_key": MARKER, "pattern_keys": [MARKER]}
    body = built(ask_of(kwargs))
    assert set(body) <= ALLOWLIST
    assert MARKER not in json.dumps(body)


def test_profile_cwd_detail_and_tool_are_never_serialised() -> None:
    """SAT-GS-354-08 builder half (and the 2026-11-06 decision: omit ``profile``); planted: copy the session's
    profile (``2work``, outside the wire pattern) into the body -> encode refuses / the key is present -> red."""
    body = built(gateway(), for_text="run the tests")
    assert set(body) == {"approvalId", "source", "summary", "choices", "requestedAt", "expiresAt", "forText"}
    assert body["source"] == "hermes"
    assert body["requestedAt"] == "2026-10-26T07:33:20Z" and body["expiresAt"] == "2026-10-26T07:38:20Z"


HOSTILE = "make\ntest\r\u202e\u200b\x85\x9b   a  ▶ ▷ ━ ◆ \u2066z\u2069\ufeff\u00ad\ud800 ｍａｋｅ"


def test_the_summary_is_one_filtered_line() -> None:
    """SAT-GS-354-07 (characters of SAT-GS-353-10); planted: identity ``filter_line`` -> red."""
    summary = built(gateway(HOSTILE))["summary"]
    assert summary == "make test a > > - * z make"
    for bad in ("\n", "\r", "\u202e", "\u200b", "\x85", "\x9b", "  ", "▶", "▷", "━", "◆", "\u2066", "\ufeff"):
        assert bad not in summary


@pytest.mark.parametrize("command", ["x" * 400, "ж" * 200, "a\u200b" * 301, "▶" * 260 + "z" * 50])
def test_a_long_summary_is_cut_with_the_marker_within_300_bytes(command: str) -> None:
    """SAT-GS-354-07; planted: cut without the marker, or cut before the filter -> red."""
    summary = built(gateway(command))["summary"]
    assert summary.endswith("…") and len(summary.encode()) <= SUMMARY_MAX
    assert filter_line("short", SUMMARY_MAX) == "short"


def test_an_empty_or_control_only_command_builds_nothing() -> None:
    with pytest.raises(BuildRefused) as caught:
        build_request(gateway("\n\u200b\u202e "), "appr-1", None, WINDOW)
    assert caught.value.reason == "summary"


def test_for_text_is_filtered_and_cut_to_200_bytes_or_left_out() -> None:
    """``forText`` passes the same filter (bidi refused by the schema) and is absent when empty."""
    assert built(gateway(), for_text="run \u202etests\nnow")["forText"] == "run tests now"
    long = built(gateway(), for_text="ж" * 150)["forText"]
    assert long.endswith("…") and len(long.encode()) <= 200
    assert "forText" not in built(gateway(), for_text="\u200b\n")
    assert "forText" not in built(gateway(), for_text=None)
