#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Race and boundary tests for tools/security/fetch.sh (stub curl and stub sha256sum, no network): a download that is
# swapped for a symlink after it was hashed (refused before the chmod; the remaining swaps are an accepted residual, see
# the README), a temp file next to a live process of another user, a caller's soft file-size limit and the block unit
# of ulimit -f under bash, downloads exactly at the size cap and over it, a hard-linked cached file, the mode of cached
# files and concurrent runs on one cache. A check whose name starts with "known gap" documents behaviour that is not
# safe yet: it is counted and printed as GAP and does not fail the run; when the product is fixed it prints ok. A
# check whose name starts with "accepted residual" documents a swap the README leaves to the consumer: it is counted
# apart (RESID), so that a GAP count means a real gap. The last line prints both counts.
# Usage: sh tools/tests/test_security_fetch_races.sh   (from the repo root; needs python3 for the zip fixture)
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
PYTHON=${PYTHON:-python3}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
umask 022
PASS=0
FAIL=0
GAPS=0
RESIDUALS=0
ok() { PASS=$((PASS + 1)); echo "ok   - $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL - $1"; [ -f "$WORK/out" ] && sed 's/^/       | /' "$WORK/out" | head -12; return 0; }
check() { d=$1; shift; if "$@"; then ok "$d"; else bad "$d"; fi; }
gap() { d=$1; shift; if "$@"; then ok "$d"; else GAPS=$((GAPS + 1)); echo "GAP  - $d"; fi; }
residual() { d=$1; shift; if "$@"; then ok "$d"; else RESIDUALS=$((RESIDUALS + 1)); echo "RESID - $d"; fi; }
sha() { sha256sum "$1" | cut -d' ' -f1; }
STUB="$WORK/stub"
FIX="$WORK/fix"
TREE="$WORK/tree/tools/security"
mkdir -p "$STUB" "$FIX" "$TREE"
cp "$ROOT/tools/security/fetch.sh" "$TREE/fetch.sh" 2>/dev/null || :
REALSHA=$(command -v sha256sum)
cat >"$STUB/curl" <<'EOF'
#!/bin/sh
out="" hdr="" url=""
while [ $# -gt 0 ]; do
	case "$1" in
	-o) out=$2; shift 2 ;;
	-D) hdr=$2; shift 2 ;;
	--proto | --proto-redir | --max-time | --connect-timeout | --max-filesize) shift 2 ;;
	-*) shift ;;
	*) url=$1; shift ;;
	esac
done
name=${url##*/}
echo "$name $(ulimit -S -f) $(ulimit -H -f)" >>"$STUB_CAPS"
ulimit -c 0
[ -z "${STUB_SLEEP:-}" ] || sleep "$STUB_SLEEP"
[ -f "$STUB_FIX/$name" ] || exit 22
[ -z "$hdr" ] || : >"$hdr"
if [ -n "${STUB_SPARSE:-}" ] && [ "$name" = "${STUB_SPARSE_NAME:-}" ]; then
	dd if=/dev/null of="$out" bs=1 seek="$STUB_SPARSE" 2>/dev/null
else
	cp "$STUB_FIX/$name" "$out"
fi
EOF
printf '#!/bin/sh\n"%s" "$@" || exit $?\n' "$REALSHA" >"$STUB/sha256sum"
cat >>"$STUB/sha256sum" <<'EOF'
if [ -n "${STUB_HASH_SWAP:-}" ] && [ ! -e "$STUB_HASH_SWAP.done" ]; then
	: >"$STUB_HASH_SWAP.done"
	for f in "$STUB_DLDIR"/.dl.*; do rm -f "$f"; ln -s "$STUB_EVIL" "$f"; done
fi
if [ -n "${STUB_DEST_LINK:-}" ] && [ ! -e "$STUB_DEST_LINK.done" ]; then
	: >"$STUB_DEST_LINK.done"
	ln -s "$STUB_DEST_TARGET" "$STUB_DEST_LINK"
fi
EOF
cat >"$STUB/uname" <<'EOF'
#!/bin/sh
case "$1" in -s) echo Linux ;; -m) echo aarch64 ;; *) exit 1 ;; esac
EOF
chmod 755 "$STUB/curl" "$STUB/sha256sum" "$STUB/uname"
for n in opengrep_manylinux_aarch64 opengrep_manylinux_x86 osv-scanner_linux_arm64 osv-scanner_linux_amd64; do
	printf '#!/bin/sh\n# %s\n' "$n" >"$FIX/$n"
done
"$PYTHON" - "$FIX" <<'EOF'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1] + "/all.zip", "w", zipfile.ZIP_STORED) as z:
    z.writestr("d.json", b"0" * 1200000)
EOF
write_pins() { # write_pins <sha of opengrep_manylinux_aarch64>
	{
		echo "opengrep v9.0.0 linux_arm64 opengrep_manylinux_aarch64 $1"
		echo "opengrep v9.0.0 linux_x64 opengrep_manylinux_x86 $(sha "$FIX/opengrep_manylinux_x86")"
		echo "osv-scanner v8.0.0 linux_arm64 osv-scanner_linux_arm64 $(sha "$FIX/osv-scanner_linux_arm64")"
		echo "osv-scanner v8.0.0 linux_x64 osv-scanner_linux_amd64 $(sha "$FIX/osv-scanner_linux_amd64")"
	} >"$TREE/pins.txt"
}
write_pins "$(sha "$FIX/opengrep_manylinux_aarch64")"
SCRIPT="$TREE/fetch.sh"
fresh() { OUT="$WORK/cache-$1/tools"; : >"$WORK/caps"; }
run_fetch() { # run_fetch <args...>; sets RC, output in $WORK/out; extra env: $XENV
	set +e
	env STUB_FIX="$FIX" STUB_CAPS="$WORK/caps" SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" ${XENV:-} \
		sh "$SCRIPT" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
leftovers() { find "$OUT" -name '.dl.*' | wc -l | tr -d ' '; }
expect_rc() {
	if [ "$RC" -eq "$1" ] && { [ "$1" -ne 2 ] || grep -q '^security-fetch: ' "$WORK/out"; }; then ok "$2"; else bad "$2 (rc=$RC, want $1)"; fi
}
OGV=opengrep/v9.0.0
OGA=$OGV/opengrep_manylinux_aarch64
# 1. A download replaced by a symlink between its hash check and the move must not be installed.
fresh swap
mkdir -p "$OUT/$OGV"
echo evil >"$WORK/evil"
XENV="STUB_HASH_SWAP=$WORK/swapflag STUB_DLDIR=$OUT/$OGV STUB_EVIL=$WORK/evil"
run_fetch --platform linux_arm64 --no-db
XENV=""
check "a download swapped for a symlink after the hash check is not installed (exit 2)" sh -c "[ ! -L '$OUT/$OGA' ] && [ $RC -eq 2 ]"
check "the target of such a symlink keeps its mode" sh -c "[ \"\$(stat -c %a '$WORK/evil')\" = 644 ]"
# 1b. The final name turns into a symlink to a directory after the destination check: the download must not land in it.
fresh destlink
mkdir -p "$OUT/$OGV" "$WORK/victimdir"
XENV="STUB_DEST_LINK=$OUT/$OGA STUB_DEST_TARGET=$WORK/victimdir"
run_fetch --platform linux_arm64 --no-db
XENV=""
residual "accepted residual: nothing is moved into the directory a swapped final name points to (the consumer re-hashes)" sh -c "[ -z \"\$(ls -A '$WORK/victimdir')\" ]"
# 2. A temp file next to a live process of another user (kill -0 would say EPERM) is not this run's to touch.
fresh eperm
mkdir -p "$OUT/$OGV"
echo mine >"$OUT/$OGV/.dl.1.AbCdEf"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "a run next to a temp file named after pid 1 succeeds"
check "the temp file named after another user's live pid is kept as it was" sh -c "[ \"\$(cat '$OUT/$OGV/.dl.1.AbCdEf')\" = mine ]"
# 3. A caller's soft file-size limit is raised to the cap's backstop for curl (a hard limit would stay).
fresh soft
env STUB_FIX="$FIX" STUB_CAPS="$WORK/caps" SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" \
	sh -c 'ulimit -S -f 1000; exec sh "$1" --platform linux_arm64 --no-db' sh "$SCRIPT" >"$WORK/out" 2>&1 && RC=0 || RC=$?
expect_rc 0 "a run under a caller's soft file-size limit succeeds"
check "the caller's soft limit of 1000 blocks is raised to the 256 MiB backstop for curl" sh -c "[ \"\$(grep '^opengrep_manylinux_aarch64 ' '$WORK/caps' | cut -d' ' -f2)\" -ge 524289 ]"
# 3b. Under bash outside POSIX mode ulimit -f counts 1024-byte blocks: the backstop is between one and two times the cap.
fresh bashcap
if command -v bash >/dev/null 2>&1; then
	env STUB_FIX="$FIX" STUB_CAPS="$WORK/caps" SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" \
		bash "$SCRIPT" --platform linux_arm64 --no-db >"$WORK/out" 2>&1 && RC=0 || RC=$?
	expect_rc 0 "a run under bash succeeds"
	check "the backstop is between 1x and 2x the 256 MiB cap" sh -c "
		b=\$(grep '^opengrep_manylinux_aarch64 ' '$WORK/caps' | cut -d' ' -f2); [ \$((b * 512)) -ge $((256 * 1048576)) ] && [ \$((b * 512)) -le $((513 * 1048576)) ]"
else
	echo "skip - bash is missing: the 1024-byte block case does not apply"
fi
# 4. Sizes at the cap: a stream of exactly 256 MiB is accepted, one over the file-size limit is cut off (sparse files).
CAP=$((256 * 1048576))
dd if=/dev/null of="$WORK/capfile" bs=1 seek=$CAP 2>/dev/null
write_pins "$(sha "$WORK/capfile")"
fresh cap
XENV="STUB_SPARSE=$CAP STUB_SPARSE_NAME=opengrep_manylinux_aarch64"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "a binary of exactly 256 MiB is accepted"
check "it is installed with its full size, mode 755 and no temp file left" sh -c "[ \"\$(wc -c <'$OUT/$OGA')\" -eq $CAP ] && [ \"\$(stat -c %a '$OUT/$OGA')\" = 755 ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
fresh capover
XENV="STUB_SPARSE=$((CAP + 1048576)) STUB_SPARSE_NAME=opengrep_manylinux_aarch64"
run_fetch --platform linux_arm64 --no-db
expect_rc 2 "a stream 1 MiB over the cap is cut off by the file-size limit"
check "nothing is installed, no temp file is left, fetch.log says FAIL, the download is what failed" sh -c "[ ! -e '$OUT/$OGA' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ] && grep -q ' FAIL\$' '$OUT/fetch.log' && grep -q 'download failed' '$WORK/out'"
XENV=""
write_pins "$(sha "$FIX/opengrep_manylinux_aarch64")"
# 4b. The database cap is 512 MiB: a stream of exactly that size passes the download stage (and then fails the zip
# check), one MiB over is cut off by the file-size limit.
DBCAP=$((512 * 1048576))
fresh dbcap
XENV="STUB_SPARSE=$DBCAP STUB_SPARSE_NAME=all.zip"
run_fetch --platform linux_arm64
expect_rc 2 "a database stream of exactly 512 MiB is read to the end"
check "it is rejected as a zip, not as a failed download" sh -c "grep -q 'not a valid zip' '$WORK/out' && ! grep -q 'download failed' '$WORK/out'"
fresh dbcapover
XENV="STUB_SPARSE=$((DBCAP + 1048576)) STUB_SPARSE_NAME=all.zip"
run_fetch --platform linux_arm64
expect_rc 2 "a database stream 1 MiB over the cap is cut off"
check "the download is what failed and no temp file is left" sh -c "grep -q 'download failed' '$WORK/out' && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
XENV=""
# 5. A hard link under a wrong-hash cached name: the other name is neither read through nor modified.
fresh hard
mkdir -p "$OUT/$OGV"
echo precious >"$WORK/precious"
ln "$WORK/precious" "$OUT/$OGA"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "a hard-linked file with the wrong hash is replaced"
check "the other name keeps its bytes and mode, the cached name is a new file with the pinned bytes" sh -c "
	[ \"\$(cat '$WORK/precious')\" = precious ] && [ \"\$(stat -c %a '$WORK/precious')\" = 644 ] && [ \"\$(stat -c %h '$OUT/$OGA')\" -eq 1 ] &&
	[ \"\$(sha256sum <'$OUT/$OGA' | cut -d' ' -f1)\" = '$(sha "$FIX/opengrep_manylinux_aarch64")' ]"
# 6. A cached file with the right hash is kept as it is, except that a binary without the execute bit gets 0755 (N2).
fresh mode
mkdir -p "$OUT/$OGV"
cp "$FIX/opengrep_manylinux_aarch64" "$OUT/$OGA"
chmod 600 "$OUT/$OGA"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "a cached file with the right hash and mode 600 is accepted"
check "N2: a cached binary with the right hash and mode 600 ends 0755 with no download call for it" sh -c "[ \"\$(stat -c %a '$OUT/$OGA')\" = 755 ] && ! grep -q '^opengrep_manylinux_aarch64 ' '$WORK/caps'"
# 6b. Cached evidence files keep their mode (only binaries are made executable).
fresh evmode
EVO=$OUT/evidence/opengrep/v9.0.0
EVS=$OUT/evidence/osv-scanner/v8.0.0
mkdir -p "$OUT/$OGV" "$EVO" "$EVS"
cp "$FIX/opengrep_manylinux_aarch64" "$OUT/$OGA"
for f in "$EVO/opengrep_manylinux_aarch64.sig" "$EVO/opengrep_manylinux_aarch64.cert" "$EVS/multiple.intoto.jsonl" "$EVS/osv-scanner_SHA256SUMS"; do
	echo evidence >"$f"
	chmod 600 "$f"
done
run_fetch --platform linux_arm64 --no-db --with-evidence
expect_rc 0 "cached evidence files with mode 600 are accepted"
check "cached evidence files keep mode 600, the cached binary is made 0755, none of them is downloaded" sh -c "
	[ \"\$(stat -c %a '$EVO/opengrep_manylinux_aarch64.sig' '$EVO/opengrep_manylinux_aarch64.cert' '$EVS/multiple.intoto.jsonl' '$EVS/osv-scanner_SHA256SUMS' | sort -u)\" = 600 ] &&
	[ \"\$(stat -c %a '$OUT/$OGA')\" = 755 ] && ! grep -qE '^(opengrep_manylinux_aarch64|multiple.intoto.jsonl|osv-scanner_SHA256SUMS)' '$WORK/caps'"
# 7. Concurrent runs, slow downloads, database included: each run keeps to its own temp files.
cp "$FIX/all.zip" "$FIX/all.zip.keep"
fresh conc
n=0
while [ $n -lt 4 ]; do
	env STUB_FIX="$FIX" STUB_CAPS="$WORK/caps" STUB_SLEEP=1 SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" \
		sh "$SCRIPT" --platform linux_arm64 >"$WORK/out.$n" 2>&1 &
	eval "pid$n=\$!"
	n=$((n + 1))
done
rcs=""
n=0
while [ $n -lt 4 ]; do
	eval "wait \$pid$n" && r=0 || r=$?
	rcs="$rcs $r"
	n=$((n + 1))
done
cat "$WORK"/out.* >"$WORK/out"
check "four concurrent runs with the database all succeed" test "$rcs" = " 0 0 0 0"
check "no temp file is left and the zip matches its manifest" sh -c "[ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ] && grep -qx \"sha256=\$(sha256sum <'$OUT/osv-db/osv-scanner/PyPI/all.zip' | cut -d' ' -f1)\" '$OUT/osv-db/manifest.txt'"
check "every fetch.log line is whole: time name sha256 bytes state" sh -c "[ \"\$(wc -l <'$OUT/fetch.log')\" -ge 12 ] && ! grep -qvE '^[0-9T:Z-]+ [^ ]+ ([0-9a-f]{64}|-) [0-9]+ (OK|CACHED|FAIL)\$' '$OUT/fetch.log'"
# 8. Ctrl-C: SIGINT during a download ends the run with rc 130 and no temp file. A background job of a script starts
# with SIGINT ignored, so the signal is reset with env --default-signal (GNU coreutils); without it the case is skipped.
fresh sigint
if env --default-signal=INT true 2>/dev/null; then
	env --default-signal=INT STUB_FIX="$FIX" STUB_CAPS="$WORK/caps" STUB_SLEEP=3 SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" \
		sh "$SCRIPT" --platform linux_arm64 --no-db >"$WORK/out" 2>&1 &
	pid=$!
	sleep 1
	kill -s INT "$pid"
	wait "$pid" && RC=0 || RC=$?
	check "SIGINT during a download ends the run (rc 130)" test "$RC" -eq 130
	check "SIGINT leaves no temp download and no binary" sh -c "[ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ] && [ ! -e '$OUT/$OGA' ]"
else
	echo "skip - env --default-signal is missing: the SIGINT case does not apply"
fi
echo "test_security_fetch_races: $PASS passed, $FAIL failed, $GAPS known gaps, $RESIDUALS accepted residuals"
[ "$FAIL" -eq 0 ]
