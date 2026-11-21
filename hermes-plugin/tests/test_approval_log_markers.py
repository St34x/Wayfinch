# SPDX-License-Identifier: Apache-2.0
"""No approval text in any log record of the ``glasses`` loggers, audit line included: a marker in the command (also
past the 4000-byte deny-only limit, so ``detail`` is built), in the user's ``msg.in`` text (``forText``) and in the
error text of a failing store, a profile lookup or the outbox, driven through build, answer (phone and refused
``via``), expiry, refusal and store failure. Ids, choices and outcome codes may be logged."""

from __future__ import annotations

import asyncio
import dataclasses
import logging
from collections.abc import Iterator
from typing import Any

import pytest
from approval_rig import CHAT, Rig, ask, make_rig, reset, turn

from glasses import status_wiring

_MARKER = "QZX-APPROVAL-TEXT-4471"


@pytest.fixture(autouse=True)
def _unbound() -> Iterator[None]:
    yield
    reset()


@pytest.fixture(name="rig")
def _rig_fixture(caplog: pytest.LogCaptureFixture) -> Rig:
    caplog.set_level(logging.DEBUG, logger="glasses")
    return make_rig()


def _logged(caplog: pytest.LogCaptureFixture) -> str:
    records = [r for r in caplog.records if r.name.startswith("glasses")]
    assert records, "nothing was logged: the check would be vacuous"
    return "\n".join(f"{r.getMessage()} {r.args!r} {r.exc_text or ''}" for r in records)


def _answer(rig: Rig, via: str, choice: str = "once") -> str:
    body: Any = {"approvalId": rig.requests()[-1]["body"]["approvalId"], "choice": choice, "via": via}
    return status_wiring.answer(("assistant",), body)


def test_build_answer_and_refused_via_log_no_text(rig: Rig, caplog: pytest.LogCaptureFixture) -> None:
    status_wiring.note_msg_in(CHAT, "m1", f"please {_MARKER}")
    turn("turn_start", "m1")

    def _lookup(_chat: str, _user: str) -> str:
        raise RuntimeError(_MARKER)

    rig.hub.deps.profile = _lookup
    ask(rig, f"rm {_MARKER} " + "x" * 5_000)
    body = rig.requests()[-1]["body"]
    assert _MARKER in body["detail"] and _MARKER in body["forText"] and body["choices"] == ["deny"]
    assert _answer(rig, "glasses") == "via" and _answer(rig, "phone") == "unoffered_denied"
    assert _MARKER not in _logged(caplog)


def test_expiry_and_a_refused_prompt_log_no_text(rig: Rig, caplog: pytest.LogCaptureFixture) -> None:
    ask(rig, f"make {_MARKER}")
    approval_id = rig.requests()[-1]["body"]["approvalId"]
    expires = rig.hub.desk.card(approval_id).expires  # type: ignore[union-attr]
    rig.hub.desk._ports = dataclasses.replace(rig.hub.desk._ports, wall=lambda: expires)
    rig.hub.approval_expire()
    rig.fire("pre_approval_request", command=_MARKER, surface="smart", session_key="sk-2")
    rig.fire("pre_approval_request", command=_MARKER, surface="gateway", session_key="sk-3", pattern_keys=["none"])
    assert rig.hub.desk.card(approval_id) is None
    assert _MARKER not in _logged(caplog)


def test_a_store_failure_logs_no_text(rig: Rig, caplog: pytest.LogCaptureFixture) -> None:
    def _broken(_lane: str, _build: object) -> None:
        raise RuntimeError(_MARKER)

    rig.hub.deps.store = _broken
    ask(rig, f"make {_MARKER}")

    async def _failing(_lane: str, build: Any) -> bool:
        build("d1", 1)
        raise OSError(_MARKER)

    async def _main() -> None:
        store = status_wiring.outbox_store(_failing)
        store("assistant", lambda _d, _s: _MARKER)
        await asyncio.sleep(0)
        await asyncio.sleep(0)

    asyncio.run(_main())
    assert "not stored (OSError)" in _logged(caplog)
    assert _MARKER not in _logged(caplog)
