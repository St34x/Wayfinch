<!-- SPDX-License-Identifier: Apache-2.0 -->
# notifications

## Purpose
The app core's notification library (not a feature module; no `:modules:*` depends on it): the app's one
notification listener, its filter, the field extraction and the send queue that forwards phone notifications of the
apps he switched on into the glasses' own notification list. The app's process wiring sets
`PhoneNotificationListener.intake`; the glasses port's `GlassesNotifications` is the `NotificationSink`.

## Public API
- `PhoneNotificationListener` (manifest: disabled, unexported, the bind permission, one filter with only the listener
  action): `NAME`, `intake` (the process's `NotificationIntake`; none = every notification is ignored), `setEnabled`.
- `NotificationIntake(settings, ownPackage, queue, ownChannels, listenerSwitch)`: `sync()` (the component is on only while `notifications.enabled` is on and at least one app is on, or `ownChannels` is not empty), `revoked()` (queue and key map cleared, listener off, `notifications.apps` wiped to none), `close()`. Inside: the filter first on every posted notification (master, the apps one by one (none by default), a package name over 63 UTF-8 bytes (`package_too_long`, never sent), group summary, our own app, local-only, secret, ongoing / foreground service unless `notifications.include_ongoing`; no chat or sender check), then the texts are read and become fields: title = newest message's sender, else the title extra, else the app label; subtitle = conversation title, else the sub text extra, else empty; message = newest message, else big text, else text; display name = app label; the post time. Digit runs of 4-10 in title, subtitle and message are masked to `••••` (`notifications.mask_codes`) over the whole text. Nothing is cleaned or cut here: the driver's `NotificationText` (NF-1) cleans and cuts to the firmware caps, after the mask. Our own app is a source only on `ownChannels` (default none): the app passes its agent replies channel `app_channel_replies` ("Assistant replies", operator 2026-11-21), which is then on by default with no allowlist entry, under the same master switch and the same skips; every other notification of our app is dropped as `own`. The channel id is read from the post before any text. The system's per-channel switch of "Assistant replies" turns those notifications off on the phone and so on the glasses. The reply text on that channel is already only the start that fits one glasses pop-up screen when it is posted (`ReplyOneScreen` in the app module: `notifications.reply_screen_chars` characters, default 150, 0 = no cut; the chat keeps the whole reply), so this module cuts nothing of it and every other app's notification is untouched.
- `NotificationSendQueue(sink, idOf, settings, log)`: coalesced by notification key (an update replaces its waiting
  copy, keeps its place), one item at a time to the `NotificationSink`, the next after `released(key, failure)`; a
  failure is dropped with a log line, never retried, except a dead driver session: `reoffer(key, failure, heal)` sends
  the item once more after `heal` (the glasses wiring re-sends the controls; `notif retry` line);
  `notifications.queue_max` 0 (default) = no limit. A notification
  Android removed drops its waiting copy and reaches `NotificationSink.forget(key)` (the wiring releases the key in
  the driver's id map); nothing is sent to the glasses for it.
- `OutgoingNotification`: the fields for the driver; `toString` holds the byte count only.

## Invariants
- RAM only: no file, preference, database, backup, log text or network reference in this library (bytecode test
  `app/src/test/.../sat/NotificationHardRuleTest`); the one store write is the allowlist wipe on revocation.
- Log lines are the fixed `notif ...` lines with `msg_id`, counts and fixed words only, never a field, the package
  or the Android key.
- Never acts on a notification (no cancel, snooze, mark shown, action, reply, content / delete / full-screen intent,
  `PendingIntent.send*`), in this library or anywhere in our packages: bytecode and string-constant tests with planted
  negatives; this library reads only the key, package, post time, flags, visibility, channel id and the listed extras.
- Master off, an app switched off, access withdrawn and revocation clear the queue and the key map; master off, the
  last app switched off (while no own channel is a source), access withdrawn and revocation also disable the listener
  component. Items already on the glasses stay there.
- Reply notifications of our app (`:app`, `conversation/ReplyNotifier.kt`): An agent reply that lands in the Assistant chat (`ChatLog.replied`, every `msg.out`) while it is not looked at raises one notification of ours when its `final` part is in: channel `app_channel_replies` ("Assistant replies", default importance, created on the first reply), title = the agent's label, text = the whole joined reply (the shade shows its start; the glasses cut it to the firmware's 511-byte message cap with `…`), category message, no action, a tap opens the launcher screen. "Looked at" = that agent's chat on screen (`ChatLog.showing`) AND an activity of the app visible (process importance foreground); late answers, hand-off results and long answers are covered the same way; a replayed part and an agent switched off in the agent picker raise none. Debug and prototype builds (the release build has no chat yet). What a fresh install needs: nothing on the host, no server or plugin change and no chat platform besides the app; the notification permission the app already asks for at enrolment; for the glasses, Settings > Notifications on (off by default).
