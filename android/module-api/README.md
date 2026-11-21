<!-- SPDX-License-Identifier: Apache-2.0 -->
# module-api

## Purpose
The contract every app module compiles against, the gate its manifest passes before the core uses it, and the module
registry. A pure `kotlin("jvm")` module; its test fixtures hold the fake module host and the `docs/modules.md` generator.

## Public API
- `Module` (`manifest`, `start(ctx)`, `stop()`) and `ModuleContext`: the nine ports a module reaches (`regions`,
  `input`, `data`, `http`, `server`, `settings`, `scheduler`, `strings`, `glances`). `http` is an `HttpPort` (`get` only);
  `RevocableHttpPort.refuseAll()` is the core's, a module cannot cut egress.
- `ModuleManifest` (all manifest fields) and `validate(manifest): List<ManifestError>`: every broken rule, in one list
  (`ManifestRule` names the rule, the error names field and value). Rules: id shape and neutral name, semver (64
  characters, at most 9 digits per core number), no `system` region, no reserved input, `networkHosts` exact lower-case
  public names (no wildcard, scheme, path, port, IP literal, single label, non-public suffix), `reads` from the broker
  list, `refreshS` by battery class (none for `event`, at least 60 for `periodic`, above 0 else), a reason key for every
  permission, host and read, an `https` attribution link (one rule, `ATTRIBUTION_URL_REFUSED`), `requires` (no self, no
  repeat), skills (lower-case, not `config`/`module`), `serverCounterpart` (own id or none), display keys not blank,
  texts at most 128 characters, no list entry twice. An error's value is cut to 128 characters.
- Glance surface (`glance`, T1.300): `ModuleManifest.glances` (`GlanceSpec`; kind `<module-id>.<name>`, `battery.*`/`link.*`
  are the `dashboard`'s; `minIntervalS` >= 30 and `refreshS`; event/periodic only), `GlanceValue`, `GlancePort.publish`.
- Widget surface (`widget`, T1.269a): `ModuleManifest.widget` (`WidgetSpec`), `Widget` (`card(lines)`, `full()`), `CardView`
  (<= 8 rows shown), `FullView` (first 200); `WidgetRegistry.register` throws `WidgetRefusedException` without the surface,
  `focused(cards, enabled)` = first listed module registered and on, an unknown id = one `CardLog` line, `unregister`.
- Test fixtures: `FakeModuleHost(manifest)` with a fake of every port, each limited to the manifest and recording its
  calls (its HTTP fake refuses a host outside `networkHosts`, all after `refuseAll()`); `renderModulesDoc`,
  `generateModulesDoc` / `checkModulesDoc` write and verify `docs/modules.md` (full build: each `:modules:<id>` on their
  classpath must register its `Module` as a `ServiceLoader` service; `-PjvmOnly=true` skips the page); `FakeWidget`.
- `registry.ModuleRegistry` (T1.155c): own validated manifest copy, no repeated id or shared skill; `enable` asks consent
  (`NeedsConsent`) for any permission or host, each time from off; `disable` always; `stopAllRevoked()` is one-way.
- Not checked here: permission names (the broker's allow-list), the address a host name resolves to (the HTTP adapter).

## Invariants
- No I/O, clock, thread, JDK network type or Android type in `src/main`: `ModuleSurfaceTest` reads the sources and
  fails on `java.net/io/nio/sql/time/util.concurrent`, `javax`, `android`, `kotlinx`, `kotlin.io/concurrent/random/time`,
  `Thread`, `System.`, `Runtime.` and `print`/`println`/`readLine`.
- `validate` is total and pure: any text gives errors, never an exception; every length is capped before a pattern.
- Defaults grant nothing (empty lists, `event`, no home card, no widget). Hosts and links are judged by shape (labels,
  scheme, port) plus a named list of non-public suffixes; ids, skills and inputs are judged by shape plus named lists
  (`NEUTRAL_ID_DENYLIST`, `RESERVED_SKILLS`, `ReservedInput`), which need upkeep.
