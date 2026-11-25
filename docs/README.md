<!-- SPDX-License-Identifier: Apache-2.0 -->
# Documentation index

Every public document of this repository is linked from here or from a document linked here; `make check-docs`
fails when one is not (or when a link or `#anchor` does not resolve). Start with the [README](../README.md).

## Project

- [README](../README.md) — what the project is, its status today, quick start.
- [Architecture](architecture.md) — target architecture: what runs where, data flows, security.
- [Hand-off loop guard](handoff-guard.md) — what the plugin's hand-off hook refuses, what it does not read, residual risks.
- [Glossary](glossary.md) — one name per term.
- [Security policy](../SECURITY.md) — reporting a vulnerability, supported versions, scope.
- [Third-party notices](../THIRD_PARTY_NOTICES.md) and [code of conduct](../CODE_OF_CONDUCT.md).

## Deployers and operators

- [Configuration reference](reference/config.md) — every plugin config key (generated from the schema).
- [Deployment examples](../deploy/examples/README.md) — neutral examples of every host-side piece (plugin config,
  reply channels), each with what a fresh install needs.
- [Admin CLI](admin-cli.md) — the `glasses-admin` commands that exist today, their options and exit codes.
- [Setup note: lanes for more profiles](agent-lanes.md) — the config keys that add lanes for the `default` and `work`
  profiles (agent names on the phone), and the one more enrolment the phone may need.
- [Operator guide: the edge listener](operator-listener.md) — the unix socket, the access log line, what the edge owns
  (attribution, flood control), the ownership of `signer.public_dir`, open edge items.
- [Dependencies](dependencies.md) — every direct dependency, why it is here and the alternative rejected.
- [Modules](modules.md) — what each app module declares: hosts, permissions, broker reads, regions, battery class
  (generated from the manifests).
- [Building the Android app](building-android.md) — requirements, `make android-apk`, your own signing key, installing.
- [Troubleshooting](troubleshooting/INDEX.md) — solved problems, one file each, searchable by error text.

## Contributors

- [Contributing](../CONTRIBUTING.md) — standards, checks before a pull request, task ids, commit messages, sign-off.
- [Engineering standards](../ENGINEERING.md) — limits, boundaries, typing, tests, docs rules and the gate table.
- [Rules for coding agents and contributors](../AGENTS.md) — the short form: repo map, test commands, what blocks a
  change, security, naming and commit rules.
- [Design system](design-system.md) — tokens and their layers, phone scales, theming model, glasses HUD limits.
- [Integration test instance](test-hermes.md) — the pinned Hermes Agent used for integration tests.
- [Make-target reference](reference/make-targets.md) — every make target and what it does (generated from the `#:`
  lines of the `Makefile` and `mk/*.mk`).
- Phone-screen conformance check: a phone-UI task measures its screens with `ScreenConformance.inspect(activity, name,
  viewport)` from `android/app/src/androidTest/kotlin/app/hudcompanion/conformance/` (targets at least 48 dp, 8 dp
  between neighbours, 16 dp margin; one screenshot per call), after `DisplayRig.apply(Viewport.SMALL_200)` and before
  the screen opens; the class runs with `gradle :app:api36DebugAndroidTest -PtestMinSdk=36`.

## Module READMEs

Each module states its purpose, public API and invariants:

- [Hermes plugin](../hermes-plugin/glasses/README.md) — `hermes-plugin/glasses/`
- [Protocol](../protocol/README.md) — `protocol/`, the wire format (envelope schema, limits, delivery rules)
- [Make fragments](../mk/README.md) — `mk/`, how `make test` is wired
- [Developer tools](../tools/README.md) — `tools/`
- [Code generators](../tools/codegen/README.md) — `tools/codegen/`
- [Lab clean install](../tools/lab/README.md) — `tools/lab/`
- [Mock LLM](../tools/mock-llm/README.md) — `tools/mock-llm/`
- [Quality gates](../tools/quality/README.md) — `tools/quality/`
- [Security tools](../tools/security/README.md) — `tools/security/`
- [Design tokens](../android/ui-tokens/README.md) — `android/ui-tokens/`, tokens and their generated Kotlin constants
- [Glasses module](../android/glasses/README.md) — `android/glasses/`, the G2 text link: gate, veto, pinned pair, masked log
- [Glasses link: log port detail](glasses-link.md) — the three driver value lines `LogMask` keeps whole, the per-arm WAKE_UP and audio lines.
- [To-do module](../android/modules/todo/README.md) — `android/modules/todo/`, the local list, its sealed store and wipe
