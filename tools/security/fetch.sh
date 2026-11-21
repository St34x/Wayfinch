#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Fetch the pinned security scanners and the OSV advisory database into a local cache. This is the ONLY step of
# the security tooling that uses the network; the scanners and `make test` never run it. A fresh clone runs it once.
#
# Usage: sh tools/security/fetch.sh [--platform linux_arm64|linux_x64|all] [--no-db] [--with-evidence]
#   --platform       pinned assets to fetch: linux_arm64 (aarch64), linux_x64 (x86_64) or all (default: this
#                    machine, from uname; macOS and other CPUs exit 2)
#   --no-db          do not refresh the OSV database
#   --with-evidence  also keep each release's signature, certificate, provenance and checksum files under
#                    evidence/ (their hashes are logged; nothing verifies them)
# Env: SECURITY_TOOLS_DIR  cache dir (default: <repo top>/.local/tools, gitignored)
# Cache: <dir>/<tool>/<version>/<asset>  <dir>/osv-db/osv-scanner/PyPI/all.zip  <dir>/osv-db/manifest.txt
#        <dir>/evidence/<tool>/<version>/<file>  <dir>/fetch.log (utc, name, sha256, bytes, OK|CACHED|FAIL)
# Pins: pins.txt next to this script. Every download goes to a fresh temp file (mktemp: .dl.<pid>.XXXXXX) next to its
# final name, its SHA-256 is compared with the pin, and only then does it become executable and move into place. A
# mismatch deletes the download and exits 2 naming both hashes. A cached file with the right hash is left alone (a
# binary without the execute bit gets 0755; evidence keeps its mode); one with a wrong hash is deleted and fetched
# again. Downloaded files are never executed here.
# A final name (or fetch.log) that is a symlink or not a regular file is refused. The temp file of a killed run stays
# (every run has its own name, so it is harmless); delete it by hand. The cache dir must be writable ONLY by the user
# who runs this script: a writer can swap the temp file for a symlink between mktemp and curl, or after the hash, and
# make a run write or chmod a file elsewhere through it (the check before chmod narrows that window, it does not
# close it). Between the hash check and the move the writer can also swap the temp file or the final name, so the
# consumer must hash the binary again when it uses it.
# Size caps: binary 256 MiB, database 512 MiB, evidence file 16 MiB, for curl --max-filesize (the real cap) and, as a
# backstop for a stream whose size curl is not told, a file-size limit (ulimit -f): it counts 512-byte blocks, but
# 1024-byte blocks under bash outside POSIX mode, where it is up to twice the cap. --max-time 1800 bounds the time.
# The OSV database is a moving file and cannot be pinned: it must open as a zip, exceed 1 MiB and match the md5 of
# the x-goog-hash header when the server sends one; manifest.txt records its sha256, size, date, source and whether
# the md5 was checked.
# Needs: curl, awk, sha256sum or shasum, mktemp, and unzip, md5sum, base64, od for the database.
# Exit: 0 ok, 2 any error; 130 / 143 after SIGINT / SIGTERM.
set -eu

HERE=$(cd "$(dirname "$0")" && pwd) || {
	echo "security-fetch: cannot locate the script directory" >&2
	exit 2
}
PINS="$HERE/pins.txt"
DIR=${SECURITY_TOOLS_DIR:-$(cd "$HERE/../.." && pwd)/.local/tools}
OPENGREP_URL=https://github.com/opengrep/opengrep/releases/download
OSV_URL=https://github.com/google/osv-scanner/releases/download
DB_URL=https://osv-vulnerabilities.storage.googleapis.com/PyPI/all.zip
DB_MIN_BYTES=1048576
BIN_MAX=$((256 * 1048576))
DB_MAX=$((512 * 1048576))
EVIDENCE_MAX=16777216

die() {
	printf 'security-fetch: %s\n' "$*" >&2
	exit 2
}

plain() { [ -f "$1" ] && [ ! -L "$1" ]; } # a regular file that is not a symlink

check_dest() { # check_dest <path>: absent, or a regular file; anything else is refused and never written through
	{ [ ! -e "$1" ] && [ ! -L "$1" ]; } || plain "$1" || die "$1 is not a regular file - remove it"
}

sha256_of() { # sha256_of <regular file>: read from stdin, so a name with a backslash gets no prefix
	plain "$1" || die "$1 is not a regular file"
	if command -v sha256sum >/dev/null 2>&1; then
		h=$(sha256sum <"$1" | cut -d' ' -f1) # no pipefail: a failing tool leaves h empty, checked below
	elif command -v shasum >/dev/null 2>&1; then
		h=$(shasum -a 256 <"$1" | cut -d' ' -f1)
	else
		die "need sha256sum or shasum"
	fi
	[ ${#h} -eq 64 ] || die "cannot hash $1"
	printf '%s\n' "$h"
}

bytes_of() { wc -c <"$1" | tr -d ' '; }
now_utc() { date -u +%Y-%m-%dT%H:%M:%SZ; }

host_platform() {
	[ "$(uname -s)" = Linux ] || die "unsupported OS $(uname -s) (Linux only)"
	case "$(uname -m)" in
	x86_64 | amd64) echo linux_x64 ;;
	aarch64 | arm64) echo linux_arm64 ;;
	*) die "unsupported CPU $(uname -m)" ;;
	esac
}

release_url() { # release_url <tool> <version> <file>
	case "$1" in
	opengrep) echo "$OPENGREP_URL/$2/$3" ;;
	osv-scanner) echo "$OSV_URL/$2/$3" ;;
	*) die "no download URL for tool $1" ;;
	esac
}

evidence_names() { # evidence_names <tool> <asset>
	case "$1" in
	opengrep) printf '%s.sig\n%s.cert\n' "$2" "$2" ;;
	osv-scanner) printf 'multiple.intoto.jsonl\nosv-scanner_SHA256SUMS\n' ;;
	esac
}

download() { # download <url> <dest> <max bytes> [<file for the response headers>]
	(
		ulimit -f $(($3 / 512 + 1)) 2>/dev/null || : # backstop; raises a caller's soft limit, a stricter hard limit stays
		exec curl -q -fsSL --proto '=https' --proto-redir '=https' --tlsv1.2 --connect-timeout 30 --max-time 1800 \
			--max-filesize "$3" ${4:+-D "$4"} -o "$2" "$1"
	)
}

log_asset() { # log_asset <name> <sha256> <bytes> <OK|CACHED|FAIL>
	printf '%s %s %s %s %s\n' "$(now_utc)" "$1" "$2" "$3" "$4" >>"$DIR/fetch.log" || die "cannot write $DIR/fetch.log"
	printf 'security-fetch: %s %s %s\n' "$4" "$1" "$2" >&2
}

fail_asset() { # fail_asset <name> <sha256 or -> <message>: log, drop the download, exit 2
	log_asset "$1" "$2" 0 FAIL
	[ -z "$DL" ] || rm -f "$DL" || :
	die "$3"
}

newtemp() { # newtemp <dir>: create <dir> and a fresh private temp file in it (DL)
	mkdir -p "$1" || die "cannot create $1"
	DL=$(mktemp "$1/.dl.$$.XXXXXX") || die "cannot create a temp file in $1"
}

fetch_file() { # fetch_file <url> <dest> <max bytes> [<headers file>]: download into a new temp file (DL) by <dest>
	check_dest "$2"
	newtemp "${2%/*}"
	download "$1" "$DL" "$3" "${4:-}" || fail_asset "${2##*/}" - "download failed: $1"
}

keep() { # keep <dest> <mode>: the hashed temp file (a regular file, see sha256_of) gets its mode and replaces <dest>
	plain "$DL" || die "the download of ${1##*/} is no longer a regular file"
	chmod "$2" "$DL" || die "cannot chmod the download of ${1##*/}"
	mv -f "$DL" "$1" || die "cannot move the download into ${1%/*}"
	DL=""
}

load_pins() { # validate pins.txt as a whole, write the data lines to "$TMP/pins"
	[ -f "$PINS" ] || die "missing $PINS"
	awk '
	function fail(msg) { printf "security-fetch: pins.txt line %d: %s\n", NR, msg > "/dev/stderr"; bad = 1; exit 2 }
	/^[ \t]*(#.*)?$/ { next }
	NF != 5 { fail("expected 5 columns: tool version platform asset sha256") }
	$1 != "opengrep" && $1 != "osv-scanner" { fail("unknown tool " $1) }
	$2 !~ /^v[0-9]+\.[0-9]+\.[0-9]+$/ { fail("bad version " $2) }
	$3 != "linux_arm64" && $3 != "linux_x64" { fail("unknown platform " $3) }
	$4 !~ /^[A-Za-z0-9][A-Za-z0-9._-]*$/ { fail("bad asset name " $4) }
	length($5) != 64 || $5 ~ /[^0-9a-f]/ { fail("sha256 must be 64 lowercase hex digits") }
	($1 SUBSEP $3) in seen { fail("duplicate pin for " $1 " " $3) }
	($1 in ver) && ver[$1] != $2 { fail($1 " is pinned at two versions") }
	{ seen[$1 SUBSEP $3] = 1; ver[$1] = $2; print }
	END {
		if (bad) exit 2
		n = split("opengrep osv-scanner", tools, " ")
		for (i = 1; i <= n; i++)
			if (!((tools[i] SUBSEP "linux_arm64") in seen) || !((tools[i] SUBSEP "linux_x64") in seen)) {
				printf "security-fetch: pins.txt: %s needs a linux_arm64 and a linux_x64 pin\n", tools[i] > "/dev/stderr"
				exit 2
			}
	}' "$PINS" >"$TMP/pins" || die "invalid $PINS"
}

fetch_binary() { # fetch_binary <tool> <version> <asset> <expected sha256>
	dest="$DIR/$1/$2/$3"
	if [ -f "$dest" ]; then
		got=$(sha256_of "$dest") || die "cannot hash $dest"
		if [ "$got" = "$4" ]; then
			[ -x "$dest" ] || { plain "$dest" && chmod 0755 "$dest"; } || die "cannot make $dest executable"
			log_asset "$3" "$got" "$(bytes_of "$dest")" CACHED
			return 0
		fi
		echo "security-fetch: cached $3 has the wrong hash ($got), deleting it" >&2
		rm -f "$dest" || die "cannot delete $dest"
	fi
	url=$(release_url "$1" "$2" "$3")
	fetch_file "$url" "$dest" "$BIN_MAX"
	got=$(sha256_of "$DL") || die "cannot hash the download of $3"
	[ "$got" = "$4" ] || fail_asset "$3" "$got" "checksum mismatch for $3: got $got, want $4 (download deleted)"
	keep "$dest" 0755
	log_asset "$3" "$got" "$(bytes_of "$dest")" OK
}

fetch_evidence() { # fetch_evidence <tool> <version> <file>: kept as evidence, never verified
	dest="$DIR/evidence/$1/$2/$3"
	if [ -f "$dest" ]; then
		got=$(sha256_of "$dest") || die "cannot hash $dest"
		log_asset "$3" "$got" "$(bytes_of "$dest")" CACHED
		return 0
	fi
	url=$(release_url "$1" "$2" "$3")
	fetch_file "$url" "$dest" "$EVIDENCE_MAX"
	got=$(sha256_of "$DL") || die "cannot hash the download of $3"
	keep "$dest" 0644
	log_asset "$3" "$got" "$(bytes_of "$dest")" OK
}

md5_matches() { # md5_matches <file> <response headers>: true when no md5 header was sent or it equals the file's
	MD5=no
	b64=$(tr -d '\r' <"$2" | grep -i '^x-goog-hash:' | sed -n 's/.*[Mm][Dd]5=\([^, ]*\).*/\1/p' | tail -n 1) || b64=""
	[ -n "$b64" ] || return 0
	want=$(printf '%s' "$b64" | base64 -d 2>/dev/null | od -An -tx1 | tr -d ' \n') || want=""
	md5_got=$(md5sum <"$1" | cut -d' ' -f1) || md5_got=""
	[ -n "$want" ] && [ "$want" = "$md5_got" ] && MD5=yes
}

write_manifest() { # write_manifest <sha256> <bytes> <response headers>
	lm=$(tr -d '\r' <"$3" | grep -i '^last-modified:' | tail -n 1 | cut -d: -f2- | sed 's/^ *//; s/ *$//') || lm=""
	newtemp "$DIR/osv-db"
	printf 'sha256=%s\nbytes=%s\nfetched_utc=%s\nsource=%s\nlast_modified=%s\nmd5_checked=%s\n' \
		"$1" "$2" "$(now_utc)" "$DB_URL" "${lm:-unknown}" "$MD5" >"$DL" || die "cannot write the manifest"
	keep "$DIR/osv-db/manifest.txt" 0644
}

fetch_db() { # refresh the OSV database; the previous one stays until the new one passed every check
	command -v unzip >/dev/null 2>&1 || die "need unzip to check the OSV database"
	dbdir="$DIR/osv-db/osv-scanner/PyPI"
	check_dest "$DIR/osv-db/manifest.txt"
	hdr="$TMP/db.headers"
	fetch_file "$DB_URL" "$dbdir/all.zip" "$DB_MAX" "$hdr"
	size=$(bytes_of "$DL") || die "cannot size the OSV database"
	[ "$size" -gt "$DB_MIN_BYTES" ] || fail_asset all.zip - "OSV database too small ($size bytes, need over $DB_MIN_BYTES)"
	unzip -tqq "$DL" >/dev/null 2>&1 || fail_asset all.zip - "OSV database is not a valid zip file"
	md5_matches "$DL" "$hdr" || fail_asset all.zip - "OSV database md5 differs from the x-goog-hash header"
	got=$(sha256_of "$DL") || die "cannot hash the OSV database"
	keep "$dbdir/all.zip" 0644
	# A kill between this move and the manifest leaves the new zip with the old manifest: the hash then differs from
	# manifest.txt and a runner that compares them stops and asks for a new fetch.
	write_manifest "$got" "$size" "$hdr"
	log_asset all.zip "$got" "$size" OK
}

PLATFORM=""
DO_DB=1
EVIDENCE=0
while [ $# -gt 0 ]; do
	case "$1" in
	--platform)
		[ $# -ge 2 ] || die "--platform needs a value"
		case "$2" in
		linux_arm64 | linux_x64 | all) PLATFORM=$2 ;;
		*) die "unknown platform '$2' (linux_arm64, linux_x64 or all)" ;;
		esac
		shift 2
		;;
	--no-db)
		DO_DB=0
		shift
		;;
	--with-evidence)
		EVIDENCE=1
		shift
		;;
	-h | --help)
		sed -n '4,/^# Exit:/p' "$0"
		exit 0
		;;
	*) die "unknown argument $1" ;;
	esac
done
[ -n "$PLATFORM" ] || PLATFORM=$(host_platform)

command -v curl >/dev/null 2>&1 || die "need curl to download the pinned tools"
DL=""
TMP=$(mktemp -d) || die "mktemp failed"
trap 'rm -rf "$TMP" || :; [ -z "$DL" ] || rm -f "$DL" || :' EXIT # cleanup must not change the exit code
trap 'exit 130' INT
trap 'exit 143' TERM

load_pins
mkdir -p "$DIR" || die "cannot create $DIR"
check_dest "$DIR/fetch.log"

while read -r tool ver plat asset sha; do
	[ "$PLATFORM" = all ] || [ "$plat" = "$PLATFORM" ] || continue
	fetch_binary "$tool" "$ver" "$asset" "$sha"
done <"$TMP/pins"
if [ "$DO_DB" -eq 1 ]; then fetch_db; fi
if [ "$EVIDENCE" -eq 1 ]; then
	while read -r tool ver plat asset sha; do
		[ "$PLATFORM" = all ] || [ "$plat" = "$PLATFORM" ] || continue
		for f in $(evidence_names "$tool" "$asset"); do fetch_evidence "$tool" "$ver" "$f"; done
	done <"$TMP/pins"
fi
echo "security-fetch: done ($PLATFORM) into $DIR" >&2
