#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Tests that the security targets in `make test` fail closed. The real Makefile and the real mk/security.mk are copied
# into a scratch tree whose scanner runners, pytest and secret scan are stubs with a chosen exit status, and
# `make -k test` really runs (nothing in the repo is scanned). Green stubs: `make test: OK (...)` names the security
# targets and each runner runs once. A runner that exits 1 (findings) or 2 (untrusted), a missing interpreter, a red
# secret scan, red pytest or a missing wiring test file each make `make test` exit non-zero without the OK line.
#
# Usage: sh tools/tests/test_security_wiring_fail_closed.sh   (from the repo root)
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

T="$WORK/tree"
mkdir -p "$T/mk" "$T/tools/security/tests" "$T/tools/tests"
cp "$ROOT/Makefile" "$T/Makefile"
cp "$ROOT/mk/security.mk" "$T/mk/security.mk"
: >"$T/tools/security/tests/test_stub.py"
for f in test_security_fetch test_security_fetch_edges test_security_fetch_paths test_security_fetch_races test_security_wiring test_security_wiring_fail_closed; do
	: >"$T/tools/tests/$f.sh"
done
# The secret scan stub and the interpreter stub log what ran and exit with the status the case sets.
cat >"$T/tools/secret-scan.sh" <<'EOF'
echo secret-scan >>"$CALLS"
exit "${SCAN_RC:-0}"
EOF
cat >"$WORK/py" <<'EOF'
#!/bin/sh
case "$*" in
*sast.py*) echo sast >>"$CALLS"; exit "${SAST_RC:-0}" ;;
*sca.py*) echo sca >>"$CALLS"; exit "${SCA_RC:-0}" ;;
*pytest*) echo pytest >>"$CALLS"; exit "${PYTEST_RC:-0}" ;;
esac
echo "unexpected stub call: $*" >&2
exit 99
EOF
chmod +x "$WORK/py"

# mk <sast rc> <sca rc> <secret-scan rc> <pytest rc> <make args...>: `make` in the scratch tree; the stubs exit with the
# given statuses. Make's status is in RC, its output in $WORK/out, what ran in CALLS.
CALLS="$WORK/calls"
export CALLS
mk() {
	SAST_RC=$1 SCA_RC=$2 SCAN_RC=$3 PYTEST_RC=$4
	export SAST_RC SCA_RC SCAN_RC PYTEST_RC
	shift 4
	: >"$CALLS"
	set +e
	env -u MAKEFLAGS -u MFLAGS -u MAKELEVEL -u PY -u PYTHON -u VENV -u TEST_TARGETS \
		$MAKE --no-print-directory -C "$T" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
ran() { grep -c -x -F -- "$1" "$CALLS" || true; }
no_ok_line() { ! grep -q -F 'make test: OK' "$WORK/out"; }

mk 0 0 0 0 -k test PY="$WORK/py"
if [ "$RC" -eq 0 ] && grep -q -x -F 'make test: OK (secret-scan test-security-fetch test-security security)' "$WORK/out" &&
	[ "$(ran sast)" -eq 1 ] && [ "$(ran sca)" -eq 1 ] && [ "$(ran secret-scan)" -eq 1 ]; then
	ok "green stubs: make test is OK, names the security targets, and runs the secret scan and each runner once"
else
	bad "green stubs: make test is OK, names the security targets, and runs the secret scan and each runner once (rc=$RC)"
fi

for rc in 1 2; do
	mk $rc 0 0 0 -k test PY="$WORK/py"
	[ "$RC" -ne 0 ] && no_ok_line && [ "$(ran sca)" -eq 1 ] &&
		ok "SAST runner exit $rc: make -k test fails, prints no OK line, and still runs the SCA runner" ||
		bad "SAST runner exit $rc: make -k test fails, prints no OK line, and still runs the SCA runner (rc=$RC)"
	mk 0 $rc 0 0 -k test PY="$WORK/py"
	[ "$RC" -ne 0 ] && no_ok_line && [ "$(ran sast)" -eq 1 ] &&
		ok "SCA runner exit $rc: make -k test fails, prints no OK line, and still runs the SAST runner" ||
		bad "SCA runner exit $rc: make -k test fails, prints no OK line, and still runs the SAST runner (rc=$RC)"
done

mk 2 0 0 0 test PY="$WORK/py"
[ "$RC" -ne 0 ] && no_ok_line && ok "SAST runner exit 2: make test (no -k) fails" || bad "SAST runner exit 2: make test (no -k) fails (rc=$RC)"

mk 0 1 0 0 security PY="$WORK/py"
[ "$RC" -ne 0 ] && ok "SCA runner exit 1: make security fails" || bad "SCA runner exit 1: make security fails (rc=$RC)"

mk 1 0 0 0 security PY="$WORK/py"
[ "$RC" -ne 0 ] && ok "SAST runner exit 1: make security fails" || bad "SAST runner exit 1: make security fails (rc=$RC)"

mk 0 0 0 0 -k test PY="$WORK/no-such-interpreter"
[ "$RC" -ne 0 ] && no_ok_line && ok "interpreter missing (scanner runner cannot start): make -k test fails, no OK line" ||
	bad "interpreter missing (scanner runner cannot start): make -k test fails, no OK line (rc=$RC)"

mk 0 0 1 0 -k test PY="$WORK/py"
[ "$RC" -ne 0 ] && no_ok_line && ok "secret scan exit 1: make -k test fails, no OK line" || bad "secret scan exit 1: make -k test fails, no OK line (rc=$RC)"

mk 0 0 0 1 -k test PY="$WORK/py"
[ "$RC" -ne 0 ] && no_ok_line && [ "$(ran sast)" -eq 1 ] && [ "$(ran sca)" -eq 1 ] &&
	ok "test-security pytest exit 1: make -k test fails, no OK line" || bad "test-security pytest exit 1: make -k test fails, no OK line (rc=$RC)"

# A tree without tools/security/tests/test_*.py is an error (exit 2), not an empty pass.
rm "$T/tools/security/tests/test_stub.py"
mk 0 0 0 0 -k test PY="$WORK/py"
[ "$RC" -ne 0 ] && no_ok_line && grep -q -F 'no tools/security/tests/test_*.py found' "$WORK/out" &&
	ok "no tools/security/tests/test_*.py: make -k test fails and says so" || bad "no tools/security/tests/test_*.py: make -k test fails and says so (rc=$RC)"
: >"$T/tools/security/tests/test_stub.py"

# A removed wiring test is an error of test-security-fetch, not a silent skip.
rm "$T/tools/tests/test_security_wiring.sh"
mk 0 0 0 0 -k test PY="$WORK/py"
[ "$RC" -ne 0 ] && no_ok_line && grep -q -F 'tools/tests/test_security_wiring.sh is missing' "$WORK/out" &&
	ok "test_security_wiring.sh missing: make -k test fails and names the file" || bad "test_security_wiring.sh missing: make -k test fails and names the file (rc=$RC)"

echo "security wiring fail closed: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
