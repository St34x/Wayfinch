<!-- SPDX-License-Identifier: Apache-2.0 -->
# Example: reply channels

Where do answers and hand-off results go when you talk to your agents from the Wayfinch app or the glasses? To the
**reply channel**: by default the Wayfinch app itself; later, any other chat platform your Hermes gateway already
has, picked once on the phone. This folder holds neutral examples of the host-side pieces: a router profile prompt
excerpt, a Kanban sweep job with its schedule, and the plugin settings. No value in it belongs to a real deployment.

## What a fresh install needs

Nothing, for the default. With no example from this folder installed, no other chat platform configured and no
choice made, the reply channel is the app: a message sent to a `glasses:<lane>` chat reaches the phone app (that path
is built), and Hermes subscribes the chat a Kanban card was created from to that card's results
(`kanban.auto_subscribe_on_create`, on by default in Hermes). Install the pieces below only for what you want on
top: the [router prompt excerpt](router-profile-prompt.md) so the router agent never promises a channel the operator
did not choose, and the sweep so every open card of the router profile reports, in notify+wake mode, to exactly the
chosen channel. Picking another platform on the phone is planned (see the table).

## Who does what

| Piece | Who | Status |
|---|---|---|
| Router profile prompt: the reply-channel block of [router-profile-prompt.md](router-profile-prompt.md) | host admin (profile files are the host admin's) | example, ready to paste |
| The sweep job: [reply_channel_sweep.py](reply_channel_sweep.py) + a schedule ([crontab.example](crontab.example)) | host admin | example, checked against a fake `hermes` (below) |
| `SWEEP_TARGET_<PLATFORM>`: the operator chat on another platform, from the server's own config | host admin | only when another platform may be picked |
| A home channel for the default profile on every platform that may be picked (Hermes gateway config) | host admin | Hermes feature; needed by the planned plugin forwarding |
| Protocol frames for the channel list and the choice | plugin + app | planned |
| Offered-channel list, the choice file `<state dir>/reply-channel.json`, the per-turn "Reply channel" line, the settings of [plugin-config.example.yaml](plugin-config.example.yaml) | plugin | planned |
| Direct answers forwarded to a chosen non-app channel, a one-line note in the app | plugin | planned |
| Settings > Assistant > Replies on the phone (the app first, then the server's list) | phone app | planned |

Until the plugin side is built, the choice file does not exist and the sweep keeps the app. A host admin may write the
file by hand (`{"platform": "<platform>"}`, one key) to move **card results** to another platform; direct answers
still go to the app until their forwarding is built.

## The sweep: how it works

1. Read the choice: `<state dir>/reply-channel.json` (default `$HERMES_HOME/glasses/reply-channel.json`). Missing,
   unreadable, not exactly one `platform` key, or a malformed name = the app (`glasses`).
2. Resolve the target. App: platform `glasses`, chat id = the card's lane, so the target is `glasses:<lane>`. Another
   platform: the chat id from `SWEEP_TARGET_<PLATFORM>`; when that setting is missing, fall back to the app (one
   line on stderr). The target is always a variable of the host admin, never a value in the script.
3. List the open cards (`hermes kanban list --json`; terminal statuses `done`, `archived`, `failed`, `cancelled` are
   skipped; `SWEEP_MAX_AGE_DAYS`, off by default, narrows to recent cards). The sweep runs the command named by
   `SWEEP_HERMES` (default `hermes`, looked up on `PATH`). Under cron set it to the absolute path of your `hermes`
   command (`command -v hermes`, e.g. `/srv/hermes/.local/bin/hermes`): cron's `PATH` is `/usr/bin:/bin` and does
   not hold the directory the Hermes installer uses, so without it every run ends with `listing the cards failed`.
4. For each card take its lane: a `glasses` subscription's chat id (a card created on an app chat), else the router
   profile that created it (`SWEEP_ROUTER_PROFILES`, comma-separated, default `assistant`); the profile's name is
   then used as the lane (`glasses:<profile>`). Other cards are left alone. That second case therefore fits only
   when the front-desk lane and its profile have the same name. With [../config.example.yaml](../config.example.yaml)
   they differ (lane `assistant`, no route, so profile `default`): there only cards created from an app chat are
   swept; keep the default `SWEEP_ROUTER_PROFILES` rather than `default`, which would subscribe the lane-less chat
   `glasses:default`. The notifier profile of step 5 is the lane name unless `SWEEP_NOTIFIER_<PLATFORM>` is set (one
   value per platform, `GLASSES` included, used for every lane); set it when a lane and the profile that serves it
   have different names, as in that example.
5. Keep exactly one managed subscription: remove the app subscription of that lane or a configured other target
   when it is not the chosen one (`hermes kanban notify-unsubscribe`), then add the chosen one in `notify+wake` mode
   (`hermes kanban notify-subscribe ... --delivery-mode notify+wake --notifier-profile <profile>`), unless it is
   already there in that mode. In `notify+wake` mode the lane's agent is woken with the card result and answers in
   that chat itself. Subscriptions the sweep does not manage are never touched.
6. Log one line per change (card id, platform, lane, mode; never a chat id of another platform or any text). Exit 1
   when a `hermes` call failed.

`--dry-run` prints the `hermes` commands it would run and changes nothing. The `hermes kanban` subcommands and flags
it uses exist in the Hermes version this project tests against (`list --json`, `notify-list --json`,
`notify-subscribe` with `--delivery-mode` `notify`, `notify+wake` or `wake`, and `notify-unsubscribe`).

How it was checked: against a fake `hermes` command with six cards (open, done, created by another profile, already
subscribed): with no choice file it subscribed only the open router and app-chat cards to `glasses:<lane>`; with an
example platform chosen and its target set it moved them there and left the already-correct card alone; with the
target missing it kept the app; with an invalid file it read the app. It has not been run against a live board.

## Files

- [router-profile-prompt.md](router-profile-prompt.md): the prompt block for the router profile.
- [reply_channel_sweep.py](reply_channel_sweep.py): the sweep (Python 3.11+, standard library only).
- [crontab.example](crontab.example): a schedule line and the optional settings.
- [plugin-config.example.yaml](plugin-config.example.yaml): the planned plugin settings, the allowlist of channel
  names and the app default.

Not covered here: where approval requests go (a separate setting, planned).

Back to the [examples index](../README.md).
