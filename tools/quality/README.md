<!-- SPDX-License-Identifier: Apache-2.0 -->
# Quality gates

## Purpose

Checkers behind `make test` that enforce `ENGINEERING.md`: size limits, repository hygiene (task ids, glossary, no
private references), module READMEs, the no-literal UI rule, mypy configuration, core purity, plugin coverage, Markdown links and the docs
index, and the dependency ledger. Each one is a stdlib script with its `mk/*.mk` fragment and tests.

## Public API

| Script | Make target | Data files |
|---|---|---|
| `check_size.py` (sh function rules: `size_sh.py`) | `check-size` | `size-exempt.txt`, `size-baseline.txt` |
| `check_ui_literals.py` (rules: `ui_literal_rules.py`, Kotlin lexer: `kotlin_lexer.py`) | `check-ui-literals` | `ui-literals-baseline.txt`, `android/ui-tokens/tokens.json` (reserved roles) |
| `check_hygiene.py` (`--commits`: at merge time) | `check-hygiene` | `commit-gate-start.txt` |
| `check_readmes.py` | `check-hygiene` | `modules.txt` |
| `check_mypy_config.py` | `typecheck-py` | `mypy.ini` (root) |
| `check_core_purity.py` | `check-imports` | `.importlinter` (root) |
| `check_ledger.py` (markdown tables, raw file reader: `ledger_tables.py`; scanner section: `ledger_security.py`) | `check-ledger` | `requirements-dev.txt`, `docs/dependencies.md`, `tools/secret-scan.sh`, `tools/security/pins.txt` (root) |
| `coverage_areas.py` | `coverage-py` | `.coveragerc` (root) |
| `compare_shots.py` (CLI, not a gate: `compare_shots.py [--tolerance N] BEFORE AFTER` on two 8-bit RGB/RGBA PNG files or two directories, stdlib `zlib`; prints the differing pixel count and bounding box; exit 0 identical, 1 different, 2 unreadable or of another size) | none (its tests run with `check-size`) | none |
| `check_docs.py` (Markdown links and anchors: `md_links.py`) | `check-docs` | `README.md` (root), `docs/README.md` (index), every `INDEX.md` |

ruff (`lint-py`) is configured in the root `ruff.toml`; its baseline and bypass tests live in `tests/`. Every gate script prints `<gate>: OK`, most with a summary in parentheses, or one finding per line on stderr.
`check-ui-literals` reads the forms its docstring lists in `src/main` and `:app` `src/debug` (not the NR-8 = C screens); the View rules
`view-literal`, `colour-int`, `kit-boundary`, `theme-bypass` apply to the phone UI files only. Baseline ids: `T<n>.<n>`, `DS-<n>`, `NR-8`.
Not caught yet (known gaps; the 8 xfail tests in `tests/test_check_ui_literals_spellings.py` pin the first six): `FontFamily.Monospace`/`.Serif`;
an aliased `Color` import; a hex in a `val` passed to `Color(..)` outside the UI files; a hex in a raw or longer string; `1.5.em`; `12px` in XML;
`TokenAdapter.dp(16)` / `.color(0xFF..)` with a raw literal; `Color.Companion.*`; `Color.valueOf(..)`; `16.toDp()`; `0x10.dp`; `1e1.dp`; in XML
`@android:color/*`, `android:fontFamily`, hex under `mipmap-*`/`xml/`; other flavours than `debug`; `.java`; `setMargins(` / `width =`; aliased token reads.

## Invariants

- Exit 0 = clean, 1 = findings, 2 = cannot check (e.g. a missing config or data file, a git error).
- Allowlists, not denylists; exemptions are structural (exact paths, leading `@generated` header) and every
  ratchet baseline entry names the task id that removes it; a stale entry fails.
- Every test file of a gate is picked up by a glob in its fragment, and an empty glob fails the target.
- Each gate has a test that runs it over the real tree.
- Checkers never import the code they scan.
