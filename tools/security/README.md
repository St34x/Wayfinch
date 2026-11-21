<!-- SPDX-License-Identifier: Apache-2.0 -->
# Security tools

## Purpose

Pinned, checksum-verified security scanners: the step that downloads them, the shared helpers of the runners, the
triage file for accepted findings, and the SAST and dependency (SCA) runners (the SAST rules are in `rules/*.yaml`).

## Public API

- `make security` = `secret-scan` + `security-sast` + `security-sca`, part of `make test` (gitleaks runs once). First
  run: `make security-fetch` (the only network step). Linux only: pins for `linux_arm64` and `linux_x64`.
- `pins.txt` (`tool version platform asset sha256` per line) and `fetch.sh` — `sh tools/security/fetch.sh
  [--platform linux_arm64|linux_x64|all] [--no-db] [--with-evidence]`: downloads the pinned assets into
  `$SECURITY_TOOLS_DIR` (default `.local/tools`), verifies each SHA-256, refreshes the OSV DB. Exit 0 ok, 2 any error.
- `common.py` — exit codes (0 clean, 1 findings, 2 untrusted; any `SecurityError` ends in 2), `read_pins`,
  `verified_copy(tool)`, `child_env`, `run_tool`, `repo_top`, `git_files` (raises when nothing matches), triage limits.
- `triage.py` + `triage.toml` — `parse_triage` / `load_triage`, `snippet_hash`, `apply`, `stanza`. Errors raise (exit
  2); a short reason or too-far expiry is exit 1 (`accepted` <= 90 days, `false-positive` <= 365).
- `sast.py` (`make security-sast`) — opengrep over the tracked Python of `hermes-plugin/glasses`, `protocol`, `tools`
  (not `tests/`) with the 9 `rules/*.yaml` rules; only `opengrep` triage entries. Exit 1: untriaged ERROR; 2: untrusted.
- `sca.py` (`make security-sca`) — OSV-Scanner offline over tracked `requirements*.txt`; only `osv` triage entries.
  CVSS 7.0+ or unrated fails. Exit 2: bad or 30-day-old DB (warns at 7), 128, non-pin line, odd line break, bad report.
- Tests: `make test-security` (pytest), `make test-security-fetch` (stub curl); offline, both in `make test`.
  Real-binary tests share one gate (`tests/real_tools.py`): they skip without the tool; `SCA_REAL_REQUIRED=1` fails.

## Invariants

- `fetch.sh` is the only code that builds a download URL or uses the network; it hashes each download before use.
- The cache directory must be writable only by the user who runs `fetch.sh`; the consumer hashes again
  (`verified_copy` runs a private 0500 copy). The OSV database cannot be pinned. Details: `common.py` docstring.
- A scanner child gets `child_env` only, a fixed argv, no shell, a 600 s limit and its own killed process group.
  `git` comes from `/usr/bin` or `/bin` only, without `GIT_*`, `core.fsmonitor` off; `repo_top` refuses a
  subdirectory; an empty or failing `git ls-files` is an error. Changing a pin is its own reviewed change.
- The only way to suppress a SAST or SCA finding is a `triage.toml` entry (opengrep `--disable-nosem`, OSV `--config`).
- The rule guard (`sast_rules.py` docstring) parses each rule file (PyYAML; no anchor, tag or duplicate key) and checks
  the tree against key allowlists; opengrep gets only the validated tree as canonical JSON. The runner refuses
  (exit 2) a rule id or severity the guard did not return, a report without `errors`, and any skipped file or rule.
- The taint rules 4-5 and the name-based rules 6-7 have false negatives, listed once in the `sast.py` docstring
  (`rules/taint.yaml` points there): a clean run is not proof of no traversal, injection or secret in a log.
