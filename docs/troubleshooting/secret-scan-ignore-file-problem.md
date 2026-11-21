<!-- SPDX-License-Identifier: Apache-2.0 -->
# Secret scan fails with "ignore file problem, not a leak"

## Symptom
`make secret-scan` (or `make test`) stops with exit 2 and a line such as
`secret-scan: .gitleaksignore:4: expired (expires= is today or earlier) - re-check the reason and move the date - ignore
file problem, not a leak; scan not trusted` (other problems: `entry without reason and expiry`, `bad date`, `too far`,
`reason must be 20-400 printable ASCII characters`, `fingerprint not in the form`, `duplicate of`, `stale entry`).

## Context
`tools/secret-scan.sh` checks every ignore entry with `tools/secret-scan-ignore.awk` before it scans, and applies the
entries itself (exact fingerprint match), so a bad entry never silently hides or keeps a finding.

## Cause
An entry is two lines: `# ignore: expires=YYYY-MM-DD [owner=NAME ]reason=TEXT`, then directly below it the history
fingerprint `<40 hex commit>:<path>:<rule>:<line>`. The run fails when the line above is missing or malformed, the date
is not a real date, is today or earlier, or more than 365 days ahead, the reason is not 20-400 printable ASCII
characters, the fingerprint is not commit-bound (or has text around it), it is listed twice, or it matches no finding of
the history scan (stale). Only the file and line are printed, never the fingerprint.

Refused the same way (exit 2, before any scan): `.gitleaksignore` or the private team ignore file when it is not a
regular file (`is not a regular file`: a symlink, a directory), and a `.gitleaksignore` or `.gitleaks.toml` inside the
git dir (`inside the git dir would be applied unchecked`), because gitleaks would read those without the checker.

## Fix
Edit the named line: move the expiry date (after re-reading the reason), add or fix the `# ignore:` line, or delete a
stale entry. A finding in the working tree is fixed in the file (reword, or move a fake value into
`tests/fixtures/fake-secrets/`), never ignored; an inline `gitleaks:allow` comment is ignored too. An expiry within 14
days prints a warning first.

## Verified
`sh tools/tests/test_secret_scan_ignore.sh` (checker unit cases), `sh tools/tests/test_secret_scan_entries.sh` (end to
end) and `sh tools/tests/test_secret_scan.sh`, 2026-10-30: each problem above is exit 2 naming FILE:LINE (or the
refused file); a valid entry suppresses exactly its finding.

## Related
[`secret-scan-tool-error-not-a-leak.md`](secret-scan-tool-error-not-a-leak.md)
