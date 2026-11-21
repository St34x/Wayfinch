# SPDX-License-Identifier: Apache-2.0
"""The README section "HTTP `/enroll`" is the phone's contract for the enrolment request: it is read here and pinned
to the relay's code, so the documented key set, body cap, status codes and numbers cannot drift from
``glasses.enroll``. The codes the relay can produce are read from its source (every ``web.HTTP*`` it raises, the
``200`` of ``json_response`` and every integer literal ``status=`` keyword), not from a second hand-kept list."""

from __future__ import annotations

import ast
import re
from pathlib import Path

from aiohttp import web

from glasses import enroll
from glasses import signer_protocol as proto

README = (Path(__file__).resolve().parents[2] / "protocol" / "README.md").read_text(encoding="utf-8")
HEADING = "\n## HTTP `/enroll`\n"
METHOD_NOT_ALLOWED = web.HTTPMethodNotAllowed.status_code  # documented in the request row, not the status table


def section() -> str:
    assert README.count(HEADING) == 1, "protocol/README.md needs exactly one section 'HTTP `/enroll`'"
    return README.split(HEADING, 1)[1].split("\n## ", 1)[0]


def table(header: str) -> str:
    return section().split(header, 1)[1].split("\n\n", 1)[0]


def relay_codes() -> set[int]:
    """Every status ``enroll.py`` can answer: ``web.HTTP<Name>`` it names (the call or class is the source of the code),
    ``200`` from ``json_response``, and every integer literal ``status=`` keyword of any call
    (``web.Response(status=418)``, ``json_response(..., status=202)``). It cannot see a status computed at run time
    (``status=code``, ``status=base + 1``, ``**kwargs``) or one set through ``set_status(...)``: keep such a status
    out of ``enroll.py`` or name it as a ``web.HTTP*`` class."""
    tree = ast.parse(Path(enroll.__file__).read_text(encoding="utf-8"))
    names = {
        node.attr
        for node in ast.walk(tree)
        if isinstance(node, ast.Attribute) and isinstance(node.value, ast.Name) and node.value.id == "web"
    }
    codes = {getattr(web, name).status_code for name in names if name.startswith("HTTP") and name != "HTTPException"}
    literal = {
        keyword.value.value
        for node in ast.walk(tree)
        if isinstance(node, ast.Call)
        for keyword in node.keywords
        if keyword.arg == "status"
        and isinstance(keyword.value, ast.Constant)
        and type(keyword.value.value) is int  # not bool
    }
    assert "json_response" in names, "the 200 answer moved: update this pin"
    return codes | literal | {web.HTTPOk.status_code}


def test_the_documented_body_keys_equal_the_relay_keys() -> None:
    documented = re.findall(r"^\| `([^`]+)` \|", table("| key | value |"), re.MULTILINE)
    assert len(documented) == len(set(documented))
    assert set(documented) == enroll._KEYS


def test_the_documented_body_cap_equals_the_relay_cap() -> None:
    caps = re.findall(r"^\| body cap \| [^|]*?`(\d+)`", section(), re.MULTILINE)
    assert [int(cap) for cap in caps] == [enroll.BODY_CAP]


def test_the_documented_status_rows_equal_the_codes_the_relay_can_produce() -> None:
    documented = {int(code) for code in re.findall(r"^\| `(\d{3})` \|", table("| status | meaning |"), re.MULTILINE)}
    assert documented == relay_codes() - {METHOD_NOT_ALLOWED}, "a code was added to or dropped from the relay or README"


def test_the_405_is_named_in_the_request_row_as_the_relays() -> None:
    row = next(line for line in table("| part | rule |").splitlines() if line.startswith("| request |"))
    assert f"the relay answers any other one with `{METHOD_NOT_ALLOWED}`" in row
    assert METHOD_NOT_ALLOWED in relay_codes()


def test_the_numbers_in_the_section_are_the_relay_numbers() -> None:
    text = section()
    assert f"up to {proto.ENROL_TIMEOUT_S:.0f} s" in text
    assert f"({enroll.RateLimiter()._per_minute} a minute in total)" in text
    words = {1: "one", 2: "two", 3: "three"}
    assert enroll.MAX_IN_FLIGHT in words, f"MAX_IN_FLIGHT is {enroll.MAX_IN_FLIGHT}: extend the table `words` here"
    assert words[enroll.MAX_IN_FLIGHT] + " enrolments already running" in text
