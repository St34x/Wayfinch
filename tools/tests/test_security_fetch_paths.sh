#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Path-safety tests for tools/security/fetch.sh (stub curl, no network): a symlink planted at a temp name, symlinked
# or non-regular final names (binary, database, manifest, evidence, fetch.log), foreign temp files left untouched, a
# backslash in the cache dir, file modes, the md5_checked manifest line and the per-kind download size caps.
# Usage: sh tools/tests/test_security_fetch_paths.sh   (from the repo root; needs python3 for the zip fixture)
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
ok() { PASS=$((PASS + 1)); echo "ok   - $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL - $1"; [ -f "$WORK/out" ] && sed 's/^/       | /' "$WORK/out" | head -12; return 0; }
check() { d=$1; shift; if "$@"; then ok "$d"; else bad "$d"; fi; }
sha() { sha256sum "$1" | cut -d' ' -f1; }
STUB="$WORK/stub"
FIX="$WORK/fix"
DBFIX="$WORK/dbfix"
TREE="$WORK/tree/tools/security"
mkdir -p "$STUB" "$FIX" "$DBFIX" "$TREE"
cp "$ROOT/tools/security/fetch.sh" "$TREE/fetch.sh" 2>/dev/null || :
cat >"$STUB/curl" <<'EOF'
#!/bin/sh
out="" hdr="" url="" maxf=none
while [ $# -gt 0 ]; do
	case "$1" in
	-o) out=$2; shift 2 ;;
	-D) hdr=$2; shift 2 ;;
	--max-filesize) maxf=$2; shift 2 ;;
	--proto | --proto-redir | --max-time | --connect-timeout) shift 2 ;;
	-*) shift ;;
	*) url=$1; shift ;;
	esac
done
echo "$url" >>"$STUB_CALLS"
echo "${url##*/} $maxf $(ulimit -f)" >>"$STUB_CAPS"
src="$STUB_FIX/${url##*/}"
[ -f "$src" ] || exit 22
if [ -n "$hdr" ]; then if [ -f "$src.headers" ]; then cp "$src.headers" "$hdr"; else : >"$hdr"; fi; fi
if [ -n "${STUB_SWAP:-}" ]; then rm -f "$out"; ln -s "$STUB_SWAP" "$out"; else cp "$src" "$out"; fi
EOF
cat >"$STUB/uname" <<'EOF'
#!/bin/sh
case "$1" in -s) echo Linux ;; -m) echo aarch64 ;; *) exit 1 ;; esac
EOF
chmod 755 "$STUB/curl" "$STUB/uname"
for n in opengrep_manylinux_aarch64 opengrep_manylinux_x86 osv-scanner_linux_arm64 osv-scanner_linux_amd64; do
	printf '#!/bin/sh\n# %s\n' "$n" >"$FIX/$n"
done
for f in opengrep_manylinux_aarch64.sig opengrep_manylinux_aarch64.cert multiple.intoto.jsonl osv-scanner_SHA256SUMS; do echo "$f" >"$FIX/$f"; done
"$PYTHON" - "$FIX" "$DBFIX" <<'EOF'
import base64, hashlib, sys, zipfile
fix, dbfix = sys.argv[1:3]
with zipfile.ZipFile(fix + "/all.zip", "w", zipfile.ZIP_STORED) as z:
    z.writestr("d.json", b"0" * 1200000)
md5 = base64.b64encode(hashlib.md5(open(fix + "/all.zip", "rb").read()).digest()).decode()
open(dbfix + "/all.zip.headers", "w").write(f"HTTP/2 200\r\nx-goog-hash: md5={md5}\r\n\r\n")
EOF
cp "$FIX"/opengrep_manylinux_* "$FIX"/osv-scanner_linux_* "$FIX/all.zip" "$DBFIX/"
{
	echo "opengrep v9.0.0 linux_arm64 opengrep_manylinux_aarch64 $(sha "$FIX/opengrep_manylinux_aarch64")"
	echo "opengrep v9.0.0 linux_x64 opengrep_manylinux_x86 $(sha "$FIX/opengrep_manylinux_x86")"
	echo "osv-scanner v8.0.0 linux_arm64 osv-scanner_linux_arm64 $(sha "$FIX/osv-scanner_linux_arm64")"
	echo "osv-scanner v8.0.0 linux_x64 osv-scanner_linux_amd64 $(sha "$FIX/osv-scanner_linux_amd64")"
} >"$TREE/pins.txt"
SCRIPT="$TREE/fetch.sh"
SFIX="$FIX"
fresh() { # fresh <name>: new empty cache dir and call logs
	OUT="$WORK/cache-$1/nested/tools"
	: >"$WORK/calls"
	: >"$WORK/caps"
}
run_fetch() { # run_fetch <args...>; sets RC, output in $WORK/out
	set +e
	env STUB_FIX="$SFIX" STUB_CALLS="$WORK/calls" STUB_CAPS="$WORK/caps" SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" \
		sh "$SCRIPT" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
leftovers() { find "$OUT" -name '.dl.*' | wc -l | tr -d ' '; }
expect_rc() {
	if [ "$RC" -eq "$1" ] && { [ "$1" -ne 2 ] || grep -q '^security-fetch: ' "$WORK/out"; }; then ok "$2"; else bad "$2 (rc=$RC, want $1)"; fi
}
DB=osv-db/osv-scanner/PyPI/all.zip
OGV=opengrep/v9.0.0
OGA=$OGV/opengrep_manylinux_aarch64
# 1. Size caps: every download gets --max-filesize and a matching file-size limit (ulimit -f, 512-byte blocks).
cap_ok() { # cap_ok <downloaded name> <min cap> <max cap>
	set -- "$1" "$2" "$3" $(grep "^$1 " "$WORK/caps")
	[ $# -eq 6 ] && [ "$5" -ge "$2" ] && [ "$5" -le "$3" ] && [ $(($6 * 512)) -ge "$5" ] && [ $(($6 * 512)) -lt $(($5 + 1048576)) ]
}
fresh caps
run_fetch --platform linux_arm64 --with-evidence
expect_rc 0 "a download with evidence succeeds"
check "a binary gets a size cap between 100 MiB and 1 GiB" cap_ok opengrep_manylinux_aarch64 $((100 * 1048576)) $((1024 * 1048576))
check "the second tool gets the same kind of cap" cap_ok osv-scanner_linux_arm64 $((100 * 1048576)) $((1024 * 1048576))
check "the database gets a size cap between 100 MiB and 4 GiB" cap_ok all.zip $((100 * 1048576)) $((4096 * 1048576))
check "an evidence file gets a size cap between 1 MiB and 64 MiB" cap_ok opengrep_manylinux_aarch64.sig 1048576 67108864
check "binary 755, database 644, manifest 644, evidence 644" sh -c "
	cd '$OUT' && [ \"\$(stat -c %a $OGA)\" = 755 ] && [ \"\$(stat -c %a $DB)\" = 644 ] && [ \"\$(stat -c %a osv-db/manifest.txt)\" = 644 ] &&
	[ \"\$(stat -c %a evidence/$OGV/opengrep_manylinux_aarch64.sig)\" = 644 ]"
check "no header: the manifest says md5_checked=no" grep -qx 'md5_checked=no' "$OUT/osv-db/manifest.txt"
fresh md5
SFIX="$DBFIX"
run_fetch --platform linux_arm64
SFIX="$FIX"
check "a matching x-goog-hash md5: the manifest says md5_checked=yes" grep -qx 'md5_checked=yes' "$OUT/osv-db/manifest.txt"
# 2. A symlink planted at a temp name is never followed; temp files of other runs (dead pid, live pid, no pid) stay.
fresh planted
mkdir -p "$OUT/$OGV"
echo untouched >"$WORK/victim"
env STUB_FIX="$FIX" STUB_CALLS="$WORK/calls" STUB_CAPS="$WORK/caps" SECURITY_TOOLS_DIR="$OUT" PATH="$STUB:$PATH" \
	sh -c 'ln -s "$1" "$2/.dl.$$"; exec sh "$3" --platform linux_arm64 --no-db' sh "$WORK/victim" "$OUT/$OGV" "$SCRIPT" >"$WORK/out" 2>&1 && RC=0 || RC=$?
expect_rc 0 "a symlink at .dl.<pid> does not stop the run"
check "the symlink target was not written, chmod-ed or hashed into the binary" sh -c "[ \"\$(cat '$WORK/victim')\" = untouched ] && [ \"\$(stat -c %a '$WORK/victim')\" = 644 ]"
check "the binary is a regular file with the pinned bytes" sh -c "[ -f '$OUT/$OGA' ] && [ ! -L '$OUT/$OGA' ] && [ \"\$(sha256sum <'$OUT/$OGA' | cut -d' ' -f1)\" = '$(sha "$FIX/opengrep_manylinux_aarch64")' ]"
fresh foreign
dead=$(sh -c 'echo $$')
sleep 60 &
live=$!
mkdir -p "$OUT/$OGV" "$OUT/osv-db/osv-scanner/PyPI"
D1="$OUT/$OGV"
D2="$OUT/osv-db/osv-scanner/PyPI"
D3="$OUT/osv-db"
echo half >"$D1/.dl.$dead"
echo half >"$D1/.dl.$dead.AbCdEf"
ln -s "$WORK/victim" "$D1/.dl.$dead.link"
echo half >"$D2/.dl.$dead.XyZ123"
echo half >"$D3/.dl.$dead.XyZ123"
echo mine >"$D1/.dl.$live.AbCdEf"
echo notes >"$D1/.dl.notes"
run_fetch --platform linux_arm64
kill "$live" 2>/dev/null || :
expect_rc 0 "a run next to temp files of other runs succeeds"
check "foreign .dl.* files (dead pid, live pid, no pid) are all left untouched, in all three directories" sh -c "
	[ \"\$(cat '$D1/.dl.$dead')\" = half ] && [ \"\$(cat '$D1/.dl.$dead.AbCdEf')\" = half ] && [ -L '$D1/.dl.$dead.link' ] &&
	[ \"\$(cat '$D2/.dl.$dead.XyZ123')\" = half ] && [ \"\$(cat '$D3/.dl.$dead.XyZ123')\" = half ] &&
	[ \"\$(cat '$D1/.dl.$live.AbCdEf')\" = mine ] && [ \"\$(cat '$D1/.dl.notes')\" = notes ]"
check "a stale symlink's target is left alone" sh -c "[ \"\$(cat '$WORK/victim')\" = untouched ]"
check "the run's own temp files are gone: only the foreign ones remain (7)" test "$(leftovers)" = 7
# 3. Symlinked or non-regular final names are refused (exit 2), nothing is written through them or left behind.
fresh evlink
mkdir -p "$OUT/evidence/$OGV" "$WORK/evdir"
ln -s "$WORK/evdir" "$OUT/evidence/$OGV/opengrep_manylinux_aarch64.sig"
run_fetch --platform linux_arm64 --no-db --with-evidence
expect_rc 2 "an evidence name that is a symlink to a directory exits 2"
check "nothing landed in that directory and no temp file is left" sh -c "[ -z \"\$(ls -A '$WORK/evdir')\" ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
fresh evfilelink
mkdir -p "$OUT/evidence/$OGV"
echo outside >"$WORK/evfile"
ln -s "$WORK/evfile" "$OUT/evidence/$OGV/opengrep_manylinux_aarch64.sig"
run_fetch --platform linux_arm64 --no-db --with-evidence
expect_rc 2 "an evidence name that is a symlink to a regular file exits 2"
check "it is not logged as CACHED, its target keeps its bytes and mode, no temp file is left" sh -c "
	[ \"\$(cat '$WORK/evfile')\" = outside ] && [ \"\$(stat -c %a '$WORK/evfile')\" = 644 ] && [ -L '$OUT/evidence/$OGV/opengrep_manylinux_aarch64.sig' ] &&
	! grep -q 'opengrep_manylinux_aarch64.sig .* CACHED' '$OUT/fetch.log' && grep -q 'not a regular file' '$WORK/out' && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
fresh dbdir
mkdir -p "$OUT/$DB"
run_fetch --platform linux_arm64
expect_rc 2 "a directory in place of all.zip exits 2"
check "the directory stays empty and no temp file is left" sh -c "[ -z \"\$(ls -A '$OUT/$DB')\" ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
fresh mandir
mkdir -p "$OUT/osv-db/manifest.txt"
run_fetch --platform linux_arm64
expect_rc 2 "a directory in place of manifest.txt exits 2"
check "no database was moved in and no temp file is left" sh -c "[ ! -e '$OUT/$DB' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
fresh dblink
mkdir -p "$OUT/osv-db/osv-scanner/PyPI"
echo precious >"$WORK/precious"
ln -s "$WORK/precious" "$OUT/$DB"
run_fetch --platform linux_arm64
expect_rc 2 "an all.zip symlink exits 2"
check "the target of the all.zip symlink is left alone" sh -c "[ \"\$(cat '$WORK/precious')\" = precious ] && [ -L '$OUT/$DB' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
fresh manlink
mkdir -p "$OUT/osv-db"
ln -s "$WORK/precious" "$OUT/osv-db/manifest.txt"
run_fetch --platform linux_arm64
expect_rc 2 "a manifest.txt symlink exits 2"
check "the target of the manifest symlink is left alone" test "$(cat "$WORK/precious")" = precious
for kind in link dir; do
	fresh log$kind
	mkdir -p "$OUT"
	if [ "$kind" = link ]; then ln -s "$WORK/precious" "$OUT/fetch.log"; else mkdir "$OUT/fetch.log"; fi
	run_fetch --platform linux_arm64
	expect_rc 2 "a fetch.log that is a $kind exits 2"
	check "a fetch.log $kind: nothing is downloaded and the target is left alone" sh -c "[ ! -s '$WORK/calls' ] && [ \"\$(cat '$WORK/precious')\" = precious ]"
done
fresh swap
cp "$FIX/opengrep_manylinux_aarch64" "$WORK/swapfile"
export STUB_SWAP="$WORK/swapfile"
run_fetch --platform linux_arm64 --no-db
unset STUB_SWAP
expect_rc 2 "a download that turns into a symlink to a file with the pinned bytes exits 2"
check "the binary was not installed and the target keeps its mode" sh -c "[ ! -e '$OUT/$OGA' ] && [ \"\$(stat -c %a '$WORK/swapfile')\" = 644 ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
# 4. A backslash in the cache dir does not break the hash check (sha256sum prefixes such names with a backslash).
fresh bslash
OUT="$WORK/back\\slash"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "a cache dir with a backslash in its name works"
: >"$WORK/calls"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "a second run hashes the cached file in that dir"
check "the second run logged CACHED and nothing was downloaded" sh -c "grep -q ' CACHED\$' '$OUT/fetch.log' && [ ! -s '$WORK/calls' ]"
echo "test_security_fetch_paths: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
