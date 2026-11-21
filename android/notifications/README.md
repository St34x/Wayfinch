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
- `NotificationIntake(settings, ownPackage, queue, listenerSwitch)`: `sync()` (the component is on only while
  `notifications.enabled` is on and at least one app is on), `revoked()` (queue and key map cleared, listener off,
  `notifications.apps` wiped to none),
  `close()`. Inside: the filter first on every posted notification (master, the apps one by one (none by default), a
  package name over 63 UTF-8 bytes (`package_too_long`, never sent), group summary, our own app, local-only, secret,
  ongoing / foreground service unless `notifications.include_ongoing`; no chat or sender check), then the texts are
  read and become fields: title = newest message's sender, else the title extra; subtitle = conversation title;
  message = newest message, else big text, else text; display name = app label; the post time. Digit runs of 4-10 in
  title, subtitle and message are masked to `••••` (`notifications.mask_codes`) over the whole text. Nothing is
  cleaned or cut here: the driver's `NotificationText` (NF-1) cleans and cuts to the firmware caps, after the mask.
- `NotificationSendQueue(sink, idOf, settings, log)`: coalesced by notification key (an update replaces its waiting
  copy, keeps its place), one item at a time to the `NotificationSink`, the next after `released(key, failure)`; a
  failure is dropped with a log line, never retried; `notifications.queue_max` 0 (default) = no limit. A notification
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
  negatives; this library reads only the key, package, post time, flags, visibility and the listed extras.
- Master off, an app switched off, access withdrawn and revocation clear the queue and the key map; master off, the
  last app switched off, access withdrawn and revocation also disable the listener component. Items already on the
  glasses stay there.
