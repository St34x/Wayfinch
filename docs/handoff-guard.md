<!-- SPDX-License-Identifier: Apache-2.0 -->
# Hand-off loop guard

Part of [architecture.md](architecture.md) section 2.3 (slow work and later pushes), kept in its own file for the
400-line size limit.

**A hand-off is one hop** (hand-off loop guard, built). The hook is a safety net against confused agents, not a
sandbox. The plugin registers a `pre_tool_call` hook. A Kanban worker is guarded when its own task, or a task up its
creator chain (8 levels), has a `glasses` notify subscription or was created by a profile listed in
`plugins.entries.glasses.settings.handoff_origin_profiles` (the front-desk profile), so dropping the subscription
does not lift the guard for cards made by that profile or, through a Hermes tool, inside a guarded worker. **Residual,
direct-lane cards:** a card made by a glasses session of a directly served worker profile (`glasses:work`,
`glasses:default`) is anchored by its `glasses` subscription alone (its creator is that profile, not a listed origin,
and a session has no task, so there is no chain). The worker can remove that subscription with a command the text
match does not read, and Hermes drops it itself after 30 idle days on a done or blocked task, after repeated send
failures, or when the automatic
subscribe fails; the card's worker is then **unguarded**. The strict xfail
`test_a_lane_card_whose_worker_removed_the_subscription_is_still_guarded`
(`hermes-plugin/tests/test_handoff_guard_live_scope.py`) pins it. The control for those cards is the out-of-process
guard of the operator's admin agent (origin attestation, stage 1; planned: T1.218-T1.220), not this hook. The creator
chain is recorded only when a Hermes tool makes the card: `hermes kanban create`
in a worker's terminal records none (the pinned Hermes refuses it there; a command that removes that fence leaves a
card with an unguarded worker). A guarded worker's `kanban_create` (any assignee), `kanban_request_review` with a reviewer and any
`kanban_*` tool the plugin does not know are refused and its own task is blocked with a `loop-guard:` reason, which
Kanban delivers to the creating lane as a blocked notice (its glasses banner is planned). A terminal command whose
`hermes kanban <action>` is not a read or own-task action is refused with a plain error; the task keeps running. In a
glasses session a hand-off action anywhere in a chained command is refused. That rule is a best-effort text match for
the usual forms (quote fragments and `$'...'` quotes, line continuations and comments, `python -m`, `sudo`, `bash -c`,
`$(...)` and backticks also inside double quotes, assignments, leading redirections (except a named descriptor,
`{fd}>f hermes ...`, and `coproc`, which are not read), any prefix of `--board`,
`$h kanban ...`), not a closed list.
Known misreads, an accepted residual (the operator accepted it on 2026-11-01): bash runs a
`hermes kanban create` that the match allows in a glasses session, in five forms: (1) a `#` right after a close form
such as `>&-`,
followed by a line continuation; (2) a backslash-newline in single quotes inside backticks; (3) an ANSI-C escape in
the command word inside double quotes; (4) an ANSI-C or locale quote in a nested command inside double quotes;
(5) a double quote inside `"$(...)"` before a comment that ends in a backslash. A prompt-injected agent in a
glasses session can use them to hide a hand-off; a strict xfail test pins each, and no fix is scheduled.
A command that names `kanban` (in any quoting) and cannot be followed (unclosed
quote, nesting deeper than the match reads, a blank other than space, tab or newline) is refused as unreadable; so is
a heredoc body or a `#` comment with an odd quote mark that names `kanban` (known over-refusal; fix planned: T1.224).
A word with `$` after a wrapper (`$h`, `${h}`, `"$(which hermes)"`) counts as `hermes`, so a
worker also gets a plain error for
commands such as `sudo -u "$USER" grep kanban create.log` (known over-refusal). Not read: a variable that holds only
part of the command, scripts, encoded commands, launchers outside the wrapper list (`su -c`, `busybox`, `find -exec`,
`parallel`), `$(which hermes)` / `$(command -v hermes)` unquoted or in backticks as the command word, also after a
wrapper
(`sudo $(which hermes) kanban create y`), text piped into a shell
(`echo '...' | sh`), `python -c` code that starts the command itself (`os.system`, `subprocess`), shell functions,
aliases, renamed links or copies of the executable, and the
tools and commands that start work outside Kanban: `execute_code`, `process_manage`, `cronjob_manage` (a relaying
worker's create or update excepted, see the relay paragraph), `hermes cron`,
`hermes chat` and
`hermes -z` are **unguarded hand-off routes** (the out-of-process guard of the operator's admin agent is planned to
cover them: T1.218-T1.220, not verified by this project). Also allowed in a glasses session today, each pinned by a
strict xfail test: words built by `${IFS}` or
brace expansion (`hermes${IFS}kanban${IFS}create`, `hermes kanban {create,x}`), glob or brace spellings of
`hermes` (`herm*s`, `{hermes,}`), the `elif` and `function` keywords before the command, and a here-string
between the words (`hermes kanban <<<y create`). Each refusal in a worker logs one WARNING
(task id, tool, target; never title, body or command); a session call refused by the rules logs nothing, but a call
refused because the check itself failed (in a worker or a session) logs one WARNING (tool name and error class). In a
glasses session the
hook refuses `kanban_create` to the session's own profile or to a profile outside `kanban.dispatch_profiles` (the key
of the home the session runs in: set the same list in every home that serves the glasses) and a terminal command
with `hermes kanban create`, `assign`, `reassign`, `swarm`, `decompose` or `request-review` (the other board actions,
such as `notify-unsubscribe`, pass in a session). It fails closed when its context cannot be read (unreadable board, a chain deeper than 8 or looping, an
ancestor whose `created` event `hermes kanban gc` pruned, worker variables without a task id, a terminal call without
a text command): a pipeline worker of a plugin-enabled home then gets `kanban_create` refused too. One exception: in a
glasses session, when Hermes no longer has its dispatch-profile allowlist function, the `dispatch_profiles` rule is
turned off with a WARNING (`loop-guard: Hermes has no dispatch-profile reader; the dispatch_profiles rule is off`, one
per checked session hand-off); the own-profile rule still applies, and so does the dispatcher's own list, but only
while that Hermes keeps one. It logs one ERROR
per process when Hermes no
longer has one of the three guarded tool names. The other layers are settings: an explicit `kanban.dispatch_profiles`
that never lists the front-desk profile (example in `deploy/examples/config.example.yaml`) and the front-desk prompt
rule (planned). Guards that a deployment runs on interactive sessions may not run in Kanban workers, so enable the
plugin in each worker home and keep `kanban.auto_subscribe_on_create` at its default. An agent with a shell can still
start work in a form the text match does not read, and can edit `config.yaml` (the origin setting and the lists live
there). Hermes' file tools can write into the plugin directory under `<HERMES_HOME>/plugins/`, and by design they are
no containment for `config.yaml` either (`agent/file_safety.py` leaves both to operating-system permissions; one
tool-level check refused a `config.yaml` write in a probe, which is not a control to rely on). A write into the plugin
directory switches the hook off for every later worker of the profile. So a worker profile without a shell is **not
enough**: for `config.yaml`, `<HERMES_HOME>/plugins/` and `plugins/glasses/`, the guard holds only if the worker's
user cannot replace or remove them: a write check on the file is not enough, because the home directory that holds
them is writable. Today it can: **a worker with file or shell tools can remove or replace this in-home guard** (rename
`plugins/` or `config.yaml` away and write new ones); making them immutable is not the fix, because Hermes writes
`config.yaml` at run time. Removing or replacing the plugin is **silent**: no refusal and no ERROR appear, because the
plugin cannot log its own absence (unlike the tool-name canary, which runs inside the hook). The planned control moves
the hand-off decision into a hook outside the Hermes home, installed by root, that
the worker's user cannot change (planned: T1.227-T1.228; it needs a root-managed hook mechanism that the pinned Hermes
does not have), next to the out-of-process guard (planned, T1.218-T1.220).

**Relay of glasses work (T1.236, this in-home layer; option A stage 1).** With the relay settings in
`plugins.entries.glasses.settings` (`handoff_relay_profiles`: a list of distinct profile names or `"*"` for every
profile; optional `handoff_relay_except`, a list, only with `"*"`; whole numbers `handoff_max_hops` 1-8,
`handoff_max_cards_per_request` 1-1000 and `handoff_max_cards_per_minute` 1-120) a guarded worker may pass glasses
work on with `kanban_create` or `kanban_request_review` with a reviewer; the new card keeps the glasses mark through
the subscription and creator chain Hermes copies. Checks, in this order: a target that is not a plain ASCII profile
name is refused and the task stopped; a `kanban_create` argument other than `title`, `assignee`, `body`, `parents`
(at most 8 ids of the worker's own request tree), `priority` (an integer), `idempotency_key` (at most 128
characters) and `triage` (a boolean), or one of them with another value, is refused without stopping; a target in
`handoff_origin_profiles` (the front desk) is refused and stopped, whatever the relay list says; so is a worker or a
target outside the relay set. Then the limits, read from the board: a new card one step above `handoff_max_hops`
(the front desk's card is step 1, a split piece of a triage card is one step below it, a revisit such as writer ->
editor -> writer is one more step) and a request tree (the top card and every card below it, by `creator_task_id`
or `from_decompose_of`, plus its review hand-off events) at `handoff_max_cards_per_request` are refused and stopped;
`handoff_max_cards_per_minute` cards or review hand-offs of the tree in the last 60 s refuse without stopping (retry
later). A review hand-off takes no step. A glasses session's `kanban_create` gets the name, argument (`parents`
empty or absent), front-desk and per-minute rules (the minute counts every card a front-desk profile created in the
last 60 s, in any session) before its own-profile and `dispatch_profiles` rules; a relaying worker's
`cronjob_manage` `create` or `update` is refused without stopping. Terminal hand-offs, `swarm`, `decompose` and
unknown `kanban_*` tools stay refused as above. No relay key keeps the one-hop rule; an invalid value, or relay keys
without `handoff_origin_profiles`, keeps it too and logs one WARNING per process. Board facts that cannot be read (a
loop, a missing `created` event, both creator edges on one card, a split piece without its edge, a `decomposed`
event that lists no pieces) refuse with the `could not verify` message; a chain longer than the 8-link walk is
refused as too many steps. Limits of this layer: the counts are board rows the worker's user can rewrite, parallel
calls can overshoot a limit by the calls in flight, `kanban_request_changes` names no target at the pinned Hermes
(its `changes_requested` events count in the tree), and the YAML loader keeps the last of two equal keys, so a
duplicated key is not seen here.
