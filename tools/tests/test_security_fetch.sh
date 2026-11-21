#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Tests for tools/security/fetch.sh. No network: a stub `curl` earlier in PATH serves files from a fixture
# directory, and the script under test is a copy placed next to a fixture pins.txt (the script reads its pins from
# its own directory and takes no URL or pins path from the environment).
#
# Usage: sh tools/tests/test_security_fetch.sh   (from the repo root; needs python3 for the zip fixture)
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
bad() { FAIL=$((FAIL + 1)); echo "FAIL - $1"; [ -f "$WORK/out" ] && sed 's/^/       | /' "$WORK/out"; return 0; }
check() { # check <description> <command...>: the command succeeds
	d=$1
	shift
	if "$@"; then ok "$d"; else bad "$d"; fi
}
sha() { sha256sum "$1" | cut -d' ' -f1; }

STUB="$WORK/stub"
FIX="$WORK/fix" # good fixtures
BADFIX="$WORK/badfix" # binaries with the wrong bytes
DBFIX="$WORK/dbfix" # good binaries, database variants
TREE="$WORK/tree/tools/security"
mkdir -p "$STUB" "$FIX" "$BADFIX" "$DBFIX" "$TREE"
cp "$ROOT/tools/security/fetch.sh" "$TREE/fetch.sh" 2>/dev/null || :

cat >"$STUB/curl" <<'EOF'
#!/bin/sh
# stub curl: serves $STUB_FIX/<basename of the URL>; logs the URL and the arguments
out="" hdr="" url=""
echo "$*" >>"$STUB_ARGS"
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
name=${url##*/}
src="$STUB_FIX/$name"
[ "$name" != "${STUB_FAIL:-}" ] && [ -f "$src" ] || exit 22
if [ -n "$hdr" ]; then if [ -f "$src.headers" ]; then cp "$src.headers" "$hdr"; else : >"$hdr"; fi; fi
if [ "${STUB_PARTIAL:-}" = 1 ]; then head -c 5 "$src" >"$out"; exit 18; fi
cp "$src" "$out"
EOF
cat >"$STUB/uname" <<'EOF'
#!/bin/sh
case "$1" in -s) echo "${STUB_OS:-Linux}" ;; -m) echo "${STUB_CPU:-aarch64}" ;; *) exit 1 ;; esac
EOF
chmod 755 "$STUB/curl" "$STUB/uname"

# Fixtures: "binaries" that would leave a marker if anything ever executed them.
MARK="$WORK/executed-marker"
for n in opengrep_manylinux_aarch64 opengrep_manylinux_x86 osv-scanner_linux_arm64 osv-scanner_linux_amd64; do
	printf '#!/bin/sh\ntouch %s\n# %s\n' "$MARK" "$n" >"$FIX/$n"
	printf '#!/bin/sh\necho wrong bytes\n# %s\n' "$n" >"$BADFIX/$n"
done
for n in opengrep_manylinux_aarch64 opengrep_manylinux_x86; do
	echo "sig of $n" >"$FIX/$n.sig"
	echo "cert of $n" >"$FIX/$n.cert"
done
echo '{"provenance":true}' >"$FIX/multiple.intoto.jsonl"
echo 'checksum file' >"$FIX/osv-scanner_SHA256SUMS"
# The OSV database fixtures: a valid zip over 1 MiB with its md5 header, plus bad variants.
"$PYTHON" - "$FIX" "$WORK/dbs" <<'EOF'
import base64, hashlib, os, sys, zipfile
fix, dbs = sys.argv[1], sys.argv[2]
os.makedirs(dbs)
def zipped(path, size):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_STORED) as z:
        z.writestr("data.json", b"0" * size)
zipped(fix + "/all.zip", 1200000)
zipped(dbs + "/small.zip", 100)
open(dbs + "/garbage.zip", "wb").write(b"not a zip " * 200000)
md5 = base64.b64encode(hashlib.md5(open(fix + "/all.zip", "rb").read()).digest()).decode()
open(fix + "/all.zip.headers", "w").write(
    f"HTTP/2 200\r\nlast-modified: Fri, 16 Oct 2026 06:00:00 GMT\r\nx-goog-hash: crc32c=AAAAAA==\r\nx-goog-hash: md5={md5}\r\n\r\n")
open(dbs + "/wrong-md5.headers", "w").write("HTTP/2 200\r\nx-goog-hash: md5=AAAAAAAAAAAAAAAAAAAAAA==\r\n\r\n")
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

X="" # extra environment words for the next run_fetch, set through with()
SCRIPT="$TREE/fetch.sh"
SFIX="$FIX"
fresh() { # fresh <name>: new empty cache dir, empty call logs
	OUT="$WORK/cache-$1/nested/tools"
	: >"$WORK/calls"
	: >"$WORK/args"
}
run_fetch() { # run_fetch <args...>; sets RC, output in $WORK/out
	set +e
	env STUB_FIX="$SFIX" STUB_CALLS="$WORK/calls" STUB_ARGS="$WORK/args" SECURITY_TOOLS_DIR="$OUT" $X \
		PATH="$STUB:$PATH" sh "$SCRIPT" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
with() { # with <VAR=value> <args...>: one run with an extra stub variable
	X=$1
	shift
	run_fetch "$@"
	X=""
}
withfix() { # withfix <fixture dir> <args...>
	SFIX=$1
	shift
	run_fetch "$@"
	SFIX="$FIX"
}
calls() { wc -l <"$WORK/calls" | tr -d ' '; }
leftovers() { find "$OUT" -name '.dl.*' | wc -l | tr -d ' '; }
expect_rc() { # expect_rc <rc> <description>
	# An exit 2 must come with the script's own message (a missing script or a shell error also exits 2).
	if [ "$RC" -eq "$1" ] && { [ "$1" -ne 2 ] || grep -q '^security-fetch: ' "$WORK/out"; }; then ok "$2"; else bad "$2 (rc=$RC, want $1)"; fi
}

OGA=opengrep/v9.0.0/opengrep_manylinux_aarch64
OGX=opengrep/v9.0.0/opengrep_manylinux_x86
DB=osv-db/osv-scanner/PyPI/all.zip

# 1. Good download of one platform: files, mode, URLs, flags, log, nothing executed.
fresh good
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "good download of linux_arm64 succeeds"
check "binaries are in the cache with mode 755" sh -c "[ \"\$(stat -c %a '$OUT/$OGA')\" = 755 ] && [ -f '$OUT/osv-scanner/v8.0.0/osv-scanner_linux_arm64' ]"
check "downloaded bytes equal the pinned hash" test "$(sha "$OUT/$OGA")" = "$(sha "$FIX/opengrep_manylinux_aarch64")"
printf '%s\n%s\n' \
	https://github.com/opengrep/opengrep/releases/download/v9.0.0/opengrep_manylinux_aarch64 \
	https://github.com/google/osv-scanner/releases/download/v8.0.0/osv-scanner_linux_arm64 >"$WORK/want-urls"
check "only the two release URLs were requested" cmp -s "$WORK/calls" "$WORK/want-urls"
check "curl runs with -q, -f, https only (redirects too) and TLS 1.2" sh -c "grep -q -- '^-q ' '$WORK/args' && grep -q -- ' -fsSL ' '$WORK/args' && grep -q -- '--proto =https' '$WORK/args' && grep -q -- '--proto-redir =https' '$WORK/args' && grep -q -- '--tlsv1.2' '$WORK/args'"
check "no temp download file is left" test "$(leftovers)" = 0
check "fetch.log has one OK line per asset" sh -c "[ \"\$(grep -c ' OK\$' '$OUT/fetch.log')\" = 2 ] && grep -q '$(sha "$FIX/opengrep_manylinux_aarch64")' '$OUT/fetch.log'"
check "downloaded files are never executed" test ! -e "$MARK"

# 2. A cached file with the right hash is left alone.
: >"$WORK/calls"
run_fetch --platform linux_arm64 --no-db
expect_rc 0 "second run succeeds"
check "second run makes no download" test "$(calls)" = 0
check "second run logs CACHED" grep -q ' CACHED$' "$OUT/fetch.log"

# 3. Wrong bytes: exit 2, both hashes named, no file, no temp file.
fresh wrong
withfix "$BADFIX" --platform linux_x64 --no-db
expect_rc 2 "wrong bytes exit 2"
check "message names expected and actual hash" sh -c "grep -q '$(sha "$FIX/opengrep_manylinux_x86")' '$WORK/out' && grep -q '$(sha "$BADFIX/opengrep_manylinux_x86")' '$WORK/out'"
check "no file and no temp file after a mismatch" sh -c "[ ! -e '$OUT/$OGX' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" = 0 ]"
check "the failure is logged" grep -q ' FAIL$' "$OUT/fetch.log"

# 4. A cached file with a wrong hash is replaced; a failing re-download leaves nothing under the final name.
fresh stale
mkdir -p "$OUT/opengrep/v9.0.0"
echo tampered >"$OUT/$OGX"
run_fetch --platform linux_x64 --no-db
expect_rc 0 "tampered cache file is re-downloaded"
check "re-downloaded file has the pinned hash" test "$(sha "$OUT/$OGX")" = "$(sha "$FIX/opengrep_manylinux_x86")"
fresh stale2
mkdir -p "$OUT/opengrep/v9.0.0"
echo tampered >"$OUT/$OGX"
withfix "$BADFIX" --platform linux_x64 --no-db
expect_rc 2 "tampered cache file and a bad re-download exit 2"
check "the tampered file is deleted" test ! -e "$OUT/$OGX"
fresh link
mkdir -p "$OUT/opengrep/v9.0.0"
cp "$FIX/opengrep_manylinux_x86" "$WORK/elsewhere"
ln -s "$WORK/elsewhere" "$OUT/$OGX"
run_fetch --platform linux_x64 --no-db
expect_rc 2 "a symlink in the cache is refused"
check "the symlink target is left alone" test -f "$WORK/elsewhere"
fresh viaLink
mkdir -p "$WORK/realdir"
ln -s "$WORK/realdir" "$WORK/linkdir"
OUT="$WORK/linkdir"
run_fetch --platform linux_x64 --no-db
expect_rc 0 "a tools dir that is itself a symlink works (shared worktree cache)"
check "files land in the linked dir" test -f "$WORK/realdir/$OGX"

# 5. Partial download and missing remote file.
fresh partial
with STUB_PARTIAL=1 --platform linux_x64 --no-db
expect_rc 2 "partial download exits 2"
check "partial download leaves no file" sh -c "[ ! -e '$OUT/$OGX' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" = 0 ]"
fresh gone
with STUB_FAIL=opengrep_manylinux_x86 --platform linux_x64 --no-db
expect_rc 2 "a failing curl exits 2"

# 6. Platforms and options.
fresh all
run_fetch --platform all --no-db
expect_rc 0 "--platform all succeeds"
check "--platform all fetches the four binaries" test "$(calls)" = 4
check "--no-db skips the database" test ! -e "$OUT/osv-db"
fresh native
with STUB_CPU=x86_64 --no-db
expect_rc 0 "the default platform comes from uname (x86_64)"
check "default x86_64 fetches the two x86 assets only" sh -c "[ \"\$(wc -l <'$WORK/calls')\" -eq 2 ] && [ \"\$(grep -c 'manylinux_x86\\|linux_amd64' '$WORK/calls')\" = 2 ]"
for p in darwin_arm64 linux-riscv64 linux-aarch64 linux-x86_64 "" all-x; do
	fresh unk
	run_fetch --platform "$p" --no-db
	expect_rc 2 "unknown platform '$p' exits 2"
done
run_fetch --platform
expect_rc 2 "--platform without a value exits 2"
run_fetch --bogus
expect_rc 2 "an unknown option exits 2"
check "bad arguments download nothing" test "$(calls)" = 0
with STUB_OS=Darwin --no-db
expect_rc 2 "an unsupported OS exits 2"
with STUB_CPU=riscv64 --no-db
expect_rc 2 "an unsupported CPU exits 2"

# 7. curl missing, tools dir not creatable.
NOCURL="$WORK/nocurl"
mkdir -p "$NOCURL"
for t in awk sed grep cut tr wc mv rm mkdir chmod date dirname basename mktemp cat head tail od base64 unzip sha256sum md5sum uname stat cp; do
	ln -s "$(command -v "$t")" "$NOCURL/$t"
done
fresh nocurl
set +e
SECURITY_TOOLS_DIR="$OUT" PATH="$NOCURL" /bin/sh "$TREE/fetch.sh" --no-db >"$WORK/out" 2>&1
RC=$?
set -e
expect_rc 2 "curl missing exits 2"
check "curl missing is named in the message" grep -q curl "$WORK/out"
echo file >"$WORK/afile"
OUT="$WORK/afile/sub"
run_fetch --no-db
expect_rc 2 "an uncreatable tools dir exits 2"

# 8. The OSV database: manifest, checks, previous DB untouched on failure.
fresh db
run_fetch --platform linux_x64
expect_rc 0 "database download succeeds"
check "database is stored" test "$(sha "$OUT/$DB")" = "$(sha "$FIX/all.zip")"
check "manifest records sha256, bytes, date, source and last_modified" sh -c "
	m='$OUT/osv-db/manifest.txt'
	grep -qx 'sha256=$(sha "$FIX/all.zip")' \"\$m\" && grep -qx 'bytes=$(wc -c <"$FIX/all.zip" | tr -d ' ')' \"\$m\" &&
	grep -q '^fetched_utc=20[0-9-]*T[0-9:]*Z\$' \"\$m\" &&
	grep -qx 'source=https://osv-vulnerabilities.storage.googleapis.com/PyPI/all.zip' \"\$m\" &&
	grep -qx 'last_modified=Fri, 16 Oct 2026 06:00:00 GMT' \"\$m\""
check "database log line is written" grep -q ' all.zip ' "$OUT/fetch.log"
for variant in garbage.zip small.zip; do
	fresh dbbad
	run_fetch --platform linux_x64
	prev=$(sha "$OUT/$DB")
	prevm=$(sha "$OUT/osv-db/manifest.txt")
	cp "$WORK/dbs/$variant" "$DBFIX/all.zip"
	withfix "$DBFIX" --platform linux_x64
	expect_rc 2 "database $variant exits 2"
	check "database $variant leaves the previous DB and manifest" sh -c "[ \"\$(sha256sum '$OUT/$DB' | cut -d' ' -f1)\" = '$prev' ] && [ \"\$(sha256sum '$OUT/osv-db/manifest.txt' | cut -d' ' -f1)\" = '$prevm' ] && [ \"\$(find '$OUT' -name '.dl.*' | wc -l)\" = 0 ]"
done
fresh dbmd5
run_fetch --platform linux_x64
prev=$(sha "$OUT/$DB")
cp "$FIX/all.zip" "$DBFIX/all.zip"
cp "$WORK/dbs/wrong-md5.headers" "$DBFIX/all.zip.headers"
withfix "$DBFIX" --platform linux_x64
expect_rc 2 "database md5 mismatch exits 2"
check "md5 mismatch leaves the previous DB" test "$(sha "$OUT/$DB")" = "$prev"
rm -f "$DBFIX/all.zip.headers"
fresh dbnohdr
withfix "$DBFIX" --platform linux_x64
expect_rc 0 "a database without x-goog-hash headers is accepted"
check "missing last-modified is recorded as unknown" grep -qx 'last_modified=unknown' "$OUT/osv-db/manifest.txt"

# 9. Evidence files: kept, hashes logged, not pinned.
fresh evid
run_fetch --platform all --no-db --with-evidence
expect_rc 0 "--with-evidence succeeds"
check "evidence files are stored" sh -c "cd '$OUT/evidence' && [ -f opengrep/v9.0.0/opengrep_manylinux_aarch64.sig ] && [ -f opengrep/v9.0.0/opengrep_manylinux_x86.cert ] && [ -f osv-scanner/v8.0.0/multiple.intoto.jsonl ] && [ -f osv-scanner/v8.0.0/osv-scanner_SHA256SUMS ]"
check "evidence hashes are logged" grep -q "$(sha "$FIX/multiple.intoto.jsonl")" "$OUT/fetch.log"
check "evidence is downloaded once per file" test "$(calls)" = 10
fresh evid2
with STUB_FAIL=multiple.intoto.jsonl --platform linux_x64 --no-db --with-evidence
expect_rc 2 "a missing evidence file exits 2"
fresh noevid
run_fetch --platform all --no-db
check "no evidence without --with-evidence" test ! -e "$OUT/evidence"

# 10. pins.txt problems exit 2 before any download.
bad_pins() { # bad_pins <description> <sed script>
	sed "$2" "$WORK/pins.good" >"$TREE/pins.txt"
	fresh pins
	run_fetch --platform all --no-db
	expect_rc 2 "pins.txt: $1 exits 2"
	check "pins.txt: $1 downloads nothing" test "$(calls)" = 0
}
bad_pins "duplicate key" '$p'
bad_pins "63-char digest" 's/^\(opengrep v9.0.0 linux_x64 .* [0-9a-f]\{63\}\).$/\1/'
bad_pins "uppercase digest" 's/^\(osv-scanner v8.0.0 linux_arm64 [^ ]* \)\(.*\)$/\1\U\2/'
bad_pins "unknown tool" 's/^opengrep /trivy /'
bad_pins "missing platform" '/linux_x64 opengrep/d'
bad_pins "missing tool" '/^osv-scanner/d'
bad_pins "extra column" 's/^opengrep v9.0.0 linux_x64 /opengrep v9.0.0 linux_x64 extra /'
bad_pins "trailing column" 's/^\(osv-scanner v8.0.0 linux_x64 .*\)$/\1 junk/'
bad_pins "path in the asset name" 's/ opengrep_manylinux_x86 / ..\/x /'
bad_pins "unknown platform key" 's/ linux_x64 / macos_x64 /'
bad_pins "path in the version" 's/ v8.0.0 / v8.0.0\/..\/x /'
bad_pins "Windows line ending" 's/$/\r/'
cp "$WORK/pins.good" "$TREE/pins.txt"

# 11. The committed pins.txt.
REAL="$ROOT/tools/security/pins.txt"
pin_is() { awk -v t="$1" -v p="$2" -v a="$3" -v h="$4" '$1 == t && $3 == p && $4 == a && $5 == h { n++ } END { exit n != 1 }' "$REAL"; }
check "opengrep arm64 pin equals the reviewed digest" pin_is opengrep linux_arm64 opengrep_manylinux_aarch64 2b713a29a00237f85408b83002fc111db5b94c7fa8d263f0a93184a960655d9d
check "opengrep x64 pin equals the reviewed digest" pin_is opengrep linux_x64 opengrep_manylinux_x86 dbbe3c2058dbe600c449a8ba22ea79a1643a6660658400090d0323a8d0d31147
check "osv-scanner arm64 pin equals the reviewed digest" pin_is osv-scanner linux_arm64 osv-scanner_linux_arm64 4061ef4c021ed3c47f203b818f337e351336cc5cd67c0274fc36bd1dfc728dd7
check "osv-scanner x64 pin equals the reviewed digest" pin_is osv-scanner linux_x64 osv-scanner_linux_amd64 160c6253e2922e9e0a6a9771c5c4c40a4b3c6090b34a3cdd5e80c96cc2e4218b
check "pins.txt has exactly four data lines" test "$(grep -vc '^#' "$REAL")" = 4
mkdir -p "$WORK/real/tools/security"
cp "$ROOT/tools/security/fetch.sh" "$ROOT/tools/security/pins.txt" "$WORK/real/tools/security/"
fresh real
SCRIPT="$WORK/real/tools/security/fetch.sh"
run_fetch --platform all --no-db
SCRIPT="$TREE/fetch.sh"
expect_rc 2 "the committed pins parse and reject fixture bytes"
check "the rejection is a checksum mismatch, not a pins error" grep -q 'checksum mismatch' "$WORK/out"

# 12. Wiring and public-tree rules.
cat >"$WORK/show.mk" <<EOF
include $ROOT/Makefile
show:
	@echo \$(TEST_TARGETS)
EOF
tt=$(cd "$ROOT" && env -u MAKEFLAGS -u MFLAGS -u MAKELEVEL make -s -f "$WORK/show.mk" show) || tt=""
check "test-security-fetch is in TEST_TARGETS" sh -c "echo ' $tt ' | grep -q ' test-security-fetch '"
check "security-fetch is not in TEST_TARGETS" sh -c "! echo ' $tt ' | grep -q ' security-fetch '"
(cd "$ROOT" && env -u MAKEFLAGS -u MFLAGS -u MAKELEVEL make -n test >"$WORK/plan" 2>/dev/null) || : >"$WORK/plan"
check "make -n test lists the recipes of make test" grep -q 'tools/tests/test_security_fetch.sh' "$WORK/plan"
check "make test never runs the fetch script" sh -c "! grep -q 'tools/security/fetch.sh' '$WORK/plan'"
no_match() { # no_match <regex> <files...>: every file exists and none matches (a missing file must not pass)
	re=$1
	shift
	for f in "$@"; do [ -f "$f" ] || return 1; done
	! grep -nEi -e "$re" "$@"
}
check "README and make fragment name no URL" no_match '://' "$ROOT/tools/security/README.md" "$ROOT/mk/security.mk"
check "pins.txt data lines name no URL" sh -c "[ -f '$REAL' ] && ! grep -v '^#' '$REAL' | grep -q '://'"
check "fetch.sh holds the download URLs" grep -q 'https://github.com/opengrep/opengrep/releases/download' "$ROOT/tools/security/fetch.sh"
# Banned strings are built at run time so that this file does not contain them.
PRIVATE=$(printf '%s|%s|%s|%s' '\.te''am/' 'adr[-/ ]''[0-9]{3}' 'even''-hermes' '_ev''en_')
check "new files name no private path, ADR or internal slug" no_match "$PRIVATE" \
	"$ROOT/tools/security/pins.txt" "$ROOT/tools/security/fetch.sh" "$ROOT/tools/security/README.md" \
	"$ROOT/mk/security.mk" "$ROOT/tools/tests/test_security_fetch.sh"

echo "test_security_fetch: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
