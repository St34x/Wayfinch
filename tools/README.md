<!-- SPDX-License-Identifier: Apache-2.0 -->
# Developer tools

## Purpose

Scripts that build, check and test the repository. Nothing here is installed or shipped; the product lives in
`hermes-plugin/`, `protocol/` and `android/`.

## Public API

- `secret-scan.sh` — pinned, checksum-verified gitleaks over the tree and history (`make secret-scan`); `secret-scan-ignore.awk` checks its ignore entries (a `# ignore: expires=… reason=…` line above each commit-bound fingerprint; a bad, expired, too-far, duplicate or stale entry is exit 2, and so is a non-regular ignore file or a `.gitleaksignore`/`.gitleaks.toml` inside the git dir; the tree scan reads no ignore file; inline `gitleaks:allow` comments are ignored).
- `check-spdx.sh` — every tracked source file carries the SPDX header (`make check-spdx`).
- `check-android-wrapper.sh` — the Gradle wrapper keeps its pinned URL and distribution SHA-256 (each key once) and the SHA-256 of its four files (`make check-android-wrapper`).
- `quality/` — the quality gates (size, hygiene, module READMEs, lint, types, imports, coverage, docs links and index, dependency ledger); own README.
- `codegen/` — generators: protocol types, the config reference and the make-target reference; own README.
- `lab/` — `clean-install.sh`: a clean install of the pinned Hermes, the glasses plugin and a neutral config in a fresh sandbox, a smoke check over loopback with its helpers `lab_material.py` (throwaway device CA, certificate and token: a signer stand-in), `lab_edge.py` (TLS edge stand-in on 127.0.0.1) and `lab_phone.py` (fake phone: handshake, one round trip), then a full teardown; not in `make test` (network, `sudo -n`; `docs/test-hermes.md`, "Clean install").
- `mock-llm/` — scripted OpenAI-compatible mock LLM for the test Hermes; own README.
- `security/` — pinned security scanners: `pins.txt`, `fetch.sh` (the one network step, `make security-fetch`, once per machine, Linux only), the shared helpers `common.py`, the triage file (`triage.py`, `triage.toml`), the SAST runner (`sast.py`, `make security-sast`) and the dependency runner (`sca.py`, `make security-sca`); `make security` runs both after the secret scan and is part of `make test`; own README.
- `test-hermes/` — isolated test Hermes: `setup_home.sh`, `run_gateway.sh`, `stop_pidfile.sh`, `swap-pin.sh` (points the pinned
  pair at another pin, with rollback), a minimal plugin `glasses_min/` and the hermetic `test_harness.sh` and
  `test_swap_pin.sh` (`make test-hermes-up` / `-down` / `-harness`, see
  `mk/test-hermes.mk`; pinned clone and venv setup: `docs/test-hermes.md`).
- `upstream-sync/` — checks for the vendored G2 driver: `verify-import.sh` proves the copied files equal the pinned
  upstream blobs apart from the documented header lines, package rewrite and listed hunks (and the module holds only
  the listed shims); `make check-upstream-import` runs it
  offline with its planted-defect tests (`upstream-sync/tests/`); provenance: `android/third_party/g2-driver/UPSTREAM.md`.
- `tests/` — shell tests of the scripts above. `make test` runs `test_secret_scan.sh`, `test_secret_scan_ignore.sh`, `test_secret_scan_entries.sh`, `test_secret_scan_edges.sh`,
  `test_secret_scan_refusals.sh`, `test_make_fragments_edges.sh`, `test_check_spdx.sh`, `test_check_android_wrapper.sh`, `test_kotlin_gate_config.sh`, `test_venv_hashes.sh`, `test_security_fetch.sh`, `test_security_fetch_edges.sh`, `test_security_fetch_paths.sh`, `test_security_fetch_races.sh`, `test_security_wiring.sh` (`make -n` on a scratch copy: the secret scan once, both runners once, `security-fetch` never) and `test_security_wiring_fail_closed.sh` (stub runners: a failing scanner makes `make test` fail). Run by hand from the repo root:
  - `tests/test_make_fragments.sh` — by hand (`sh tools/tests/test_make_fragments.sh`; runs the real `make test`).
  - `tests/test_check_spdx_edges.sh` — by hand (`sh tools/tests/test_check_spdx_edges.sh`).
  - `tests/test_secret_scan_dir_arg.sh` — by hand (`sh tools/tests/test_secret_scan_dir_arg.sh`; skips without the
    cached gitleaks archive `make secret-scan` downloads).

## Invariants

- Every tool runs from the repository root, takes host values only from arguments or environment, and holds no
  hostname, home path or profile name of a real deployment.
- Checks fail closed: a missing input or a tool error exits non-zero, never 0.
- Tools never touch a live Hermes install; the test Hermes lives under `.local/` (gitignored).
- Every tool directory is listed in `tools/quality/modules.txt` (README gate).
