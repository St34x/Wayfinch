#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# End-to-end tests of the ignore-entry rules of tools/secret-scan.sh (the unit cases of the checker are in
# test_secret_scan_ignore.sh). Each case builds a throwaway git repo in a temp dir; the planted "secrets" are
# generated at run time from split literals, random, and were never valid credentials.
#
# Usage: sh tools/tests/test_secret_scan_entries.sh   (from the repo root; uses the cached archive in .local/gitleaks)
set -eu

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SCAN="$ROOT/tools/secret-scan.sh"
GITLEAKS_CACHE_DIR=${GITLEAKS_CACHE_DIR:-$ROOT/.local/gitleaks}
export GITLEAKS_CACHE_DIR

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); echo "ok   - $1"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL - $1"; [ -f "$WORK/out" ] && sed 's/^/       | /' "$WORK/out"; return 0; }

fake_token() {
	body=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | dd bs=32 count=1 2>/dev/null)
	printf '%s%s%s' 'gh' 'p_' "FAKE$body"
}
new_repo() {
	r="$WORK/$1"
	mkdir -p "$r"
	git -C "$r" init -q
	cp "$ROOT/.gitleaks.toml" "$r/.gitleaks.toml"
	printf '.local/\n' >"$r/.gitignore"
	printf 'hello\n' >"$r/README.md"
	git -C "$r" add .gitignore .gitleaks.toml README.md
	git -C "$r" -c user.name=test -c user.email=test@example.invalid commit -q -m init
	echo "$r"
}
run_scan() { # run_scan <args...>; sets RC, output in $WORK/out
	set +e
	sh "$SCAN" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}

commit_key() { # commit_key <repo> <file>: commit a fake token in <file>, then delete it (history only)
	printf 'api_token = "%s"\n' "$(fake_token)" >"$1/$2"
	git -C "$1" add "$2"
	git -C "$1" -c user.name=test -c user.email=test@example.invalid commit -q -m "leak $2"
	git -C "$1" rm -q "$2"
	git -C "$1" -c user.name=test -c user.email=test@example.invalid commit -q -m "remove $2"
}
later() { # an expiry about six months after the real date: never expired, never too far, never warned
	y=$(date +%Y)
	m=$(date +%m)
	m=$((${m#0} + 6))
	[ "$m" -le 12 ] || { m=$((m - 12)); y=$((y + 1)); }
	printf '%04d-%02d-15' "$y" "$m"
}
meta() { printf '# ignore: expires=%s reason=a fake token planted by this test, not a credential\n' "${1:-$(later)}"; }
hist_fp() { sed -n "s/^Fingerprint: *\([0-9a-f]\{40\}:$1:.*\)\$/\1/p" "$WORK/out"; } # hist_fp <path-regex>
not_run() { ! grep -q 'no leaks found' "$WORK/out" && ! grep -q 'history of HEAD' "$WORK/out" && ! grep -q 'working tree of' "$WORK/out"; }
IGN=.gitleaksignore

# E3. Each refusal exits 2 before gitleaks runs, names file:line and never prints the fingerprint; E4 stale; E5 --tree.
r=$(new_repo refusals)
commit_key "$r" a.txt
commit_key "$r" b.txt
run_scan --history "$r"
fa=$(hist_fp 'a\.txt')
fb=$(hist_fp 'b\.txt')
if [ "$RC" -eq 1 ] && [ -n "$fa" ] && [ -n "$fb" ]; then
	for c in "R1|entry without reason and expiry|$fb" "R5|expired|$(meta 2001-01-01)
$fb" "R6|too far|$(meta 2999-01-01)
$fb" "R8|fingerprint not in the form|$(meta)
${fb#*:}" "R9|duplicate of $IGN:2|$(meta)
$fa
$(meta)
$fa"; do
		name=${c%%|*}
		rest=${c#*|}
		printf '%s\n' "${rest#*|}" >"$r/$IGN"
		run_scan "$r"
		[ "$RC" -eq 2 ] && grep -q "^secret-scan: $IGN:[1-4]: ${rest%%|*}.* - ignore file problem, not a leak; scan not trusted\$" \
			"$WORK/out" && not_run && ! grep -qF "${fb#*:}" "$WORK/out" && ! grep -qF "${fa%%:*}" "$WORK/out" &&
			ok "$name entry fails the scan (rc 2) before gitleaks runs" || bad "$name entry fails the scan (rc=$RC)"
	done
	# Stale: a valid commit of the repo with another line number matches no finding.
	{ meta && printf '%s\n' "$fa" && meta && printf '%s\n' "${fb%:*}:2"; } >"$r/$IGN"
	run_scan "$r"
	[ "$RC" -eq 2 ] && grep -q "^secret-scan: $IGN:4: stale entry" "$WORK/out" && grep -q '^File: *b.txt$' "$WORK/out" &&
		ok "stale entry fails the scan (rc 2) and names its line" || bad "stale entry fails the scan (rc=$RC)"
	# --tree cannot judge staleness of commit-bound entries: says so, passes.
	run_scan --tree "$r"
	[ "$RC" -eq 0 ] && grep -q '^secret-scan: stale check skipped (--tree)$' "$WORK/out" &&
		ok "--tree with entries: stale check skipped and said" || bad "--tree stale check skipped (rc=$RC)"
else
	bad "refusals: first scan gave no fingerprints (rc=$RC)"
fi

# 9d. A history fingerprint is bound to its commit: a wrong commit hash suppresses nothing (and is stale), the
# right one does.
r=$(new_repo histignore)
commit_key "$r" old.txt
run_scan --history "$r"
fh=$(hist_fp 'old\.txt')
if [ "$RC" -eq 1 ] && [ -n "$fh" ]; then
	{ meta && printf '%040d:%s\n' 0 "${fh#*:}"; } >"$r/$IGN"
	run_scan --history "$r"
	[ "$RC" -eq 2 ] && grep -q '^File: *old.txt$' "$WORK/out" && grep -q "$IGN:2: stale entry" "$WORK/out" &&
		ok "history fingerprint with a wrong commit hash does not suppress (stale, rc 2)" ||
		bad "history fingerprint with a wrong commit hash does not suppress (rc=$RC)"
	{ meta && printf '%s\n' "$fh"; } >"$r/$IGN"
	run_scan --history "$r"
	[ "$RC" -eq 0 ] && ok "history fingerprint with the right commit hash suppresses" ||
		bad "history fingerprint with the right commit hash suppresses (rc=$RC)"
else
	bad "history ignore: first scan gave no fingerprint (rc=$RC)"
fi

# E6. A repo without commits: every entry is stale (rc 2).
mkdir -p "$WORK/nocommit"
git -C "$WORK/nocommit" init -q
printf 'hello\n' >"$WORK/nocommit/README.md"
{ meta && printf '%040d:a.txt:github-pat:1\n' 0; } >"$WORK/nocommit/$IGN"
run_scan "$WORK/nocommit"
[ "$RC" -eq 2 ] && grep -q "$IGN:2: stale entry" "$WORK/out" && ok "no commits + an entry: stale (rc 2)" ||
	bad "no commits + an entry: stale (rc=$RC)"

# E7. gitleaks reads a .gitleaksignore at the top of the scanned directory whatever --gitleaks-ignore-path says, so
# the tree copy holds the checked file: a tree (3-part) fingerprint is refused, and a valid commit-bound entry with
# the same path, rule and line never hides the tree finding.
r=$(new_repo treeignore)
printf 'api_token = "%s"\n' "$(fake_token)" >"$r/t.txt"
run_scan --tree "$r"
ft=$(sed -n 's/^Fingerprint: *\(t\.txt:.*\)$/\1/p' "$WORK/out")
{ meta && printf '%s\n' "$ft"; } >"$r/$IGN"
run_scan --tree "$r"
[ "$RC" -eq 2 ] && grep -q "^secret-scan: $IGN:2: fingerprint not in the form" "$WORK/out" && not_run &&
	ok "3-part tree fingerprint is refused (rc 2)" || bad "3-part tree fingerprint is refused (rc=$RC)"
{ meta && printf '%s:%s\n' "$(git -C "$r" rev-parse HEAD)" "$ft"; } >"$r/$IGN"
run_scan --tree "$r"
[ "$RC" -eq 1 ] && grep -q '^File: *t.txt$' "$WORK/out" && ok "a commit-bound entry never hides a tree finding" ||
	bad "a commit-bound entry never hides a tree finding (rc=$RC)"

# E9. The history report guard: gitleaks exit 3 with an empty report, or exit 0 with a non-empty one, is rc 2
# (stand-in gitleaks placed by a stand-in tar right after the verified archive is unpacked).
mkdir -p "$WORK/gltar"
printf '#!/bin/sh\nrp=\nwhile [ $# -gt 0 ]; do [ "$1" != --report-path ] || rp=$2; shift; done\n[ -n "$rp" ] || exit 0\nif [ "$FAKE_GL" = empty3 ]; then : >"$rp"; exit 3; fi\nprintf "x\\ty\\t1\\tr\\tc\\n" >"$rp"\nexit 0\n' >"$WORK/gl-standin"
printf '#!/bin/sh\n"$REAL_TAR" "$@" || exit $?\n[ "$1" != -xzf ] || cp "$STANDIN" "$4/gitleaks"\n' >"$WORK/gltar/tar"
chmod 755 "$WORK/gltar/tar" "$WORK/gl-standin"
real_tar=$(command -v tar)
r=$(new_repo guard)
for g in empty3 full0; do
	set +e
	PATH="$WORK/gltar:$PATH" REAL_TAR="$real_tar" STANDIN="$WORK/gl-standin" FAKE_GL=$g sh "$SCAN" --history "$r" >"$WORK/out" 2>&1
	RC=$?
	set -e
	[ "$RC" -eq 2 ] && grep -q 'history report.*scan not trusted' "$WORK/out" && ! grep -q 'leaks found (' "$WORK/out" &&
		ok "report guard: $g is a tool error (rc 2)" || bad "report guard: $g (rc=$RC)"
done

# A .gitleaksignore or .gitleaks.toml inside the git dir would be read by the history scan unchecked: refused (rc 2).
for f in .gitleaksignore .gitleaks.toml; do
	r=$(new_repo "gitdir$f")
	printf '# placeholder\n' >"$r/.git/$f"
	run_scan --history "$r"
	[ "$RC" -eq 2 ] && grep -q "\.git/$f inside the git dir" "$WORK/out" && ok "$f inside the git dir is refused (rc 2)" ||
		bad "$f inside the git dir is refused (rc=$RC)"
done

# A top ignore file that is not a regular file (a symlink the checker and the tree copy resolve differently, a
# directory) is refused before anything is scanned (rc 2).
r=$(new_repo notregular)
printf 'api_token = "%s"\n' "$(fake_token)" >"$r/t.txt"
for kind in symlink dir; do
	if [ "$kind" = symlink ]; then ln -s ../tree/t.txt "$r/$IGN"; else mkdir "$r/$IGN"; fi
	run_scan --tree "$r"
	[ "$RC" -eq 2 ] && grep -q "$IGN is not a regular file" "$WORK/out" && not_run &&
		ok "$kind $IGN is refused (rc 2)" || bad "$kind $IGN is refused (rc=$RC)"
	if [ "$kind" = symlink ]; then rm -f "$r/$IGN"; else rmdir "$r/$IGN"; fi
done

# A file named "<40 hex>:x" has a tree fingerprint that is a valid commit-bound entry; the tree copy's top
# .gitleaksignore is renamed before the scan, so such an entry never hides the tree finding (rc 1).
r=$(new_repo colonname)
h=$(printf '%040d' 7)
printf 'api_token = "%s"\n' "$(fake_token)" >"$r/$h:x"
run_scan --tree "$r"
fc=$(sed -n "s/^Fingerprint: *\($h:x:.*\)\$/\1/p" "$WORK/out")
{ meta && printf '%s\n' "$fc"; } >"$r/$IGN"
run_scan --tree "$r"
[ -n "$fc" ] && [ "$RC" -eq 1 ] && grep -q "^File: *$h:x\$" "$WORK/out" &&
	ok "an entry equal to a colon-named file's tree fingerprint does not hide it (rc 1)" ||
	bad "colon-named file entry does not hide the tree finding (rc=$RC, fp '${fc:+set}')"

# An inline gitleaks:allow comment would silence a finding with no reason or expiry: ignored in history and tree.
r=$(new_repo inlineallow)
printf 'api_token = "%s" # gitleaks%s\n' "$(fake_token)" ':allow' >"$r/h.txt"
git -C "$r" add h.txt
git -C "$r" -c user.name=test -c user.email=test@example.invalid commit -q -m "allow comment"
for mode in --history --tree; do
	run_scan "$mode" "$r"
	[ "$RC" -eq 1 ] && grep -q '^File: *h.txt$' "$WORK/out" && ok "inline allow comment does not hide the finding ($mode, rc 1)" ||
		bad "inline allow comment does not hide the finding ($mode, rc=$RC)"
done

echo "test_secret_scan_entries: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
