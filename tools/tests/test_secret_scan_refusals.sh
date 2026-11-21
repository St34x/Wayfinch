#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# End-to-end tests of what tools/secret-scan.sh refuses to scan around its ignore files: an ignore file that is not
# a regular file (symlink, dangling symlink, directory, FIFO), a git dir holding a .gitleaksignore or .gitleaks.toml
# of any kind, a name clash with the renamed tree-copy file, and inline allow comments. Each case builds a throwaway
# git repo in a temp dir; the planted "secrets" are generated at run time from split literals, random, and were
# never valid credentials. Every scan runs under timeout so a hang on a FIFO fails the case instead of the suite.
#
# Usage: sh tools/tests/test_secret_scan_refusals.sh   (from the repo root; uses the cached archive in .local/gitleaks)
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
commit_all() { git -C "$1" add -A && git -C "$1" -c user.name=test -c user.email=test@example.invalid commit -q -m "$2"; }
new_repo() {
	r="$WORK/$1"
	mkdir -p "$r"
	git -C "$r" init -q
	cp "$ROOT/.gitleaks.toml" "$r/.gitleaks.toml"
	printf '.local/\n' >"$r/.gitignore"
	printf 'hello\n' >"$r/README.md"
	commit_all "$r" init
	echo "$r"
}
run_scan() { # run_scan <args...>; sets RC, output in $WORK/out
	set +e
	timeout 30 sh "$SCAN" "$@" >"$WORK/out" 2>&1
	RC=$?
	set -e
}
not_run() { ! grep -q 'no leaks found' "$WORK/out" && ! grep -q 'history of HEAD' "$WORK/out" && ! grep -q 'working tree of' "$WORK/out"; }
make_kind() { # make_kind <kind> <path>: a non-regular thing at <path>
	case "$1" in
	symlink) ln -s ../README.md "$2" ;;
	dangling) ln -s /nonexistent/qa-target "$2" ;;
	dir) mkdir "$2" ;;
	fifo) mkfifo "$2" ;;
	esac
}
drop_kind() { if [ -d "$1" ] && [ ! -L "$1" ]; then rmdir "$1"; else rm -f "$1"; fi; }

# Control: the same repo with no special files scans clean, so the refusals below are not a general failure.
r=$(new_repo control)
run_scan --all "$r"
[ "$RC" -eq 0 ] && grep -q 'no leaks found' "$WORK/out" && ok "control: a plain repo scans clean (rc 0)" || bad "control (rc=$RC)"

# 1. A top .gitleaksignore or the private team ignore file that is not a regular file is refused before anything is
# scanned (the team folder name is spliced so this public file names no private path).
r=$(new_repo notregular)
TEAM=.te''am
mkdir -p "$r/$TEAM"
for f in .gitleaksignore "$TEAM/gitleaksignore"; do
	for kind in symlink dangling dir fifo; do
		make_kind "$kind" "$r/$f"
		run_scan --all "$r"
		[ "$RC" -eq 2 ] && grep -q "secret-scan: $f is not a regular file" "$WORK/out" && not_run &&
			ok "$kind $f is refused (rc 2, nothing scanned)" || bad "$kind $f is refused (rc=$RC)"
		drop_kind "$r/$f"
	done
done

# 2. The same file kinds inside the git dir are refused for both names gitleaks loads from its source.
r=$(new_repo gitdirkinds)
for f in .gitleaksignore .gitleaks.toml; do
	for kind in symlink dangling dir fifo; do
		make_kind "$kind" "$r/.git/$f"
		run_scan --history "$r"
		[ "$RC" -eq 2 ] && grep -q "\.git/$f inside the git dir" "$WORK/out" && ! grep -q 'no leaks found' "$WORK/out" &&
			ok "$kind $f inside the git dir is refused (rc 2)" || bad "$kind $f inside the git dir (rc=$RC)"
		drop_kind "$r/.git/$f"
	done
done
run_scan --all "$r"
[ "$RC" -eq 0 ] && ok "after removing the git dir files the repo scans clean again (rc 0)" || bad "git dir cleaned (rc=$RC)"

# 3. Name clash with the file the tree copy renames to: an error naming the problem, not a silent overwrite.
r=$(new_repo nameclash)
printf '# no entries\n' >"$r/.gitleaksignore"
printf 'user content\n' >"$r/.gitleaksignore.secret-scan"
commit_all "$r" clash
run_scan --tree "$r"
[ "$RC" -eq 2 ] && grep -q '\.gitleaksignore\.secret-scan file is in the way' "$WORK/out" && ! grep -q 'no leaks found' "$WORK/out" &&
	ok "a .gitleaksignore.secret-scan file next to .gitleaksignore is an error (rc 2)" || bad "name clash (rc=$RC)"
git -C "$r" rm -q .gitleaksignore
commit_all "$r" "only the renamed name"
run_scan --tree "$r"
[ "$RC" -eq 0 ] && ok "a .gitleaksignore.secret-scan file without a .gitleaksignore scans clean (rc 0)" || bad "renamed name alone (rc=$RC)"

# 4. The renamed ignore file is still scanned as text: a token inside it is found in the tree.
r=$(new_repo tokeninignore)
printf '# note: %s\n' "$(fake_token)" >"$r/.gitleaksignore"
run_scan --tree "$r"
[ "$RC" -eq 1 ] && grep -q '^File: *\.gitleaksignore' "$WORK/out" &&
	ok "a token inside .gitleaksignore is still reported in the tree (rc 1)" || bad "token inside .gitleaksignore (rc=$RC)"

# 5. An inline allow comment hides nothing in the default mode, and not from history once the file is gone.
r=$(new_repo allowdefault)
printf 'api_token = "%s" # gitleaks%s\n' "$(fake_token)" ':allow' >"$r/h.txt"
commit_all "$r" "allow comment"
run_scan "$r"
[ "$RC" -eq 1 ] && grep -q '^File: *h.txt$' "$WORK/out" && ok "inline allow comment: default mode reports it (rc 1)" || bad "default mode (rc=$RC)"
git -C "$r" rm -q h.txt
commit_all "$r" "remove"
run_scan --history "$r"
[ "$RC" -eq 1 ] && grep -q '^File: *h.txt$' "$WORK/out" && ok "inline allow comment: deleted file stays in history (rc 1)" || bad "history after delete (rc=$RC)"

echo "test_secret_scan_refusals: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
