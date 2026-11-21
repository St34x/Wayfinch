# SPDX-License-Identifier: Apache-2.0
"""T1.221 QA: megabyte commands made of redirections, read in linear time (acceptance 8). No Hermes."""

from __future__ import annotations

import time

import pytest

from glasses import handoff_policy as hp

WORKER = hp.Context(worker=True, glasses=True)
SESSION = hp.Context(worker=False, glasses=True, own_profile="assistant")
HK = "hermes kanban create y"


def _timed(command: str, ctx: hp.Context) -> tuple[bool, float]:
    started = time.perf_counter()
    result = hp.decide("terminal", {"command": command}, ctx).refuse
    return result, time.perf_counter() - started


LONG = {  # each about 1 MB, a hand-off at the end or the start
    "redirections before": ">1 " * 350_000 + HK,
    "dup before": "2>&1 " * 200_000 + HK,
    "glued word before": ">&2file " * 120_000 + HK,
    "fd move before": "10>&2- " * 150_000 + HK,
    "both streams before": "&>f " * 250_000 + HK,
    "redirections after": HK + " >1" * 350_000,
    "digits then dash": ">&" + "9" * 1_000_000 + "- " + HK,
    "digits then dash and word": ">&" + "9" * 1_000_000 + "-x " + HK,
    "digits then word": ">&" + "9" * 1_000_000 + "f " + HK,
    "digits before operator": "9" * 1_000_000 + ">f " + HK,
    "blank runs": "\t" * 500_000 + ">1" + "\n" * 500_000 + HK,
    "close forms": ">&- " * 330_000 + HK,
    "fd move chain": ">&" + "2-" * 500_000 + " " + HK,
    "odd single quotes": "'" * 999_999 + HK,
    "odd double quotes": '"' * 999_999 + HK,
}


@pytest.mark.parametrize("name", sorted(LONG))
def test_a_megabyte_redirection_command_is_read_in_linear_time_and_refused(name):
    for ctx in (WORKER, SESSION):
        result, seconds = _timed(LONG[name], ctx)
        assert result, name
        assert seconds < 5, f"{name}: {seconds:.1f}s"


@pytest.mark.xfail(
    strict=True,
    reason="functional bug, pre-existing (the base behaves the same, not T1.221): `_is_wrapper` runs `[\\d.]+$` on the "
    "command word, quadratic for a long run of digits ending in another character (80 000 digits: 70 s; 1 MB: hours)",
)
def test_a_long_digit_word_ending_in_a_letter_is_read_in_linear_time():
    _, seconds = _timed("9" * 12_000 + "x " + HK, WORKER)
    assert seconds < 0.5, f"{seconds:.1f}s"
