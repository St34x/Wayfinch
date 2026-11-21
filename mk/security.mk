# SPDX-License-Identifier: Apache-2.0
# Security scanner tooling (tools/security/): `security` (secret scan + SAST + dependency audit on the real tree, in
# TEST_TARGETS), its two runners, the pinned fetch step, and the offline tests of all of it.
# `secret-scan` is a prerequisite of `security` and of `test`; make runs it once per invocation, so gitleaks runs once in
# `make test`. `security-fetch` is the only target that uses the network; it is never part of `make test`, which only
# runs the offline tests `test-security-fetch` (a stub curl and the wiring test, no network) and `test-security`
# (pytest; the real-scanner tests skip without the binary and DB, SCA_REAL_REQUIRED=1 makes that a failure).
# `security` and `make test` need the fetched cache: run `make security-fetch` once (Linux only); without it the runners exit 2.
# Standalone: make -f mk/security.mk PY=.local/venv-dev/bin/python test-security
PY ?= .local/venv-dev/bin/python
SECURITY_TESTS := $(sort $(wildcard tools/security/tests/test_*.py))
SECURITY_SH_TESTS := $(sort $(wildcard tools/tests/test_security_*.sh))

.PHONY: security-fetch test-security-fetch test-security security security-sast security-sca
TEST_TARGETS += test-security-fetch test-security security

#: security — secret scan, SAST and dependency audit on the real tree (secret-scan runs once per make run, also inside make test)
security: secret-scan security-sast security-sca

#: security-sast — opengrep over the tracked Python files with the in-repo rules (tools/security/sast.py; exit 1 findings, 2 untrusted)
security-sast:
	$(PY) tools/security/sast.py

#: security-sca — OSV-Scanner offline over the tracked requirements*.txt files (tools/security/sca.py; exit 1 findings, 2 untrusted or DB 30 days old)
security-sca:
	$(PY) tools/security/sca.py

#: test-security — unit tests of tools/security (shared helpers, triage file); real-scanner tests skip without the binary or DB unless SCA_REAL_REQUIRED=1 (then they fail); none found is an error
test-security:
	@test -n "$(SECURITY_TESTS)" || { echo "test-security: no tools/security/tests/test_*.py found" >&2; exit 2; }
	mkdir -p .local/pytest-tmp && $(PY) -m pytest --rootdir=. -o pythonpath=tools/security --basetemp=.local/pytest-tmp/test-security $(SECURITY_TESTS) -q -p no:cacheprovider

#: security-fetch — download the pinned scanner binaries and the OSV database into .local/tools (the only target that uses the network)
security-fetch:
	sh tools/security/fetch.sh

#: test-security-fetch — offline tests of tools/security/fetch.sh (stub curl) and of the security wiring (make -n); a missing test file is an error
test-security-fetch:
	@[ -f tools/tests/test_security_fetch.sh ] || { echo "test-security-fetch: tools/tests/test_security_fetch.sh is missing" >&2; exit 2; }
	@[ -f tools/tests/test_security_fetch_edges.sh ] || { echo "test-security-fetch: tools/tests/test_security_fetch_edges.sh is missing" >&2; exit 2; }
	@[ -f tools/tests/test_security_fetch_paths.sh ] || { echo "test-security-fetch: tools/tests/test_security_fetch_paths.sh is missing" >&2; exit 2; }
	@[ -f tools/tests/test_security_fetch_races.sh ] || { echo "test-security-fetch: tools/tests/test_security_fetch_races.sh is missing" >&2; exit 2; }
	@[ -f tools/tests/test_security_wiring.sh ] || { echo "test-security-fetch: tools/tests/test_security_wiring.sh is missing" >&2; exit 2; }
	@[ -f tools/tests/test_security_wiring_fail_closed.sh ] || { echo "test-security-fetch: tools/tests/test_security_wiring_fail_closed.sh is missing" >&2; exit 2; }
	@set -e; for t in $(SECURITY_SH_TESTS); do echo "sh $$t"; sh "$$t"; done
