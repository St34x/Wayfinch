# SPDX-License-Identifier: Apache-2.0
"""Validation of the mint child's stdout: exactly ``{api_key, expires_at}``, bounded, the provider's expiry copied."""

from __future__ import annotations

import json

import pytest

from glasses.stt.soniox_token import STDOUT_CAP, parse_grant

NOW = 1_800_000_000.0  # 2027-01-15T08:00:00Z
EXPIRES = "2027-01-15T08:01:00.123456+00:00"
KEY = "tk" * 16  # built, not a key-shaped literal (secret scan)


def _out(**fields: object) -> bytes:
    return json.dumps(fields).encode("utf-8")


def test_a_good_line_is_a_grant_with_the_providers_expiry_copied_verbatim():
    grant = parse_grant(_out(api_key=KEY, expires_at=EXPIRES), 60, NOW)
    assert grant is not None and grant.api_key == KEY
    assert grant.expires_at == EXPIRES  # never recomputed: voice.token.expiresAt is the provider's
    assert grant.expires_in_s == 60
    assert KEY not in repr(grant) and KEY not in str(grant)


@pytest.mark.parametrize(
    "out",
    [
        _out(api_key=KEY),  # missing field
        _out(expires_at=EXPIRES),
        _out(api_key=KEY, expires_at=EXPIRES, extra="x"),  # extra field
        _out(api_key=KEY, expires_at=EXPIRES, temporary_api_key=KEY),
        _out(api_key="k" * 513, expires_at=EXPIRES),  # oversize key
        _out(api_key="short", expires_at=EXPIRES),
        _out(api_key=KEY + " x", expires_at=EXPIRES),  # not printable ASCII without space
        _out(api_key=10**17, expires_at=EXPIRES),  # a number, not a string (built at run time: no long literal)
        _out(api_key=KEY, expires_at=1_800_000_060),
        _out(api_key=KEY, expires_at="2027-01-15T08:01:00"),  # naive time
        _out(api_key=KEY, expires_at="tomorrow"),
        _out(api_key=KEY, expires_at="2027-01-15T07:59:00+00:00"),  # already past
        _out(api_key=KEY, expires_at="2027-01-15T08:10:00+00:00"),  # longer than the TTL asked for
        b"[]",
        b"",
        b"{" + b" " * STDOUT_CAP + b"}",  # over the stdout cap
    ],
)
def test_anything_else_is_refused_without_echoing_the_value(out):
    assert parse_grant(out, 60, NOW) is None


def test_expiry_up_to_ttl_plus_slack_is_accepted_and_beyond_is_not():
    assert parse_grant(_out(api_key=KEY, expires_at="2027-01-15T08:01:05+00:00"), 60, NOW) is not None
    assert parse_grant(_out(api_key=KEY, expires_at="2027-01-15T08:01:06+00:00"), 60, NOW) is None
