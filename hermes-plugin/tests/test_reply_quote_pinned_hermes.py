# SPDX-License-Identifier: Apache-2.0
"""A ``msg.in.replyTo`` against the pinned Hermes: the real ``GlassesAdapter`` in the Hermes venv (``.local/venv314``,
clone at ``HERMES_REF``) builds the pinned ``MessageEvent`` with ``reply_to_message_id``, ``reply_to_text`` and
``reply_to_is_own_message`` for a level-5 device, and the pinned gateway's own ``_prepend_inbound_reply_context``
(``gateway/run_inbound.py``) turns it into ``[Replying to your previous message: "..."]`` / ``[Replying to: "..."]``
above the text; a level-4 device's quote gives a plain text event. Skipped (named reason) without the venv; the setup
of ``test_inbound_pinned_hermes.py`` (scratch ``HERMES_HOME``, no gateway, no network)."""

from __future__ import annotations

from test_inbound_pinned_hermes import DEVICE_ID, SETUP, _run

QUOTED_ID = "01JABCDEFGHJKMNPQRSTVWXYZ7"
QUOTE = "Build 412 is green.\nTwo tests were flaky."

RUNNER = (
    SETUP
    + f"""
def reply_frame(frame_id, author, level):
    frame = msg_in(frame_id, "work", text="rerun them")
    frame["body"]["replyTo"] = {{"id": {QUOTED_ID!r}, "author": author, "kind": "text",
                                 "text": {QUOTE!r} + "\\x07\\x00"}}
    assert schema.is_valid(frame), list(schema.iter_errors(frame))
    return frame

async def main():
    adapter.router.names.hello(device.device_id, 5)
    await adapter.router.on_frame(device, reply_frame("01JABCDEFGHJKMNPQRSTVWXYZ2", "agent", 5))
    await adapter.router.on_frame(device, reply_frame("01JABCDEFGHJKMNPQRSTVWXYZ3", "user", 5))
    adapter.router.names.hello(device.device_id, 4)
    await adapter.router.on_frame(device, reply_frame("01JABCDEFGHJKMNPQRSTVWXYZ4", "agent", 4))
    await adapter.disconnect()

asyncio.run(main())
own, mine, old = seen
prefix = GatewayRunner._prepend_inbound_reply_context
print(json.dumps({{
    "event_class": all(type(e) is hermes_event.MessageEvent for e in seen),
    "own": [own.reply_to_message_id, own.reply_to_text, own.reply_to_is_own_message, own.user_id, own.text],
    "mine": [mine.reply_to_message_id, mine.reply_to_is_own_message],
    "old": [old.reply_to_message_id, old.reply_to_text, old.text],
    "own_prompt": prefix(own, own.source, own.text),
    "mine_prompt": prefix(mine, mine.source, mine.text),
    "old_prompt": prefix(old, old.source, old.text),
    "sent": sent,
}}))
"""
)


def test_pinned_hermes_shows_the_quote_as_its_native_reply_context():
    result = _run(RUNNER)
    assert result["event_class"], result
    assert result["own"] == [QUOTED_ID, QUOTE, True, DEVICE_ID, "rerun them"]  # the escape code removed
    assert result["mine"] == [QUOTED_ID, False]
    assert result["old"] == [None, None, "rerun them"]  # level 4: plain text, no reply context
    assert result["own_prompt"] == f'[Replying to your previous message: "{QUOTE}"]\n\nrerun them'
    assert result["mine_prompt"] == f'[Replying to: "{QUOTE}"]\n\nrerun them'
    assert result["old_prompt"] == "rerun them"
    assert result["sent"] == []  # nothing refused
