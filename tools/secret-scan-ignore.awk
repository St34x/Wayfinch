# SPDX-License-Identifier: Apache-2.0
#
# Checker of the gitleaks ignore files for tools/secret-scan.sh (POSIX awk; run it with LC_ALL=C).
#
# Check mode:  awk -v today=YYYY-MM-DD -f secret-scan-ignore.awk FILE...
#   Every entry is two lines: a "# ignore: expires=YYYY-MM-DD [owner=NAME ]reason=TEXT" line and, directly below it,
#   a commit-bound fingerprint "<40 lowercase hex>:<path>:<rule>:<line>". Other "#" lines and blank lines are free.
#   Prints "FILE<TAB>LINE<TAB>FINGERPRINT" per entry. Any problem is reported as FILE:LINE (never the fingerprint)
#   and the exit is 2. An expiry within WARN_DAYS only warns.
# Match mode:  awk -v mode=match -f secret-scan-ignore.awk CHECKED REPORT
#   CHECKED is the check-mode output, REPORT the gitleaks history report (per finding one line: Fingerprint, File,
#   StartLine, RuleID, Commit, tab-separated). Prints every finding that no entry equals (exact string, never a
#   prefix) and reports every entry that equals no finding (stale). Exit 0 clean, 1 findings, 2 stale or bad input.
#
# The constants below: keep equal to FALSE_POSITIVE_MAX_DAYS, EXPIRY_WARN_DAYS, REASON_MIN and REASON_MAX of
# tools/security/common.py (a test compares them).

BEGIN {
	MAX_DAYS = 365
	WARN_DAYS = 14
	REASON_MIN = 20
	REASON_MAX = 400
	split("31 28 31 30 31 30 31 31 30 31 30 31", ML, " ")
	HEX40 = "^"
	for (i = 0; i < 40; i++)
		HEX40 = HEX40 "[0-9a-f]"
	HEX40 = HEX40 "$"
	bad = 0
	if (mode == "match") {
		match_mode()
		exit bad ? 2 : (active ? 1 : 0)
	}
	if (mode != "") {
		say("unknown mode - scan not trusted")
		exit 2
	}
	if (!is_date(today)) {
		say("today is not a date - ignore check not run; scan not trusted")
		exit 2
	}
	t0 = days_of(today)
	for (i = 1; i < ARGC; i++)
		check_file(ARGV[i])
	exit bad ? 2 : 0
}

function say(msg) {
	printf "secret-scan: %s\n", msg > "/dev/stderr"
}

function problem(f, n, what) {
	say(f ":" n ": " what " - ignore file problem, not a leak; scan not trusted")
	bad = 1
}

function is_date(s, y, m, d, ml) {
	if (s !~ /^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]$/)
		return 0
	y = substr(s, 1, 4) + 0
	m = substr(s, 6, 2) + 0
	d = substr(s, 9, 2) + 0
	if (y < 1 || m < 1 || m > 12 || d < 1)
		return 0
	ml = ML[m] + 0
	if (m == 2 && (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)))
		ml = 29
	return d <= ml
}

# Days since 1970-01-01 of a valid date (proleptic Gregorian calendar).
function days_of(s, y, m, d, era, yoe, doy) {
	y = substr(s, 1, 4) + 0
	m = substr(s, 6, 2) + 0
	d = substr(s, 9, 2) + 0
	if (m <= 2)
		y--
	era = int(y / 400)
	yoe = y - era * 400
	doy = int((153 * (m > 2 ? m - 3 : m + 9) + 2) / 5) + d - 1
	return era * 146097 + yoe * 365 + int(yoe / 4) - int(yoe / 100) + doy - 719468
}

function check_file(f, n, r, line, pending, mline, mok) {
	n = 0
	pending = 0
	while ((r = (getline line < f)) > 0) {
		n++
		sub(/\r$/, "", line)
		if (pending) {
			pending = 0
			if (line !~ /^#/ && line !~ /^[ \t]*$/) {
				check_fp(f, n, line, mok)
				continue
			}
			problem(f, mline, "reason and expiry line without a fingerprint directly below")
		}
		if (line ~ /^#[ \t]*[Ii][Gg][Nn][Oo][Rr][Ee][ \t]*:/) {
			mok = check_meta(f, n, line)
			pending = 1
			mline = n
		} else if (line !~ /^#/ && line !~ /^[ \t]*$/)
			problem(f, n, "entry without reason and expiry")
	}
	if (r < 0)
		problem(f, n + 1, "cannot read")
	if (pending)
		problem(f, mline, "reason and expiry line without a fingerprint directly below")
	close(f)
}

function check_meta(f, n, line, rest, date, owner, i, reason, left) {
	if (line !~ /^# ignore: expires=/)
		return form(f, n)
	rest = substr(line, 19)
	date = substr(rest, 1, 10)
	rest = substr(rest, 11)
	if (rest ~ /^ owner=/) {
		rest = substr(rest, 8)
		i = index(rest, " ")
		owner = i ? substr(rest, 1, i - 1) : rest
		if (owner !~ /^[A-Za-z0-9._-]+$/ || length(owner) > 32)
			return form(f, n)
		rest = substr(rest, length(owner) + 1)
	}
	if (rest !~ /^ reason=/)
		return form(f, n)
	if (!is_date(date)) {
		problem(f, n, "bad date in expires= (want an existing YYYY-MM-DD)")
		return 0
	}
	left = days_of(date) - t0
	if (left <= 0) {
		problem(f, n, "expired (expires= is today or earlier) - re-check the reason and move the date")
		return 0
	}
	if (left > MAX_DAYS) {
		problem(f, n, "too far (expires= more than " MAX_DAYS " days ahead)")
		return 0
	}
	reason = substr(rest, 9)
	sub(/^[ \t]+/, "", reason)
	sub(/[ \t]+$/, "", reason)
	if (reason ~ /[^ -~]/ || length(reason) < REASON_MIN || length(reason) > REASON_MAX) {
		problem(f, n, "reason must be " REASON_MIN "-" REASON_MAX " printable ASCII characters")
		return 0
	}
	if (left <= WARN_DAYS)
		say(f ":" n ": warning: entry expires in " left " day(s) - re-check the reason and move the date")
	return 1
}

function form(f, n) {
	problem(f, n, "reason and expiry line not in the form '# ignore: expires=YYYY-MM-DD [owner=NAME ]reason=TEXT'")
	return 0
}

function bad_path(s) { # empty, a blank or control character, absolute, or a ".." segment
	return s == "" || s ~ /[[:space:][:cntrl:]]/ || s ~ /^\// || ("/" s "/") ~ /\/\.\.\//
}

function check_fp(f, n, line, mok, p) {
	if (split(line, p, ":") != 4 || p[1] !~ HEX40 || bad_path(p[2]) || p[3] !~ /^[a-z0-9-]+$/ ||
	    p[4] !~ /^[1-9][0-9]*$/) {
		problem(f, n, "fingerprint not in the form <40 hex commit>:<path>:<rule>:<line> (commit-bound only)")
		return
	}
	if (line in seen) {
		problem(f, n, "duplicate of " seen[line])
		return
	}
	seen[line] = f ":" n
	if (mok)
		printf "%s\t%d\t%s\n", f, n, line
}

function match_mode(r, line, a, k, i, n) {
	if (ARGC != 3) {
		say("match mode needs the checked entries and the report - scan not trusted")
		bad = 1
		return
	}
	k = 0
	while ((r = (getline line < ARGV[1])) > 0) {
		if (split(line, a, "\t") != 3) {
			say("unreadable checked entry - scan not trusted")
			bad = 1
			continue
		}
		wf[a[3]] = a[1]
		wl[a[3]] = a[2]
		order[++k] = a[3]
	}
	if (r < 0) {
		say("cannot read the checked entries - scan not trusted")
		bad = 1
	}
	n = 0
	while ((r = (getline line < ARGV[2])) > 0) {
		n++
		if (split(line, a, "\t") != 5 || a[1] == "") {
			say("history report line " n " unreadable - scan not trusted")
			bad = 1
			continue
		}
		if (a[1] in wf) {
			hit[a[1]] = 1
			continue
		}
		printf "File:        %s\nLine:        %s\nRuleID:      %s\nCommit:      %s\nFingerprint: %s\n\n", a[2], a[3], a[4], a[5], a[1]
		active++
	}
	if (r < 0) {
		say("cannot read the history report - scan not trusted")
		bad = 1
	}
	for (i = 1; i <= k; i++)
		if (!(order[i] in hit))
			problem(wf[order[i]], wl[order[i]], "stale entry (matches no finding of the history scan) - remove it")
}
