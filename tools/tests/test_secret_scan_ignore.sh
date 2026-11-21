#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# Unit tests of tools/secret-scan-ignore.awk, the ignore-file checker of tools/secret-scan.sh, called directly with a
# fixed -v today. Each case writes its own files in a temp dir; the fingerprints are built at run time and name no
# real commit. Every refusal checks exit 2, the FILE:LINE in the message and that no fingerprint text is printed.
#
# Usage: sh tools/tests/test_secret_scan_ignore.sh   (from the repo root; needs no gitleaks)
set -eu

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
AWKF="$ROOT/tools/secret-scan-ignore.awk"
COMMON="$ROOT/tools/security/common.py"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); echo "ok   - $1"; }
bad() {
	FAIL=$((FAIL + 1))
	echo "FAIL - $1 (rc=${RC:-?})"
	for s in out err; do [ -f "$WORK/$s" ] && sed "s/^/       $s| /" "$WORK/$s"; done
	return 0
}

TODAY=2026-10-30
HEX=$(printf '%s%s' 0123456789abcdef0123 456789abcdef01234567)
FP="$HEX:src/a.txt:generic-api-key:12"
REASON="a fake value in a test fixture, not a credential"

chk() { # chk <file...>: run the checker in $WORK; RC, stdout in out, stderr in err
	set +e
	(cd "$WORK" && LC_ALL=C awk -v today="$TODAY" -f "$AWKF" "$@") >"$WORK/out" 2>"$WORK/err"
	RC=$?
	set -e
}
entry() { # entry <expires> [reason] [fingerprint]: one entry, two lines
	printf '# ignore: expires=%s reason=%s\n%s\n' "$1" "${2:-$REASON}" "${3:-$FP}"
}
leaks_fp() { grep -qF "$HEX" "$WORK/err" || grep -qF ':generic-api-key:' "$WORK/err"; }
accepts() { # accepts <name>: rc 0, nothing on stderr
	if [ "$RC" -eq 0 ] && [ ! -s "$WORK/err" ]; then ok "$1"; else bad "$1"; fi
}
rejects() { # rejects <name> <file:line> <words>: rc 2, the message names file:line and the problem, no fingerprint
	if [ "$RC" -eq 2 ] && grep -q "^secret-scan: $2: .*$3.* - ignore file problem, not a leak; scan not trusted\$" \
		"$WORK/err" && ! leaks_fp; then ok "$1"; else bad "$1"; fi
}
rep() { printf '%s\n' "$1" | cut -c "1-$2"; } # rep <char-run> <n>: the first n characters
XS=$(printf '%0500d' 0 | tr 0 x)

# U1. A valid entry passes and is printed as FILE<TAB>LINE<TAB>FINGERPRINT.
entry 2027-06-01 >"$WORK/ign"
chk ign
[ "$RC" -eq 0 ] && [ "$(cat "$WORK/out")" = "$(printf 'ign\t2\t%s' "$FP")" ] && [ ! -s "$WORK/err" ] &&
	ok "U1 valid entry passes" || bad "U1 valid entry passes"
{ printf '# Free prose above.\n\n# owner given:\n'; printf '# ignore: expires=2027-06-01 owner=lead.dev_1 reason=%s\n%s\n' "$REASON" "$FP"; } >"$WORK/ign"
chk ign
[ "$RC" -eq 0 ] && grep -q "^ign	5	" "$WORK/out" && ok "U1 entry with owner and free comments passes" || bad "U1 with owner"

# U2-U5. Expiry boundaries (today 2026-10-30).
entry 2026-10-30 >"$WORK/ign" && chk ign && rejects "U2 expires today is expired" ign:1 expired
entry 2001-01-01 >"$WORK/ign" && chk ign && rejects "U2 expires in the past is expired" ign:1 expired
entry 2026-10-31 >"$WORK/ign" && chk ign
[ "$RC" -eq 0 ] && grep -q '^secret-scan: ign:1: warning: entry expires in 1 day' "$WORK/err" && ! leaks_fp &&
	ok "U3 today + 1 passes and warns" || bad "U3 today + 1 passes and warns"
entry 2026-11-13 >"$WORK/ign" && chk ign
[ "$RC" -eq 0 ] && grep -q 'ign:1: warning: entry expires in 14 day' "$WORK/err" && ok "U4 today + 14 warns" ||
	bad "U4 today + 14 warns"
entry 2026-11-14 >"$WORK/ign" && chk ign && accepts "U4 today + 15 passes without a warning"
entry 2027-10-30 >"$WORK/ign" && chk ign && accepts "U5 today + 365 passes"
entry 2027-10-31 >"$WORK/ign" && chk ign && rejects "U5 today + 366 is too far" ign:1 "too far"
entry 2999-01-01 >"$WORK/ign" && chk ign && rejects "U5 2999 is too far" ign:1 "too far"

# U6. Calendar dates.
entry 2028-02-29 >"$WORK/ign"
TODAY=2027-06-01
chk ign && accepts "U6 2028-02-29 is a date"
TODAY=2026-10-30
entry 2027-02-29 >"$WORK/ign" && chk ign && rejects "U6 2027-02-29 is rejected" ign:1 "bad date"
entry 2027-13-01 >"$WORK/ign" && chk ign && rejects "U6 month 13 is rejected" ign:1 "bad date"
entry 27-1-1 >"$WORK/ign" && chk ign && rejects "U6 short date form is rejected" ign:1 ""
TODAY=2026-13-40
entry 2027-06-01 >"$WORK/ign" && chk ign
[ "$RC" -eq 2 ] && grep -q 'today is not a date' "$WORK/err" && ok "U6 a bad today fails closed" || bad "U6 bad today"
TODAY=

entry 2027-06-01 >"$WORK/ign" && chk ign
[ "$RC" -eq 2 ] && ok "U6 an empty today fails closed" || bad "U6 empty today"
TODAY=2026-10-30

# U7. Reason length after trimming: 19 / 20 / 400 / 401, padded with spaces and tabs.
entry 2027-06-01 "$(rep "$XS" 19)" >"$WORK/ign" && chk ign && rejects "U7 reason of 19 characters" ign:1 reason
entry 2027-06-01 "  $(rep "$XS" 19)	 " >"$WORK/ign" && chk ign && rejects "U7 19 characters plus padding" ign:1 reason
entry 2027-06-01 "  $(rep "$XS" 20)	 " >"$WORK/ign" && chk ign && accepts "U7 reason of 20 characters (trimmed)"
entry 2027-06-01 "$(rep "$XS" 400)" >"$WORK/ign" && chk ign && accepts "U7 reason of 400 characters"
entry 2027-06-01 "$(rep "$XS" 401)" >"$WORK/ign" && chk ign && rejects "U7 reason of 401 characters" ign:1 reason
entry 2027-06-01 "$(printf 'a fake value \001 not a credential')" >"$WORK/ign" && chk ign &&
	rejects "U7 a control character in the reason" ign:1 reason
entry 2027-06-01 "$(printf 'a fake value \303\251 not a credential')" >"$WORK/ign" && chk ign &&
	rejects "U7 a non-ASCII byte (UTF-8 e-acute) in the reason" ign:1 reason

# U8. Meta line grammar: key order, unknown key, missing keys, owner shape.
printf '# ignore: reason=%s expires=2027-06-01\n%s\n' "$REASON" "$FP" >"$WORK/ign" && chk ign &&
	rejects "U8 key order swapped" ign:1 "not in the form"
printf '# ignore: expires=2027-06-01 team=x reason=%s\n%s\n' "$REASON" "$FP" >"$WORK/ign" && chk ign &&
	rejects "U8 unknown key" ign:1 "not in the form"
printf '# ignore: expires=2027-06-01\n%s\n' "$FP" >"$WORK/ign" && chk ign && rejects "U8 missing reason" ign:1 "not in the form"
printf '# ignore: reason=%s\n%s\n' "$REASON" "$FP" >"$WORK/ign" && chk ign && rejects "U8 missing expires" ign:1 "not in the form"
printf '# IGNORE:  expires=2027-06-01 reason=%s\n%s\n' "$REASON" "$FP" >"$WORK/ign" && chk ign &&
	rejects "U8 a near-miss spelling is a meta line, not a comment" ign:1 "not in the form"
printf '# ignore: expires=2027-06-01 owner=%s reason=%s\n%s\n' "$(rep "$XS" 33)" "$REASON" "$FP" >"$WORK/ign" &&
	chk ign && rejects "U8 owner of 33 characters" ign:1 "not in the form"
printf '# ignore: expires=2027-06-01 owner=a/b reason=%s\n%s\n' "$REASON" "$FP" >"$WORK/ign" && chk ign &&
	rejects "U8 owner with a bad character" ign:1 "not in the form"

# U9. Pairing: fingerprint without a meta line, meta line not directly above, meta line at the end.
printf '%s\n' "$FP" >"$WORK/ign" && chk ign && rejects "U9 fingerprint without a meta line" ign:1 "without reason and expiry"
{ printf '# ignore: expires=2027-06-01 reason=%s\n\n%s\n' "$REASON" "$FP"; } >"$WORK/ign" && chk ign
rejects "U9 meta, blank line, fingerprint: orphan meta" ign:1 "without a fingerprint directly below"
rejects "U9 meta, blank line, fingerprint: bare fingerprint" ign:3 "without reason and expiry"
{ printf '# ignore: expires=2027-06-01 reason=%s\n# prose\n%s\n' "$REASON" "$FP"; } >"$WORK/ign" && chk ign &&
	rejects "U9 a comment between meta and fingerprint" ign:1 "without a fingerprint directly below"
printf '# ignore: expires=2027-06-01 reason=%s\n' "$REASON" >"$WORK/ign" && chk ign &&
	rejects "U9 meta line at the end of the file" ign:1 "without a fingerprint directly below"
[ "$(cat "$WORK/out")" = "" ] && ok "U9 a refused entry is not printed" || bad "U9 a refused entry is not printed"

# U10. Fingerprint grammar.
for c in "src/a.txt:generic-api-key:12|3-part entry" "$FP # note|trailing text" "  $FP|leading spaces" \
	"$(printf '%s' "$HEX" | tr a-f A-F):src/a.txt:generic-api-key:12|uppercase hex" \
	"${HEX%?}:src/a.txt:generic-api-key:12|39 hex" "$HEX:/etc/a.txt:generic-api-key:12|absolute path" \
	"$HEX:a/../b.txt:generic-api-key:12|a/../b path" "$HEX:../b.txt:generic-api-key:12|../ path" \
	"$HEX:src/a.txt:generic-api-key:0|line 0" "$HEX:src/a.txt:generic-api-key:013|line 013" \
	"$HEX:src/a b.txt:generic-api-key:12|space in the path" "$HEX:src/a.txt:Generic_Key:12|rule shape" \
	"$HEX:src/a.txt:generic-api-key:12:9|5 parts"; do
	entry 2027-06-01 "$REASON" "${c%|*}" >"$WORK/ign" && chk ign && rejects "U10 ${c##*|} is rejected" ign:2 "fingerprint not in the form"
done

# U11. Duplicates in one file and across two files.
{ entry 2027-06-01 && entry 2027-07-01; } >"$WORK/ign" && chk ign && rejects "U11 duplicate in one file" ign:4 "duplicate of ign:2"
entry 2027-06-01 >"$WORK/a" && entry 2027-06-01 >"$WORK/b" && chk a b && rejects "U11 duplicate across files" b:2 "duplicate of a:2"

# U12. CRLF line ends and a missing final newline.
entry 2027-06-01 | awk '{ printf "%s\r\n", $0 }' >"$WORK/ign" && chk ign
[ "$RC" -eq 0 ] && [ "$(cut -f3 "$WORK/out")" = "$FP" ] && ok "U12 CRLF accepted, CR removed" || bad "U12 CRLF accepted"
printf '# ignore: expires=2027-06-01 reason=%s\n%s' "$REASON" "$FP" >"$WORK/ign" && chk ign &&
	accepts "U12 no final newline accepted"

# U13. Only comments and blank lines: valid, no entries.
printf '# just prose\n\n   \n# ignore is a word here, not a key\n' >"$WORK/ign" && chk ign
[ "$RC" -eq 0 ] && [ ! -s "$WORK/out" ] && ok "U13 comments and blank lines only" || bad "U13 comments and blank lines only"
: >"$WORK/ign" && chk ign && accepts "U13 empty file"

# U14. The constants equal tools/security/common.py.
for k in "MAX_DAYS FALSE_POSITIVE_MAX_DAYS" "WARN_DAYS EXPIRY_WARN_DAYS" "REASON_MIN REASON_MIN" "REASON_MAX REASON_MAX"; do
	a=$(sed -n "s/^	${k% *} = \([0-9][0-9]*\)\$/\1/p" "$AWKF")
	p=$(sed -n "s/^${k#* } = \([0-9][0-9]*\)\$/\1/p" "$COMMON")
	[ -n "$a" ] && [ "$a" = "$p" ] && ok "U14 ${k% *} = ${k#* } ($a)" || bad "U14 ${k% *} ($a) = ${k#* } ($p)"
done

# Unreadable file (not as root): exit 2.
if [ "$(id -u)" -ne 0 ]; then
	entry 2027-06-01 >"$WORK/ign" && chmod 000 "$WORK/ign" && chk ign && chmod 600 "$WORK/ign"
	[ "$RC" -eq 2 ] && ok "unreadable ignore file fails (rc 2)" || bad "unreadable ignore file fails"
fi

# Match mode: exact equality, stale entries, unreadable report lines.
mm() { # mm <checked> <report>
	printf '%s' "$1" >"$WORK/checked"
	printf '%s' "$2" >"$WORK/report"
	set +e
	LC_ALL=C awk -v mode=match -f "$AWKF" "$WORK/checked" "$WORK/report" >"$WORK/out" 2>"$WORK/err"
	RC=$?
	set -e
}
F12="$HEX:src/a.txt:generic-api-key:12"
row() { printf '%s\tsrc/a.txt\t%s\tgeneric-api-key\t%s\n' "$HEX:src/a.txt:generic-api-key:$1" "$1" "$HEX"; }
mm "$(printf 'ign\t2\t%s\n' "$F12")" "$(row 12)"
[ "$RC" -eq 0 ] && [ ! -s "$WORK/out" ] && [ ! -s "$WORK/err" ] && ok "M1 entry equal to the finding suppresses it" ||
	bad "M1 entry equal to the finding suppresses it"
mm "$(printf 'ign\t2\t%s\n' "$HEX:src/a.txt:generic-api-key:1")" "$(row 12)"
[ "$RC" -eq 2 ] && grep -q '^Fingerprint: .*:generic-api-key:12$' "$WORK/out" &&
	grep -q '^secret-scan: ign:2: stale entry' "$WORK/err" && ! leaks_fp &&
	ok "M2 a prefix of a finding does not suppress it and is stale" || bad "M2 prefix match"
mm "$(printf 'ign\t2\t%s\n' "$F12")" "$(row 12; row 13)"
[ "$RC" -eq 1 ] && grep -q '^File: *src/a.txt$' "$WORK/out" && grep -q '^Line: *13$' "$WORK/out" &&
	! grep -q ':12$' "$WORK/out" && ok "M3 another finding is printed (rc 1)" || bad "M3 another finding"
mm "$(printf 'ign\t2\t%s\n' "$F12")" ""
[ "$RC" -eq 2 ] && grep -q '^secret-scan: ign:2: stale entry' "$WORK/err" && ok "M4 entry with no findings is stale" ||
	bad "M4 stale with no findings"
mm "" "$(printf 'x\ty\n')"
[ "$RC" -eq 2 ] && grep -q 'unreadable' "$WORK/err" && ok "M5 a malformed report line fails closed" || bad "M5 malformed report"

echo "test_secret_scan_ignore: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
