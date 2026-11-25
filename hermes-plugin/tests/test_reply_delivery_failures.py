# SPDX-License-Identifier: Apache-2.0
"""Reply-channel delivery when the forward fails (``glasses.reply_delivery``): no runner, a moved Hermes internal,
an error result or a raise give one ``notice`` ``system`` and the full answer in the app, one log line with a code
from the fixed set, and no answer text, chat id or token in any log line. Fakes from ``test_reply_delivery``."""

from __future__ import annotations

import json
import logging
from types import SimpleNamespace

import pytest

from glasses import reply_delivery

from test_reply_delivery import (
    _choose,
    _external,
    _lookups,
    _mark_chat,
    _mark_text,
    _mark_tok,
    _mark_user,
    _send,
    _setup,
    _Spy,
    _world,
)

_failures = [
    ("no_runner", lambda runner: None),
    ("internal_missing", lambda runner: SimpleNamespace(config=runner.config)),  # no _authorization_adapter
    ("internal_missing", lambda runner: _without_configs(runner)),
    ("internal_missing", lambda runner: _raising_home(runner)),
    ("send_error", lambda runner: _with_spy(runner, _Spy(ok=False))),
    ("send_raised", lambda runner: _with_spy(runner, _Spy(raises=True))),
]


def _without_configs(runner):
    del runner._profile_configs
    return runner


def _raising_home(runner):
    def _boom(_key):
        raise RuntimeError(f"home {_mark_chat}")

    runner._profile_configs["work"].get_home_channel = _boom
    return runner


def _with_spy(runner, spy):
    runner._profile_adapters["work"]["telegram"] = spy
    return runner


@pytest.mark.parametrize(("code", "change"), _failures)
def test_a_failed_forward_gives_a_notice_and_the_full_answer(tmp_path, caplog, code, change):
    router, _ = _setup(tmp_path)
    runner, _spies = _world()
    text = f"line one {_mark_text}\n" * 300  # about 6000 bytes: three parts in the app
    with caplog.at_level(logging.DEBUG):
        frames = _send(router, "glasses:work", text, _lookups(change(runner)), reply_to="01JABCDEFGHJKMNPQRSTVWXYZ1")
    notice, *answer = frames
    assert notice["body"]["kind"] == "notice" and notice["body"]["notice"] == {"kind": "system"}
    assert notice["body"]["text"] == "Could not send to Telegram; the answer is here." and "corr" not in notice
    assert "".join(f["body"]["text"] for f in answer) == text and answer[-1]["body"]["final"] is True
    assert answer[0]["corr"] == "01JABCDEFGHJKMNPQRSTVWXYZ1"
    lines = [r.getMessage() for r in caplog.records if r.getMessage().startswith("reply channel delivered")]
    assert lines == [f"reply channel delivered platform=telegram lane=work profile=default outcome=failed:{code}"]
    assert code in reply_delivery.CODES
    for mark in (_mark_chat, _mark_tok, _mark_text):
        assert mark not in caplog.text and mark not in json.dumps(notice)


def test_a_send_that_raises_after_starting_counts_as_failed_once(tmp_path):
    router, _ = _setup(tmp_path)
    runner, spies = _world(work_spy={"raises": True})
    frames = _send(router, "glasses:work", "partly sent", _lookups(runner))
    assert len(spies["work"].calls) == 1 and _external(spies) == spies["work"].calls  # no second external send
    assert [f["body"]["kind"] for f in frames] == ["notice", "answer"] and frames[1]["body"]["text"] == "partly sent"


def test_the_log_names_platform_lane_profile_and_outcome_only(tmp_path, caplog):
    router, state = _setup(tmp_path)
    runner, _spies = _world()
    with caplog.at_level(logging.DEBUG):
        _send(router, "glasses:work", f"{_mark_text} {_mark_chat}", _lookups(runner))
        _send(router, "glasses:work", _mark_text, _lookups(None))
        _choose(state, "glasses")
        _send(router, "glasses:work", _mark_text, _lookups(runner))
    lines = [r.getMessage() for r in caplog.records if r.getMessage().startswith("reply channel delivered")]
    assert lines == [
        "reply channel delivered platform=telegram lane=work profile=work outcome=sent",
        "reply channel delivered platform=telegram lane=work profile=default outcome=failed:no_runner",
    ]
    for mark in (_mark_text, _mark_chat, _mark_user, _mark_tok, "work-home-5151", "default-home-6161"):
        assert mark not in caplog.text
