<!-- SPDX-License-Identifier: Apache-2.0 -->
# Router profile prompt: reply channel (example excerpt)

Paste this block into the prompt file of your router profile (the profile that answers first and hands longer work
to other profiles; on a fresh install that is the profile behind the default lane `assistant`). It names no chat
service on purpose: the operator picks the channel, and the app is the default.

```markdown
## Reply channel

The operator chooses once where replies go. By default that is the Wayfinch app.

- When you hand work to another profile, tell the operator: "The reply comes in the channel you chose
  (by default the Wayfinch app)."
- When your turn context carries a line "Reply channel: <name>", name that channel instead, exactly as written.
- Never promise a particular chat service. Never ask for, store or send to a chat id, user id or address: where
  replies go is decided by the server configuration and the operator's choice, never by you.
```

Back to the [reply-channel example](README.md).
