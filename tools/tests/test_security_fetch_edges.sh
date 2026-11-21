#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Edge-case tests for tools/security/fetch.sh (stub curl, no network): pins.txt parser corners, non-regular and
# symlinked binaries, database size boundaries, md5 header forms, concurrency, signals, temp cleanup, a hostile
# environment and the make wiring. Temp files, symlinked or non-regular targets and size caps are in
# test_security_fetch_paths.sh.
# Usage: sh tools/tests/test_security_fetch_edges.sh   (from the repo root; needs python3 for the zip fixtures)
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
PYTHON=${PYTHON:-python3}
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); echo "ok   - $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL - $1"; [ -f "$WORK/out" ] && sed 's/^/       | /' "$WORK/out" | head -12; return 0; }
check() { d=$1; shift; if "$@"; then ok "$d"; else bad "$d"; fi; }
sha() { sha256sum "$1" | cut -d' ' -f1; }
STUB="$WORK/stub"
FIX="$WORK/fix"
BADFIX="$WORK/badfix"
DBFIX="$WORK/dbfix"
EMPTY="$WORK/empty"
TREE="$WORK/tree/tools/security"
TD="$WORK/td" # TMPDIR of the script under test
mkdir -p "$STUB" "$FIX" "$BADFIX" "$DBFIX" "$EMPTY" "$TREE"
cp "$ROOT/tools/security/fetch.sh" "$TREE/fetch.sh" 2>/dev/null || :
cat >"$STUB/curl" <<'EOF'
#!/bin/sh
out="" hdr="" url=""
echo "$*" >>"$STUB_ARGS"
all="$*"
while [ $# -gt 0 ]; do
	case "$1" in
	-o) out=$2; shift 2 ;;
	-D) hdr=$2; shift 2 ;;
	--proto | --proto-redir | --max-time | --connect-timeout | --max-filesize) shift 2 ;;
	-*) shift ;;
	*) url=$1; shift ;;
	esac
done
echo "$url" >>"$STUB_CALLS"
src="$STUB_FIX/${url##*/}"
[ -f "$src" ] || exit 22
if [ "${url##*/}" = "${STUB_404:-}" ]; then # an HTTP error page: curl -f fails, without -f it saves the page
	case "$all" in *-fsSL*) exit 22 ;; *) echo '<html>404</html>' >"$out"; exit 0 ;; esac
fi
if [ -n "$hdr" ]; then if [ -f "$src.headers" ]; then cp "$src.headers" "$hdr"; else : >"$hdr"; fi; fi
[ -z "${STUB_SLEEP:-}" ] || sleep "$STUB_SLEEP"
if [ "${STUB_PARTIAL:-}" = 1 ]; then head -c 5 "$src" >"$out"; exit 18; fi
cp "$src" "$out"
EOF
cat >"$STUB/uname" <<'EOF'
#!/bin/sh
case "$1" in -s) echo Linux ;; -m) echo aarch64 ;; *) exit 1 ;; esac
EOF
# sha256sum: the real one, except that from its STUB_SHA_FAIL_FROM-th call (counted in the file STUB_SHA_COUNT) it
# prints nothing and exits 1, as a broken tool would
printf '#!/bin/sh\nREAL="%s"\n' "$(command -v sha256sum)" >"$STUB/sha256sum"
cat >>"$STUB/sha256sum" <<'EOF'
if [ -n "${STUB_SHA_FAIL_FROM:-}" ]; then
	n=$(cat "$STUB_SHA_COUNT" 2>/dev/null || echo 0)
	n=$((n + 1))
	echo "$n" >"$STUB_SHA_COUNT"
	[ "$n" -ge "$STUB_SHA_FAIL_FROM" ] && exit 1
fi
exec "$REAL" "$@"
EOF
chmod 755 "$STUB/curl" "$STUB/uname" "$STUB/sha256sum"
MARK="$WORK/executed-marker"
for n in opengrep_manylinux_aarch64 opengrep_manylinux_x86 osv-scanner_linux_arm64 osv-scanner_linux_amd64; do
	printf '#!/bin/sh\ntouch %s\n# %s\n' "$MARK" "$n" >"$FIX/$n"
	printf '#!/bin/sh\necho wrong\n# %s\n' "$n" >"$BADFIX/$n"
	[ "$n" != opengrep_manylinux_x86 ] || head -c 3000000 /dev/zero >>"$BADFIX/$n" # an oversized wrong file
done
for f in opengrep_manylinux_aarch64.sig opengrep_manylinux_aarch64.cert multiple.intoto.jsonl osv-scanner_SHA256SUMS; do echo "$f" >"$FIX/$f"; done
"$PYTHON" - "$FIX" "$WORK/dbs" <<'EOF'
import base64, hashlib, os, sys, zipfile
fix, dbs = sys.argv[1], sys.argv[2]
os.makedirs(dbs)
def zip_of(path, total):
    # one stored member; the archive comment pads the file to exactly `total` bytes
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        z.writestr("d.json", b"0" * (total - 200))
    pad = total - os.path.getsize(path)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        z.writestr("d.json", b"0" * (total - 200))
        z.comment = b"x" * pad
    assert os.path.getsize(path) == total
zip_of(fix + "/all.zip", 1200000)
zip_of(dbs + "/exact-limit.zip", 1048576)
zip_of(dbs + "/just-over.zip", 1048577)
data = bytearray(open(fix + "/all.zip", "rb").read())
data[5000] ^= 0xFF
open(dbs + "/bad-crc.zip", "wb").write(bytes(data))
open(dbs + "/truncated.zip", "wb").write(bytes(open(fix + "/all.zip", "rb").read()[:-300]))
md5 = base64.b64encode(hashlib.md5(open(fix + "/all.zip", "rb").read()).digest()).decode()
open(dbs + "/good-upper.headers", "w").write(f"HTTP/2 200\r\nX-GOOG-HASH: MD5={md5}\r\n\r\n")
open(dbs + "/wrong-upper.headers", "w").write("HTTP/2 200\r\nX-GOOG-HASH: MD5=AAAAAAAAAAAAAAAAAAAAAA==\r\n\r\n")
open(dbs + "/empty-md5.headers", "w").write("HTTP/2 200\r\nx-goog-hash: md5=\r\n\r\n")
EOF
cp "$FIX"/opengrep_manylinux_* "$FIX"/osv-scanner_linux_* "$DBFIX/"
{
	echo '# SPDX-License-Identifier: Apache-2.0'
	echo "opengrep v9.0.0 linux_arm64 opengrep_manylinux_aarch64 $(sha "$FIX/opengrep_manylinux_aarch64")"
	echo "opengrep v9.0.0 linux_x64 opengrep_manylinux_x86 $(sha "$FIX/opengrep_manylinux_x86")"
	echo "osv-scanner v8.0.0 linux_arm64 osv-scanner_linux_arm64 $(sha "$FIX/osv-scanner_linux_arm64")"
	echo "osv-scanner v8.0.0 linux_x64 osv-scanner_linux_amd64 $(sha "$FIX/osv-scanner_linux_amd64")"
} >"$WORK/pins.good"
cp "$WORK/pins.good" "$TREE/pins.txt"
X=""
SCRIPT="$TREE/fetch.sh"
SFIX="$FIX"
fresh() { # fresh <name>: new empty cache dir, empty call logs, empty TMPDIR
	rm -rf "$WORK/cache-$1"
	OUT="$WORK/cache-$1/nested/tools"
	: >"$WORK/calls"
	: >"$WORK/args"
	rm -rf "$TD"
	mkdir -p "$TD"
}
run_fetch() { # run_fetch <args...>; sets RC, output in $WORK/out
	set +e
	env STUB_FIX="$SFIX" STUB_CALLS="$WORK/calls" STUB_ARGS="$WORK/args" SECURITY_TOOLS_DIR="$OUT" TMPDIR="$TD" $X \
		PATH="$STUB:$PATH" sh "$SCRIPT" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
with() { X=$1; shift; run_fetch "$@"; X=""; }
withfix() { SFIX=$1; shift; run_fetch "$@"; SFIX="$FIX"; }
calls() { wc -l <"$WORK/calls" | tr -d ' '; }
leftovers() { find "$OUT" -name '.dl.*' | wc -l | tr -d ' '; }
tmpleft() { ls -A "$TD" | wc -l | tr -d ' '; }
expect_rc() {
	if [ "$RC" -eq "$1" ] && { [ "$1" -ne 2 ] || grep -q '^security-fetch: ' "$WORK/out"; }; then ok "$2"; else bad "$2 (rc=$RC, want $1)"; fi
}
DB=osv-db/osv-scanner/PyPI/all.zip
OGA=opengrep/v9.0.0/opengrep_manylinux_aarch64
OGX=opengrep/v9.0.0/opengrep_manylinux_x86
# 1. pins.txt parser: unusual but valid layouts are accepted, hostile fields are refused before any download.
good_pins() { # good_pins <description>: the pins file in place is accepted
	fresh pinsok
	run_fetch --platform all --no-db
	expect_rc 0 "pins.txt: $1 is accepted"
	check "pins.txt: $1 fetches all four assets" test "$(calls)" = 4
}
awk -v OFS='\t' 'NR > 1 { $1 = $1 } { print }' "$WORK/pins.good" >"$TREE/pins.txt"
good_pins "tab-separated columns"
awk '{ if (NR > 1) print "   " $0 "   "; else print }' "$WORK/pins.good" >"$TREE/pins.txt"
good_pins "leading and trailing blanks"
{ echo; echo '   # indented comment'; cat "$WORK/pins.good"; echo '# trailing comment'; echo; } >"$TREE/pins.txt"
good_pins "blank and indented comment lines"
printf '%s' "$(cat "$WORK/pins.good")" >"$TREE/pins.txt"
good_pins "a missing final newline"
bad_field() { # bad_field <description> <field 1-5 of the opengrep x64 line> <value>
	awk -v n="$2" -v v="$3" 'NR == 3 { $n = v } { print }' "$WORK/pins.good" >"$TREE/pins.txt"
	fresh badfield
	run_fetch --platform all --no-db
	expect_rc 2 "pins.txt: $1 exits 2"
	check "pins.txt: $1 downloads nothing and creates no cache" sh -c "[ \"\$(wc -l <'$WORK/calls')\" -eq 0 ] && [ ! -e '$OUT' ]"
}
bad_field "asset with a slash" 4 a/b
bad_field "asset with a slash after a letter" 4 a/../../x
check "the pins error names the line" grep -q 'pins.txt line 3: bad asset name' "$WORK/out"
bad_field "dash-leading asset" 4 -rf
bad_field "asset with a command substitution" 4 '$(touch_x)'
bad_field "asset with a non-ASCII letter" 4 "$(printf 'caf\303\251')"
bad_field "second version of one tool" 2 v9.0.1
bad_version() { # bad_version <description> <value>: both opengrep lines carry the same unusual version
	awk -v v="$2" 'NR == 2 || NR == 3 { $2 = v } { print }' "$WORK/pins.good" >"$TREE/pins.txt"
	fresh badver
	run_fetch --platform all --no-db
	expect_rc 2 "pins.txt: $1 exits 2"
	check "pins.txt: $1 downloads nothing" test "$(calls)" = 0
}
bad_version "version without the patch part" v1.2
bad_version "version without the v" 1.2.3
bad_version "pre-release version" v1.2.3-rc1
bad_version "version with a path" 'v1.2.3/..'
bad_field "digest of 64 non-hex letters" 5 "$(printf 'g%.0s' $(seq 1 64))"
bad_field "digest in upper case" 5 "$(printf 'A%.0s' $(seq 1 64))"
bad_field "digest with a 0x prefix" 5 "0x$(printf '0%.0s' $(seq 1 62))"
sed 's/ \([0-9a-f]*\)$/ \U\1/' "$WORK/pins.good" >"$TREE/pins.txt"
fresh utf8
with LC_ALL=C.UTF-8 --platform all --no-db
expect_rc 2 "upper-case digests are refused in a UTF-8 locale too"
printf '\357\273\277' >"$TREE/pins.txt"
cat "$WORK/pins.good" >>"$TREE/pins.txt"
fresh bom
run_fetch --platform all --no-db
expect_rc 2 "pins.txt with a byte-order mark exits 2"
{ head -n 2 "$WORK/pins.good"; printf '\r\n'; tail -n 3 "$WORK/pins.good"; } >"$TREE/pins.txt"
fresh crblank
run_fetch --platform all --no-db
expect_rc 2 "a blank line with a carriage return exits 2"
: >"$TREE/pins.txt"
fresh emptypins
run_fetch --platform all --no-db
expect_rc 2 "an empty pins.txt exits 2"
rm -f "$TREE/pins.txt"
fresh nopins
run_fetch --platform all --no-db
expect_rc 2 "a missing pins.txt exits 2"
mkdir "$TREE/pins.txt"
fresh dirpins
run_fetch --platform all --no-db
expect_rc 2 "a pins.txt that is a directory exits 2"
rmdir "$TREE/pins.txt"
cp "$WORK/pins.good" "$TREE/pins.txt"
check "no temp directory is left after the pins errors" test "$(tmpleft)" = 0
# 2. The environment cannot redirect the script: URLs, pins path, cache and temp names are not read from it.
fresh envpoison
with "OPENGREP_URL=http://127.0.0.1:9/x OSV_URL=http://127.0.0.1:9/y DB_URL=http://127.0.0.1:9/z PINS=/nonexistent/pins HERE=/nonexistent DIR=/nonexistent/dir DL=/nonexistent/dl TMP=/nonexistent/tmp DB_MIN_BYTES=1" --platform linux_arm64
expect_rc 0 "variables named like the script's own do not change its behaviour"
check "only the built-in https URLs were requested" sh -c "! grep -v '^https://' '$WORK/calls' && [ \"\$(grep -c 'github.com\\|googleapis.com' '$WORK/calls')\" = 3 ]"
check "nothing was created at the poisoned paths" test ! -e /nonexistent
fresh sp
OUT="$WORK/a dir/with spaces"
TD="$WORK/t m p"
mkdir -p "$TD"
run_fetch --platform linux_arm64
expect_rc 0 "spaces in the cache dir and in TMPDIR work"
check "no temp entry is left with spaces in TMPDIR" test "$(tmpleft)" = 0
TD="$WORK/td"
# 3. Non-regular and symlinked cache entries.
fresh isdir
mkdir -p "$OUT/$OGX"
run_fetch --platform linux_x64 --no-db
expect_rc 2 "a directory in place of a binary exits 2"
check "the directory is left alone" test -d "$OUT/$OGX"
fresh fifo
mkdir -p "$OUT/opengrep/v9.0.0"
mkfifo "$OUT/$OGX"
timeout 20 sh -c "SECURITY_TOOLS_DIR='$OUT' STUB_FIX='$FIX' STUB_CALLS='$WORK/calls' STUB_ARGS='$WORK/args' TMPDIR='$TD' PATH='$STUB:$PATH' sh '$SCRIPT' --platform linux_x64 --no-db >'$WORK/out' 2>&1" && RC=0 || RC=$?
expect_rc 2 "a FIFO in place of a binary exits 2 without hanging"
fresh dangling
mkdir -p "$OUT/opengrep/v9.0.0"
ln -s "$WORK/nowhere" "$OUT/$OGX"
run_fetch --platform linux_x64 --no-db
expect_rc 2 "a dangling symlink in place of a binary exits 2"
check "nothing was written through the dangling symlink" test ! -e "$WORK/nowhere"
fresh http404
with STUB_404=opengrep_manylinux_aarch64.sig --platform linux_arm64 --no-db --with-evidence
expect_rc 2 "an evidence file that answers with an HTTP error page exits 2"
check "the error page is not kept as evidence" test ! -e "$OUT/evidence/opengrep/v9.0.0/opengrep_manylinux_aarch64.sig"
# 4. Size: a download is bounded by a wrong-hash rejection only.
fresh big
withfix "$BADFIX" --platform linux_x64 --no-db
expect_rc 2 "an oversized wrong file is rejected"
check "the oversized file is deleted" sh -c "[ ! -e '$OUT/$OGX' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
# 5. The OSV database: size boundary, corrupt archives, md5 header forms, missing unzip.
dbcase() { # dbcase <zip> <headers or -> <rc> <description>
	fresh dbcase
	run_fetch --platform linux_x64
	prev=$(sha "$OUT/$DB")
	cp "$WORK/dbs/$1" "$DBFIX/all.zip"
	rm -f "$DBFIX/all.zip.headers"
	[ "$2" = - ] || cp "$WORK/dbs/$2" "$DBFIX/all.zip.headers"
	withfix "$DBFIX" --platform linux_x64
	expect_rc "$3" "$4"
	if [ "$3" -eq 2 ]; then
		check "$4: the previous database stays" test "$(sha "$OUT/$DB")" = "$prev"
	else
		check "$4: the new database is stored" test "$(sha "$OUT/$DB")" = "$(sha "$WORK/dbs/$1")"
	fi
	check "$4: no temp file is left" test "$(leftovers)" = 0
}
dbcase exact-limit.zip - 2 "a database of exactly 1 MiB is refused"
dbcase just-over.zip - 0 "a database of 1 MiB + 1 byte is accepted"
dbcase bad-crc.zip - 2 "a database with a corrupt member is refused"
dbcase truncated.zip - 2 "a truncated archive over 1 MiB is refused"
cp "$FIX/all.zip" "$WORK/dbs/good.zip"
dbcase good.zip good-upper.headers 0 "an upper-case X-GOOG-HASH MD5 header that matches"
dbcase good.zip wrong-upper.headers 2 "an upper-case X-GOOG-HASH MD5 header that differs is refused"
dbcase good.zip empty-md5.headers 0 "an empty md5 value is treated as no md5 header"
fresh nounzip
NOUNZIP="$WORK/nounzip"
mkdir -p "$NOUNZIP"
for t in awk sed grep cut tr wc mv rm mkdir chmod date dirname mktemp cat head tail od base64 sha256sum md5sum stat cp; do ln -s "$(command -v "$t")" "$NOUNZIP/$t"; done
ln -s "$STUB/curl" "$STUB/uname" "$NOUNZIP/"
set +e
env STUB_FIX="$FIX" STUB_CALLS="$WORK/calls" STUB_ARGS="$WORK/args" SECURITY_TOOLS_DIR="$OUT" TMPDIR="$TD" PATH="$NOUNZIP" /bin/sh "$SCRIPT" --platform linux_x64 >"$WORK/out" 2>&1
RC=$?
set -e
expect_rc 2 "a missing unzip exits 2"
check "a missing unzip is named in the message" grep -q unzip "$WORK/out"
check "the pinned binary is already in place when unzip is missing" test -f "$OUT/$OGX"
fresh dbpartial
run_fetch --platform linux_x64
prev=$(sha "$OUT/$DB")
with STUB_PARTIAL=1 --platform linux_x64
expect_rc 2 "a partial database download exits 2"
check "a partial database download leaves the previous database" test "$(sha "$OUT/$DB")" = "$prev"
# 5b. A sha256sum that fails with no output must stop the run (N5): an empty hash is never logged or put in the manifest.
WHOLE_LOG='^[0-9T:Z-]+ [^ ]+ ([0-9a-f]{64}|-) [0-9]+ (OK|CACHED|FAIL)$'
fresh nosha
rm -f "$WORK/shacount"
with "STUB_SHA_FAIL_FROM=1 STUB_SHA_COUNT=$WORK/shacount" --platform linux_x64 --no-db
expect_rc 2 "a sha256sum that fails with no output ends the run with exit 2"
check "the failed hash is named, not reported as a checksum mismatch" sh -c "grep -q 'security-fetch: cannot hash' '$WORK/out' && ! grep -q 'checksum mismatch' '$WORK/out'"
check "nothing is installed, no temp file is left, fetch.log has no line without a hash" sh -c "[ ! -e '$OUT/$OGX' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ] && ! grep -qvE '$WHOLE_LOG' '$OUT/fetch.log' 2>/dev/null"
fresh noshadb
run_fetch --platform linux_x64
cp "$OUT/osv-db/manifest.txt" "$WORK/manifest.before"
prev=$(sha "$OUT/$DB")
rm -f "$WORK/shacount"
with "STUB_SHA_FAIL_FROM=3 STUB_SHA_COUNT=$WORK/shacount" --platform linux_x64
expect_rc 2 "a sha256sum that fails on the database ends the run with exit 2"
check "manifest.txt is as before and has a sha256, the database is kept, no temp file is left" sh -c "cmp -s '$WORK/manifest.before' '$OUT/osv-db/manifest.txt' && ! grep -qx 'sha256=' '$OUT/osv-db/manifest.txt' && [ \"\$(sha256sum <'$OUT/$DB' | cut -d' ' -f1)\" = '$prev' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ]"
check "fetch.log has no line without a hash" sh -c "! grep -qvE '$WHOLE_LOG' '$OUT/fetch.log'"
# 6. Temp cleanup and signals.
fresh clean_ok
run_fetch --platform all
check "a good run leaves nothing in TMPDIR" test "$(tmpleft)" = 0
fresh clean_bad
withfix "$BADFIX" --platform linux_x64 --no-db
check "a failed run leaves nothing in TMPDIR" test "$(tmpleft)" = 0
fresh help
run_fetch --help
expect_rc 0 "--help exits 0"
check "--help prints the usage and downloads nothing" sh -c "grep -q '^# Usage: sh tools/security/fetch.sh' '$WORK/out' && [ ! -e '$OUT' ] && [ \"\$(wc -l <'$WORK/calls')\" -eq 0 ]"
fresh term
set +e
env STUB_FIX="$FIX" STUB_CALLS="$WORK/calls" STUB_ARGS="$WORK/args" STUB_SLEEP=2 SECURITY_TOOLS_DIR="$OUT" TMPDIR="$TD" PATH="$STUB:$PATH" \
	sh "$SCRIPT" --platform linux_x64 --no-db >"$WORK/out" 2>&1 &
pid=$!
i=0
while [ ! -s "$WORK/calls" ] && [ "$i" -lt 50 ]; do sleep 0.2; i=$((i + 1)); done
kill -TERM "$pid"
wait "$pid"
RC=$?
set -e
check "SIGTERM during a download ends the run (rc 143)" test "$RC" -eq 143
check "SIGTERM leaves no temp download, no binary and no TMPDIR entry" sh -c "[ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ] && [ ! -e '$OUT/$OGX' ] && [ \"\$(ls -A '$TD' | wc -l)\" -eq 0 ]"
# 7. Concurrent runs on one cache.
fresh conc
for n in 1 2 3; do
	env STUB_FIX="$FIX" STUB_CALLS="$WORK/calls" STUB_ARGS="$WORK/args" STUB_SLEEP=1 SECURITY_TOOLS_DIR="$OUT" TMPDIR="$TD" PATH="$STUB:$PATH" \
		sh "$SCRIPT" --platform all >"$WORK/out.$n" 2>&1 &
	eval "pid$n=$!"
done
rcs=""
for n in 1 2 3; do
	eval "p=\$pid$n"
	wait "$p" && rcs="$rcs 0" || rcs="$rcs $?"
done
check "three concurrent runs all succeed" test "$rcs" = " 0 0 0"
check "concurrent runs leave the right bytes, the right mode and no temp file" sh -c "
	[ \"\$(sha256sum '$OUT/$OGA' | cut -d' ' -f1)\" = '$(sha "$FIX/opengrep_manylinux_aarch64")' ] &&
	[ \"\$(sha256sum '$OUT/$OGX' | cut -d' ' -f1)\" = '$(sha "$FIX/opengrep_manylinux_x86")' ] &&
	[ \"\$(stat -c %a '$OUT/$OGA')\" = 755 ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" -eq 0 ] &&
	[ \"\$(sha256sum '$OUT/$DB' | cut -d' ' -f1)\" = '$(sha "$FIX/all.zip")' ] && grep -qx 'sha256=$(sha "$FIX/all.zip")' '$OUT/osv-db/manifest.txt'"
check "concurrent runs leave nothing in TMPDIR" test "$(tmpleft)" = 0
check "nothing was executed by any of the runs" test ! -e "$MARK"
# 8. Make wiring: the network target is reachable only by name.
cd "$ROOT"
mk() { env -u MAKEFLAGS -u MFLAGS -u MAKELEVEL make "$@"; }
mk -n test >"$WORK/plan" 2>/dev/null || : >"$WORK/plan"
check "the plan of make test is not empty and never names the security-fetch target or curl" sh -c "[ -s '$WORK/plan' ] && ! grep -Eq '(^|[^-_a-z])security-fetch|curl' '$WORK/plan'"
mk -qp >"$WORK/db" 2>/dev/null || :
check "no make target other than .PHONY lists security-fetch as a prerequisite" sh -c "
	[ -s '$WORK/db' ] && ! awk -F: '/^[^#.[:space:]][^:=]*:([^=]|\$)/ && \$1 != \"security-fetch\" && \$2 ~ /(^| )security-fetch( |\$)/ { f = 1 } END { exit !f }' '$WORK/db'"
check "Makefile and fragments name security-fetch only in comments, .PHONY and its own rule" sh -c "
	! git grep -nE '(^|[^-_a-z])security-fetch' -- Makefile 'mk/*.mk' | grep -vE ':[0-9]+:(#|\\.PHONY|security-fetch:)'"
fresh makerun
set +e
env STUB_FIX="$EMPTY" STUB_CALLS="$WORK/calls" STUB_ARGS="$WORK/args" SECURITY_TOOLS_DIR="$OUT" TMPDIR="$TD" PATH="$STUB:$PATH" \
	env -u MAKEFLAGS -u MFLAGS -u MAKELEVEL make -s security-fetch >"$WORK/out" 2>&1
RC=$?
set -e
check "make security-fetch with a failing curl exits non-zero" test "$RC" -ne 0
check "make security-fetch reached curl once, for the first pinned opengrep asset" sh -c "
	[ \"\$(wc -l <'$WORK/calls')\" -eq 1 ] && grep -qx 'https://github.com/opengrep/opengrep/releases/download/v1.31.0/opengrep_manylinux_aarch64' '$WORK/calls'"
check "make security-fetch names the failed download and exits 2 from the script" sh -c "grep -q '^security-fetch: download failed: https://github.com/opengrep' '$WORK/out'"
echo "test_security_fetch_edges: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
