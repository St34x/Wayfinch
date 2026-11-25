# todo module

## Purpose

The `todo` module (T1.264): a short local to-do list on the glasses card and two glances (the next alarm's time
and the number of open items). Pure Kotlin: `:module-api` is its only project edge; the app's composition root
(`android/app/.../todo/TodoEntry.kt`) passes the Keystore sealer, the app-private directory, the next alarm and
the glance port, and registers the revocation wipe. The PD-07 page (`ui/pages/TodoPage.kt`) edits through that entry's
book; it is opened from the plugin tile `To-do list` on Home (the second tile of the Home grid, after the glasses tile,
built from data by the one template `PluginTile` in `shell/kit/PluginTile.kt`). The open items also feed the glasses
widget (the to-do widget feed): `android/app/.../todo/TodoWidgetFeed.kt` replaces the app's widget entry list
(`GlassesOwner.widgetEntries`) with them, uid = item id, after every change of the book; the module itself is unchanged.

## Public API

- `TodoList`, `TodoItem`, `Edit`, `Refusal`: the immutable list and its edits (add, tick, delete, move; caps
  `MAX_ITEMS`, `MAX_TITLE`).
- `TodoStore` (`Sealer`, `TodoLog`, `KEY_ALIAS`): the sealed file `todo/items.bin` and its flag-first wipe.
- `TodoBook`: the list in memory over the store, the one writer; `wipe()` is the revocation's step-5 action.
- `TodoModule` (`TODO_MANIFEST`, `KIND_ALARM`, `KIND_OPEN`, `NextAlarm`), `TodoWidget`, `dueLine`: the module,
  its card rows and the due-line words.

## Invariants

- Sealed store: no plain byte of the list reaches the disk; device-protected and external directories are
  refused; the app's backup rules exclude it (SAT-DT-264-02).
- Flag-first wipe: `todo/wipe-pending` is written before the key and the files go; while it exists the store
  reads empty and refuses saves, so a crash mid-wipe is finished by the re-run at the next start (SAT-DT-264-03).
- No title in logs or glances: log lines carry counts, states and type names; the glances carry a time and a
  count only (SAT-DT-264-01, SAT-DT-264-07).
- One book per process (SEC S1): a second `TodoBook` over the same store would re-save a wiped list. Only
  `TodoEntry` in `:app` builds one and hands that instance to the wipe hook, the widget and the PD-07 page.
  The app's enrolment seam (`EnrolStarter`) builds it before every enrolment-facade call, so the hook exists in
  every process before its start re-run and before a new enrolment can clear the revoked flag (SEC-264b-B1).
- No host, no permission; the clock is the one broker read; the next alarm and the store are the module's own
  reads (SAT-DT-264-04). The module has no privacy note text: the operator had it removed on 2026-11-23 (the app is
  minimalist). Open item titles are shown on the glasses while the Dashboard widget switch is on (the widget feed,
  `todo/TodoWidgetFeed` in `:app`; the titles go over the glasses link only, never to the server).
