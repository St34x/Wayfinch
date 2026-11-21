#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
#
# verify-import.sh — prove that the vendored driver files are the pinned upstream files plus only the documented
# changes: two header lines per Kotlin file, the package/import prefix rewrite and the hunks listed in UPSTREAM.md.
#
# Reads android/third_party/g2-driver/UPSTREAM.md (fields upstream-commit / upstream-prefix / our-prefix / author-line,
# the file table, the hunk blocks and the host-shim table). Per file of kind `source`: strip the first two lines
# (checked to be exactly the SPDX line and the "Copied from <upstream path>@<commit>; modified by <author> (see
# UPSTREAM.md)" line), reverse the hunks listed for the file (each hunk must match our text exactly and sit at the
# upstream line it names), reverse the prefix mapping on package/import lines, require that no occurrence of our
# prefix is left, and compare the sha256 with the recorded upstream-blob hash. Kind `verbatim` (LICENSE): the file's
# own sha256. The upstream prefix must be gone from our files (a package/import line left unmapped fails), and the
# module must hold exactly the listed files, the host shims of the shim table, UPSTREAM.md, build.gradle.kts,
# gradle.lockfile and lint-baseline.xml, entries of any type (src/test/ is ours and not checked). The shims are the `.kt`
# rows under `## Host shims` of UPSTREAM.md (a row in another section or of another extension lists nothing).
# Hunk block in UPSTREAM.md (inside a fenced block): a line `hunks-file: <our file>` (must be a `source` row of the file
# table, else the run fails), then per hunk a header
# `@@ ours <N> upstream <M> @@` (N = first line of the hunk in our file, counting the two header lines; M = the line
# of the upstream blob that it replaces), `-` lines (the upstream text) and `+` lines (our text, at least one).
# Tests: tools/upstream-sync/tests/test_verify_import.sh (make check-upstream-import).
#
# Usage: sh tools/upstream-sync/verify-import.sh [--rev <commit>] [--upstream <dir>]
#   (none)             offline: our work-tree files against the recorded hashes only.
#   --rev <commit>     read our files from that commit of this repository instead of the work tree (the import
#                      commit stays checkable after later modifications).
#   --upstream <dir>   also compare every recorded hash with `git -C <dir> show <commit>:<path>` of a local checkout
#                      of the upstream project (read-only; this script never fetches or clones).
# Exit: 0 everything matches, 1 a mismatch, 2 usage or missing input (fails closed).
set -u

MODULE=android/third_party/g2-driver
rev=""
updir=""
while [ $# -gt 0 ]; do
	case "$1" in
	--rev)
		[ $# -ge 2 ] || { echo "verify-import: --rev needs a commit" >&2; exit 2; }
		rev=$2
		shift 2
		;;
	--upstream)
		[ $# -ge 2 ] || { echo "verify-import: --upstream needs a directory" >&2; exit 2; }
		updir=$2
		shift 2
		;;
	*)
		echo "usage: verify-import.sh [--rev <commit>] [--upstream <dir>]" >&2
		exit 2
		;;
	esac
done

top=$(git rev-parse --show-toplevel 2>/dev/null) || { echo "verify-import: not inside a git repository" >&2; exit 2; }
cd "$top" || exit 2

if command -v sha256sum >/dev/null 2>&1; then
	sha() { sha256sum "$1" | cut -d' ' -f1; }
else
	sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
fi

tmpd=${TMPDIR:-/tmp}
work=$(mktemp "$tmpd/verify-import.XXXXXX") || { echo "verify-import: cannot create a temp file" >&2; exit 2; }
work2=$(mktemp "$tmpd/verify-import.XXXXXX") || { echo "verify-import: cannot create a temp file" >&2; exit 2; }
work3=$(mktemp "$tmpd/verify-import.XXXXXX") || { echo "verify-import: cannot create a temp file" >&2; exit 2; }
hunks=$(mktemp "$tmpd/verify-import.XXXXXX") || { echo "verify-import: cannot create a temp file" >&2; exit 2; }
rows=$(mktemp "$tmpd/verify-import.XXXXXX") || { echo "verify-import: cannot create a temp file" >&2; exit 2; }
trap 'rm -f "$work" "$work2" "$work3" "$hunks" "$rows"' EXIT
trap 'exit 130' HUP INT TERM

# ours <relative path> -> writes the file's bytes to stdout (work tree, or the given commit).
ours() {
	if [ -n "$rev" ]; then
		git show "$rev:$MODULE/$1"
	else
		cat "$MODULE/$1"
	fi
}

# is_link <relative path> -> success when our entry is a symbolic link (git mode 120000 in a commit).
is_link() {
	if [ -n "$rev" ]; then
		git ls-tree "$rev" -- "$MODULE/$1" | grep -q '^120000 '
	else
		[ -L "$MODULE/$1" ]
	fi
}

# hunks_of <our file> -> the hunk lines UPSTREAM.md lists for it: after `hunks-file: <our file>`, up to the next
# `hunks-file:` line or the end of the fenced block.
hunks_of() {
	printf '%s\n' "$prov" | awk -v want="hunks-file: $1" '
	/^```/ { on = 0; next }
	$0 == want { on = 1; next }
	/^hunks-file: / { on = 0; next }
	on && /^(@@ |[-+])/ { print }'
}

# reverse_hunks <hunk lines file> <our file> -> stdout: our file without its two header lines and with every hunk
# reversed (the + lines replaced by the - lines). Exit 3 with a message on stderr when a hunk is malformed or out of
# order, when our text differs from its + lines, or when the upstream line it names is not where the reversed file is.
reverse_hunks() {
	awk -v hf="$1" '
	function fail(msg) { print "verify-import: hunk " msg > "/dev/stderr"; bad = 1; exit 3 }
	BEGIN {
		while ((getline l < hf) > 0) {
			if (substr(l, 1, 3) == "@@ ") {
				if (split(l, p, " ") != 6 || p[2] != "ours" || p[4] != "upstream" || p[6] != "@@" || \
					p[3] !~ /^[0-9]+$/ || p[5] !~ /^[0-9]+$/) fail("header is not \"@@ ours N upstream M @@\": " l)
				nh++; ours[nh] = p[3] + 0; up[nh] = p[5] + 0
				if (nh > 1 && ours[nh] < ours[nh - 1] + nb[nh - 1]) fail(nh " does not follow hunk " nh - 1)
			} else if (nh == 0) fail("text before the first header: " l)
			else if (substr(l, 1, 1) == "-") { na[nh]++; old[nh, na[nh]] = substr(l, 2) }
			else { nb[nh]++; new[nh, nb[nh]] = substr(l, 2) }
		}
		for (i = 1; i <= nh; i++) if (nb[i] == 0) fail(i " has no + line")
		h = 1
	}
	FNR <= 2 { next }
	{
		if (!inh && h <= nh && FNR == ours[h]) {
			if (outn + 1 != up[h]) fail(h " names upstream line " up[h] " but the reversed file is at line " outn + 1)
			inh = 1; k = 0
		}
		if (!inh) { print; outn++; next }
		k++
		if ($0 != new[h, k]) fail(h " differs from our file at line " FNR)
		if (k == nb[h]) {
			for (i = 1; i <= na[h]; i++) { print old[h, i]; outn++ }
			inh = 0; h++
		}
	}
	END { if (bad) exit 3; if (inh || h <= nh) fail(h " was not found in our file") }' "$2"
}

if [ -n "$rev" ]; then
	git rev-parse --verify --quiet "$rev^{commit}" >/dev/null || { echo "verify-import: not a commit: $rev" >&2; exit 2; }
	prov=$(git show "$rev:$MODULE/UPSTREAM.md") || { echo "verify-import: no UPSTREAM.md in $rev" >&2; exit 2; }
else
	[ -f "$MODULE/UPSTREAM.md" ] || { echo "verify-import: $MODULE/UPSTREAM.md missing" >&2; exit 2; }
	prov=$(cat "$MODULE/UPSTREAM.md")
fi

field() { printf '%s\n' "$prov" | sed -n "s/^$1: //p" | sed -n '1p'; }
commit=$(field upstream-commit)
uprefix=$(field upstream-prefix)
oprefix=$(field our-prefix)
author=$(field author-line)
for v in "$commit" "$uprefix" "$oprefix" "$author"; do
	[ -n "$v" ] || { echo "verify-import: a machine-read field is missing in UPSTREAM.md" >&2; exit 2; }
done
case "$commit" in
*[!0-9a-f]* | "") echo "verify-import: upstream-commit is not a hex hash" >&2; exit 2 ;;
esac
[ "${#commit}" -eq 40 ] || { echo "verify-import: upstream-commit is not 40 hex digits" >&2; exit 2; }

# Table rows: | `our file` | `upstream path` | kind | `sha256` |  ->  our<TAB>upstream<TAB>kind<TAB>sha
printf '%s\n' "$prov" | awk -F'|' '
NF == 6 && $2 ~ /^ *`/ {
	for (i = 2; i <= 5; i++) { gsub(/[ `]/, "", $i) }
	print $2 "\t" $3 "\t" $4 "\t" $5
}' >"$rows"
[ -s "$rows" ] || { echo "verify-import: no file table rows found in UPSTREAM.md" >&2; exit 2; }

if [ -n "$updir" ]; then
	[ -d "$updir" ] || { echo "verify-import: --upstream is not a directory: $updir" >&2; exit 2; }
	[ "$(git -C "$updir" rev-parse "$commit^{commit}" 2>/dev/null)" = "$commit" ] ||
		{ echo "verify-import: $updir does not hold commit $commit" >&2; exit 2; }
fi

bad=0
n=0
tab=$(printf '\t')
# Every `hunks-file:` line must name a `source` row of the file table: hunks_of runs only for those rows, so a typo
# (or a shim, a verbatim file) would otherwise be ignored without a word.
printf '%s\n' "$prov" | sed -n 's/^hunks-file: //p' >"$work2"
while IFS= read -r hp; do
	if ! awk -F'\t' -v p="$hp" '$1 == p && $3 == "source" { f = 1 } END { exit !f }' "$rows"; then
		echo "verify-import: FAIL hunks-file: $hp is not a source row of the file table" >&2
		bad=$((bad + 1))
	fi
done <"$work2"
while IFS="$tab" read -r f upath kind want; do
	n=$((n + 1))
	if is_link "$f"; then
		echo "verify-import: FAIL $f: is a symbolic link" >&2
		bad=$((bad + 1))
		continue
	fi
	if ! ours "$f" >"$work" 2>/dev/null; then
		echo "verify-import: FAIL $f: cannot read our file" >&2
		bad=$((bad + 1))
		continue
	fi
	case "$kind" in
	verbatim)
		got=$(sha "$work")
		;;
	source)
		want_l1="// SPDX-License-Identifier: Apache-2.0"
		want_l2="// Copied from $upath@$commit; modified by $author (see UPSTREAM.md)"
		l1=$(sed -n '1p' "$work")
		l2=$(sed -n '2p' "$work")
		if [ "$l1" != "$want_l1" ] || [ "$l2" != "$want_l2" ]; then
			echo "verify-import: FAIL $f: the two header lines differ from the documented ones" >&2
			bad=$((bad + 1))
			continue
		fi
		# The forward mapping must be applied in full: the upstream prefix may occur nowhere in our file after
		# the header (reversing would leave it as it is and the hash would still match).
		if tail -n +3 "$work" | grep -F -q -- "$uprefix"; then
			echo "verify-import: FAIL $f: the upstream prefix is still in our file (mapping not applied)" >&2
			bad=$((bad + 1))
			continue
		fi
		esc_o=$(printf '%s' "$oprefix" | sed 's/[.]/\\./g')
		hunks_of "$f" >"$hunks"
		if [ -s "$hunks" ]; then
			if ! reverse_hunks "$hunks" "$work" >"$work3"; then
				echo "verify-import: FAIL $f: the hunks listed in UPSTREAM.md do not apply" >&2
				bad=$((bad + 1))
				continue
			fi
		else
			tail -n +3 "$work" >"$work3"
		fi
		sed -e "s/^package $esc_o/package $uprefix/" -e "s/^import $esc_o/import $uprefix/" "$work3" >"$work2"
		if grep -F -q -- "$oprefix" "$work2"; then
			echo "verify-import: FAIL $f: our prefix occurs outside package/import lines (mapping not reversible)" >&2
			bad=$((bad + 1))
			continue
		fi
		got=$(sha "$work2")
		;;
	*)
		echo "verify-import: FAIL $f: unknown kind '$kind'" >&2
		bad=$((bad + 1))
		continue
		;;
	esac
	if [ "$got" != "$want" ]; then
		echo "verify-import: FAIL $f: sha256 $got differs from the recorded $want" >&2
		bad=$((bad + 1))
		continue
	fi
	if [ -n "$updir" ]; then
		if ! git -C "$updir" show "$commit:$upath" >"$work2" 2>/dev/null; then
			echo "verify-import: FAIL $f: $upath not found at $commit in $updir" >&2
			bad=$((bad + 1))
			continue
		fi
		up=$(sha "$work2")
		if [ "$up" != "$want" ]; then
			echo "verify-import: FAIL $f: upstream blob sha256 $up differs from the recorded $want" >&2
			bad=$((bad + 1))
			continue
		fi
	fi
	echo "verify-import: ok $f"
done <"$rows"

# Exactly the listed files, the host shims of the shim table, our own files of the module root, and nothing else, of
# any type (no stray file, no symbolic link). Work-tree mode lists tracked and untracked-but-not-ignored entries.
# Ours and not checked here: src/test/ and src/androidTest/ (our tests), gradle.lockfile and lint-baseline.xml
# (written by Gradle tasks; VendoredScopeTest reads the baseline).
if [ -n "$rev" ]; then
	have=$(git ls-tree -r --name-only "$rev" -- "$MODULE" | sed "s|^$MODULE/||" | sort)
else
	have=$(git ls-files --cached --others --exclude-standard -- "$MODULE" | while IFS= read -r p; do
		if [ -e "$p" ] || [ -L "$p" ]; then printf '%s\n' "$p"; fi
	done | sed "s|^$MODULE/||" | sort)
fi
have=$(printf '%s\n' "$have" | grep -v -e '^src/test/' -e '^src/androidTest/' -e '^gradle\.lockfile$' -e '^lint-baseline\.xml$')
# Shim rows: | `src/main/...kt` | what it stands for |  -- only the .kt rows under "## Host shims" (up to the next
# "## " heading), the same rows VendoredScopeTest reads.
shims=$(printf '%s\n' "$prov" | awk -F'|' '
/^## / { on = ($0 == "## Host shims"); next }
on && NF == 4 && $2 ~ /^ *`src\/main\/[^`]*\.kt` *$/ { gsub(/[ `]/, "", $2); print $2 }')
listed=$( (cut -f1 "$rows"; printf '%s\n' "$shims" UPSTREAM.md build.gradle.kts) | grep -v '^$' | sort)
if [ "$have" != "$listed" ]; then
	echo "verify-import: FAIL files of the module differ from the table plus the shim table, UPSTREAM.md and build.gradle.kts" >&2
	echo "  present: $(printf '%s' "$have" | tr '\n' ' ')" >&2
	echo "  listed:  $(printf '%s' "$listed" | tr '\n' ' ')" >&2
	bad=$((bad + 1))
fi

if [ "$bad" -ne 0 ]; then
	echo "verify-import: FAIL ($bad problem(s), $n file(s) in the table)" >&2
	exit 1
fi
echo "verify-import: OK ($n files$([ -n "$updir" ] && echo ", upstream blobs compared"))"
exit 0
