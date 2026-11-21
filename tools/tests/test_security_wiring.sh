#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Tests the wiring of mk/security.mk on a scratch copy of the Makefile and the fragments (nothing is executed:
# `make -n`): `make security` = secret-scan + security-sast + security-sca; `make test` lists the gitleaks wrapper once
# although `security` depends on it too, runs the SAST and SCA runners once each, and never `security-fetch` (the one
# target that uses the network); `make help` names `security`.
#
# Usage: sh tools/tests/test_security_wiring.sh   (from the repo root)
set -eu

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
MAKE=${MAKE:-make}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); echo "ok   - $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL - $1"; [ -f "$WORK/out" ] && sed 's/^/       | /' "$WORK/out"; return 0; }
# dry <make args...>: output of an environment-clean `make -n` in the scratch tree in $WORK/out, status in RC.
dry() {
	set +e
	env -u MAKEFLAGS -u MFLAGS -u MAKELEVEL -u PY -u PYTHON -u VENV -u TEST_TARGETS \
		$MAKE --no-print-directory -C "$WORK/tree" -n "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
# lines <fixed text>: how many lines of the output contain that text.
lines() { grep -c -F -- "$1" "$WORK/out" || true; }

mkdir -p "$WORK/tree/mk" "$WORK/tree/tools"
cp "$ROOT/Makefile" "$WORK/tree/Makefile"
cp "$ROOT"/mk/*.mk "$WORK/tree/mk/"

dry test
[ "$RC" -eq 0 ] && ok "make -n test succeeds" || bad "make -n test succeeds (rc=$RC)"
[ "$(grep -c -x -F 'sh tools/secret-scan.sh' "$WORK/out" || true)" -eq 1 ] && ok "make test lists the gitleaks wrapper once" ||
	bad "make test lists the gitleaks wrapper once"
[ "$(lines 'tools/security/sast.py')" -eq 1 ] && ok "make test runs the SAST runner once" || bad "make test runs the SAST runner once"
[ "$(lines 'tools/security/sca.py')" -eq 1 ] && ok "make test runs the SCA runner once" || bad "make test runs the SCA runner once"
[ "$(lines 'tools/security/fetch.sh')" -eq 0 ] && ok "make test never runs security-fetch" || bad "make test never runs security-fetch"

dry security
[ "$RC" -eq 0 ] && [ "$(grep -c -x -F 'sh tools/secret-scan.sh' "$WORK/out" || true)" -eq 1 ] &&
	[ "$(lines 'tools/security/sast.py')" -eq 1 ] && [ "$(lines 'tools/security/sca.py')" -eq 1 ] &&
	ok "make security = the secret scan, the SAST runner and the SCA runner, once each" ||
	bad "make security = the secret scan, the SAST runner and the SCA runner, once each (rc=$RC)"

dry help
[ "$(lines 'make security ')" -eq 1 ] && ok "make help names security" || bad "make help names security"

echo "security wiring: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
