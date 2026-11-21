<!-- SPDX-License-Identifier: Apache-2.0 -->
# A hand-off is refused with `loop-guard:` or a card is never started

## Symptom
A tool call of an agent returns an error that starts with one of these texts, or a Kanban card waits in `ready`:

- `loop-guard: refused hand-off to <name> (glasses tasks are one hop)`: the worker's own card ends `blocked`
  (kind `needs_input`) with the same reason. For a terminal command `<name>` is `hermes kanban <action>` and the card
  keeps running.
- `loop-guard: refused a terminal call whose command could not be read` and
  `loop-guard: refused an unknown kanban tool in a glasses task (update the glasses plugin)`
- `loop-guard: kanban_create to your own profile (<name>) is refused; hand off to another profile`
- `loop-guard: profile <name> is not in kanban.dispatch_profiles; no worker would start the card`
- `loop-guard: could not verify where this call runs; hand-off refused`
- `loop-guard: refused <what>; hand off with the kanban_create tool in a glasses session` (a glasses session ran a
  hand-off action in a terminal command; `<what>` is `hermes kanban <action>` or says the command could not be read)
- Relay settings set (see Context), the worker's card ends `blocked`:
  `loop-guard: refused hand-off to <name>: at most <n> steps from the front desk`,
  `loop-guard: refused hand-off to <name>: at most <n> cards and reviews per request`,
  `loop-guard: refused hand-off to <name>: glasses work never goes back to the front desk`,
  `loop-guard: refused hand-off to <name>: your profile and the target must both be relay profiles` and
  `loop-guard: refused a hand-off to an invalid profile name`
- Relay settings set, the card keeps running:
  `loop-guard: refused hand-off to <name>: at most <n> new cards per minute; try again in a minute`,
  `loop-guard: refused the kanban_create argument <argument>; glasses work may set only title, assignee, body, parents, priority, idempotency_key, triage`,
  `loop-guard: refused the kanban_create argument <argument>: <rule>` (`<rule>` is one of `at most 8 card ids of
  this request's own tree, none from a glasses session`, `a whole number`, `text of at most 128 characters`, `true or
  false`) and `loop-guard: refused scheduling a job from a glasses task`
- a card assigned to a profile stays in `ready` and the dispatcher lists it as `skipped_nonspawnable`.

## Context
The glasses plugin registers a `pre_tool_call` hook (hand-off loop guard). A hand-off from the glasses is one hop:
a worker started from a glasses task may not create, assign or review work for another profile. A task counts as a
glasses task when it, or a task up its creator chain (8 levels), has a `glasses` notify subscription or was created by
a profile in `plugins.entries.glasses.settings.handoff_origin_profiles`. The creator chain exists only for cards made
by a Hermes tool; `hermes kanban create` in a worker's terminal records none.

With the relay settings in the same `settings` block (T1.236; `handoff_relay_profiles`, a list of profile names or
`"*"`, optional `handoff_relay_except` with `"*"`, and the whole numbers `handoff_max_hops` 1-8,
`handoff_max_cards_per_request` 1-1000, `handoff_max_cards_per_minute` 1-120) a glasses worker may pass the work on
with `kanban_create` or a reviewer, within those limits; details in `docs/handoff-guard.md`. Without them, or with an
invalid value (one WARNING per process, `... ; relays are off and the strict rule applies`), the one-hop rule stays.

The hook is a safety net against confused agents, not a sandbox. Its terminal rule is a best-effort text match for the
usual forms (quote fragments and `$'...'` quotes, line continuations and comments, `python -m`, `sudo`, `bash -c`,
`$(...)` and backticks, leading redirections (except a named descriptor, `{fd}>f hermes ...`, and `coproc`, which are not
read), `--board` abbreviations, a hand-off action anywhere in a chain). Known misreads, an accepted residual (the
operator accepted it on 2026-11-01): bash runs a `hermes kanban create` that the match allows in a glasses session, in
five forms: (1) a `#` right after a close form such as `>&-`, followed by a line continuation; (2) a backslash-newline
in single quotes inside backticks; (3) an ANSI-C escape in the command word inside double quotes; (4) an ANSI-C or
locale quote in a nested command inside double quotes; (5) a double quote inside `"$(...)"` before a comment that ends
in a backslash. A prompt-injected agent in a glasses session can use them to hide a hand-off; a strict xfail test pins
each, and no fix is scheduled. A
command that names `kanban` (in any quoting) and
cannot be followed (unclosed quote, nesting deeper than the match reads, a blank other than space, tab or newline) is
refused as unreadable. A variable that
holds only part of the command, scripts and encoded commands are not read, nor are launchers outside the wrapper list
(`su -c`, `busybox`, `find -exec`, `parallel`), `$(which hermes)` / `$(command -v hermes)` unquoted or in backticks as
the command word, also after a wrapper,
text piped into a shell (`echo '...' | sh`), `python -c` code that starts the command itself (`os.system`,
`subprocess`),
shell functions, aliases, and renamed links or copies of the executable (the list is not closed). `execute_code`,
`process_manage`,
`cronjob_manage` (except a create or update from a relaying glasses worker), `hermes cron`, `hermes chat` and
`hermes -z` are unguarded hand-off routes, so an agent with a
shell can still start work. Also allowed in a glasses session today, each pinned by a strict xfail test: words built
by `${IFS}` or brace expansion (`hermes${IFS}kanban${IFS}create`, `hermes kanban {create,x}`), glob or brace spellings
of `hermes` (`herm*s`, `{hermes,}`), the `elif` and `function` keywords before the command, and a here-string between
the words (`hermes kanban <<<y create`). **Cards of a direct lane** (a glasses session of a worker profile:
`glasses:work`, `glasses:default`) are
anchored by their `glasses` subscription alone: when the worker removes it, or Hermes drops it (30 idle days on a done
or blocked task, repeated send failures, a failed auto-subscribe), that card's worker is unguarded. Only front-desk
cards and cards made by
a Hermes tool inside a guarded worker keep the guard; the control for the rest is the operator's out-of-process
guard (origin attestation, planned: T1.218-T1.220). For `config.yaml` and the plugin directory of a worker home, the
guard holds only if the worker's user cannot replace or remove them: a write check on the file is not enough, because
the home directory that holds them is writable. Today it can: a worker with file or shell tools can remove or replace
this in-home guard, and that is silent: no refusal and no ERROR appear, because the plugin cannot log its own absence
(unlike the tool-name canary, which runs inside the hook). The planned control is a hook outside the Hermes home,
installed by root, that the worker's user cannot change
(planned: T1.227-T1.228; it needs a root-managed hook mechanism that the pinned Hermes does not have). Guards that a
deployment runs on interactive sessions may not run in Kanban workers, so enable this plugin in each worker home and
keep `kanban.auto_subscribe_on_create` at its default.

## Cause
- First message: the agent is a Kanban worker of a task that came from the glasses and tried to hand work on
  (`kanban_create`, `kanban_request_review` with a reviewer, or in a terminal any `hermes kanban <action>` that is not
  one of `show list ls comment complete block heartbeat attach attachments attach-rm context log runs tail stats
  assignees diagnostics`). That is the guard working; the worker should do the work itself or block with the input it
  needs. A text that merely mentions the command (`grep 'hermes kanban create'`, `git commit -m ...`) passes.
- Relay messages: the relay settings are set and the hand-off broke the limit or rule the message names. A step or
  request limit means the request is as deep or as large as allowed: finish the work in this card. The per-minute
  limit passes again a minute later. Glasses work never returns to the front desk and passes only between relay
  profiles; a `kanban_create` from glasses work may carry only the listed arguments. A relay refused from a home whose
  relay keys are missing gets the first message instead: the keys are read in the home the worker runs in.
- Second and third: a glasses session handed off to its own profile, or to a profile that `kanban.dispatch_profiles`
  does not list (the list reads as empty, so lists nobody, when it is present but empty or when `config.yaml` cannot be
  read). Hermes itself accepts such a card and leaves it unstarted, without telling the creator.
- A harmless command refused as unreadable (a known over-refusal; fix planned: T1.224): a heredoc body or a `#` comment
  with an odd quote mark that names `kanban` (`cat <<'EOF' > n.md` with the line `the worker's note on kanban`). Leave
  out the quote mark or the word.
- Fourth: the hook could not read its context (database locked, task or created event missing, a creator chain deeper
  than 8 or looping, an ancestor whose `created` event `hermes kanban gc` already pruned (done or archived tasks older
  than the event retention), worker variables without a task id, subscription rows without a `platform` key, an
  unreadable `config.yaml`, a malformed
  `handoff_origin_profiles` (it must be a list; a comma-separated string is refused as unverified), Hermes internals changed); it refuses instead of guessing. The gateway log has a
  `loop-guard: check failed` WARNING with the error class. With relay settings it also refuses when the request's
  board facts cannot be read (a creator chain that loops or misses a `created` event, both creator edges on one card,
  a split piece without its `from_decompose_of` edge, a `decomposed` event that lists no pieces). If Hermes renamed `kanban_create`, `kanban_request_review`
  or `terminal`, the first hook call of the process logs `loop-guard: Hermes has no tool named ...` at ERROR; update
  the plugin. Without the origin setting one WARNING per process says that only subscriptions and the creator chain
  anchor glasses tasks; that is valid for a home without a front-desk profile. One exception to the refusal: in a glasses
  session, when Hermes no longer has its dispatch-profile allowlist function, the hook logs the WARNING
  `loop-guard: Hermes has no dispatch-profile reader; the dispatch_profiles rule is off` and applies no list (the
  own-profile rule still applies).
- A `ready` card is not claimed when its assignee is outside `kanban.dispatch_profiles` of the dispatching home, or
  when it is not a live profile (a profile directory needs a `config.yaml`, `SOUL.md` or another identity file).

## Fix
List every profile that may take cards in `kanban.dispatch_profiles` of the dispatching home (see
`deploy/examples/config.example.yaml`), never the front-desk profile, and create the profile before assigning to it.
Do not remove the key: without it the home claims cards for any existing profile. The session rule reads the key of the
home the session runs in, so set the same list in every home that serves the glasses. Enable the glasses plugin in
every home that runs a worker, or the hook does not exist there, and set `handoff_origin_profiles` there (example in
the same file). With the setting missing, a worker that drops its own subscription is no longer guarded; with it set,
only cards of a direct lane (see Context) lose the guard that way. If a pipeline worker of a plugin-enabled home gets
the `could not verify` message because an ancestor's `created` event was pruned, a longer retention cannot restore
it: re-create the card outside a worker, from the CLI or a session that is not a glasses session (the new card starts
its own creator chain), and prevent it with `hermes kanban gc
--event-retention-days 0` (0 disables that pruning); the hook fails closed there by design.

## Verified
Pinned Hermes `bf0203a794` (0.22.5), scratch home, real plugin manager and board:
`hermes-plugin/tests/test_handoff_guard_live.py`, `test_handoff_guard_live_edges.py`,
`test_handoff_guard_live_scope.py` and `test_handoff_guard_live_board.py`, 2026-11-02 (39 passed, 1 xfailed, none
skipped).

## Related
`hermes-route-to-missing-profile-dropped.md`
