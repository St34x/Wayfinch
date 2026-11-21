#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Clean install of the pinned Hermes Agent + the glasses plugin + a neutral config, as a NEW user would do it, in a
# fresh sandbox, then a smoke check over loopback and a full teardown. Built for the team's ARM lab host; runs on
# any Linux host with python3.14, git, curl, sudo -n (for the two throwaway system users) and outbound HTTPS to
# github.com and PyPI. Never touches ~/.hermes or any other Hermes home: HOME and HERMES_HOME point into the run dir.
#
# Usage: sh tools/lab/clean-install.sh [SRC]
#   SRC  the repository tree to install from: a tar of it, or a git checkout (git archive HEAD is used, so local
#        build leftovers never leak in); default: the checkout that holds this script.
# Prints one PASS/FAIL line per step, stops at the first FAIL (exit 1), always tears down (processes, the two
# system users, the run dir) and keeps only the log $LAB_ROOT/logs/<run-id>.log. Docs: docs/test-hermes.md.
set -eu
umask 022

# ---- settings (every path, version and pin; each can be set from the environment) ----
LAB_ROOT=${LAB_ROOT:-$HOME/lab}
RUN_HEX=${RUN_HEX:-$(od -An -N3 -tx1 /dev/urandom | tr -d ' \n')}
RUN_ID=${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-$RUN_HEX}
HERMES_URL=${HERMES_URL:-https://github.com/NousResearch/hermes-agent.git}
HERMES_COMMIT=${HERMES_COMMIT:-bf0203a794a07aac3ff764972ab9087baa4e4f4e}   # docs/test-hermes.md (Hermes 0.22.5)
CONSTRAINTS=${CONSTRAINTS:-tools/test-hermes/constraints-bf0203a.txt}      # the frozen venv of that pin
PIP_CHECK_KNOWN=${PIP_CHECK_KNOWN:-browser-harness 0.1.13 has requirement pillow==12.3.0}
PYTHON=${PYTHON:-python3.14}
LLM_PORT=${LAB_LLM_PORT:-18180}            # mock LLM, 127.0.0.1 only
EDGE_PORT=${LAB_EDGE_PORT:-18743}          # TLS edge stand-in, 127.0.0.1 only
LANE=${LAB_LANE:-assistant}
DESK=${LAB_PROFILE:-desk}                  # the profile the lane is routed to (a front-desk-like stub)
START_TIMEOUT_S=${LAB_START_TIMEOUT_S:-120}
REPLY_TIMEOUT_S=${LAB_REPLY_TIMEOUT_S:-180}
EDGE_USER=${LAB_EDGE_USER:-glab-e-$RUN_HEX}
SIGNER_USER=${LAB_SIGNER_USER:-glab-s-$RUN_HEX}

RUN=$LAB_ROOT/$RUN_ID
LOG=$LAB_ROOT/logs/$RUN_ID.log
SRC=${1:-$(cd "$(dirname "$0")/../.." && pwd)}
REPO=$RUN/repo
HH=$RUN/hh
VENV=$RUN/venv
MAT=$RUN/material
SOCK=$RUN/sock/edge.sock
PIDS=
SUDO_PIDS=
USERS_MADE=
STEP=preflight

say() { printf '%s\n' "$*"; printf '%s\n' "$*" >>"$LOG"; }
pass() { say "PASS $STEP${1:+ ($1)}"; }
fail() {
	say "FAIL $STEP: $*"
	exit 1
}
step() {
	STEP=$1
	printf '\n==== %s %s\n' "$(date -u +%H:%M:%S)" "$STEP" >>"$LOG"
}
run() { "$@" >>"$LOG" 2>&1; }
HX() { env -i HOME="$RUN/fakehome" PATH="$VENV/bin:/usr/bin:/bin" HERMES_HOME="$HH" TERM=dumb "$@"; }
port_free() { ! ss -Hltn "sport = :$1" | grep -q .; }
wait_for() { # seconds, then a command that must succeed
	n=$1
	shift
	while [ "$n" -gt 0 ]; do
		"$@" >/dev/null 2>&1 && return 0
		sleep 1
		n=$((n - 1))
	done
	return 1
}

teardown() {
	rc=$?
	set +e
	STEP=teardown
	for f in "$RUN/gateway.log" "$RUN/mock-llm.log" "$RUN/edge.log" "$HH/logs/agent.log" "$HH/logs/errors.log"; do
		[ -f "$f" ] && { printf '\n==== tail of %s\n' "${f#"$RUN"/}" && tail -n 80 "$f"; } >>"$LOG" 2>&1
	done
	for p in $SUDO_PIDS; do sudo -n kill "$p" >/dev/null 2>&1; done
	for p in $PIDS; do kill -TERM -- "-$p" >/dev/null 2>&1; done # each started by setsid: its own process group
	n=15
	while [ "$n" -gt 0 ] && pgrep -f "$RUN/" >/dev/null 2>&1; do
		sleep 1
		n=$((n - 1))
	done
	for p in $PIDS; do kill -KILL -- "-$p" >/dev/null 2>&1; done
	pkill -KILL -f "$RUN/" >/dev/null 2>&1
	for u in $USERS_MADE; do
		sudo -n pkill -KILL -u "$u" >/dev/null 2>&1
		run sudo -n userdel "$u" || say "WARN teardown: userdel $u failed"
		if getent group "$u" >/dev/null 2>&1; then run sudo -n groupdel "$u"; fi
	done
	case "$RUN" in
	"$LAB_ROOT"/[0-9]*-*) [ -d "$RUN" ] && sudo -n rm -rf -- "$RUN" ;;
	esac
	if [ -e "$RUN" ] || pgrep -f "$RUN/" >/dev/null 2>&1; then
		say "FAIL teardown: $RUN or one of its processes is still there"
		[ "$rc" -ne 0 ] || rc=1
	else
		say "PASS teardown (processes stopped, users and run dir removed, log $LOG)"
	fi
	if [ "$rc" -eq 0 ]; then say "RESULT PASS $RUN_ID"; else say "RESULT FAIL $RUN_ID (rc=$rc)"; fi
	exit "$rc"
}

# ---- 0. preflight ----
mkdir -p "$LAB_ROOT/logs"
[ ! -e "$RUN" ] || {
	echo "FAIL preflight: $RUN exists (a run dir is never reused)"
	exit 1
}
: >"$LOG"
trap teardown EXIT
trap 'exit 130' INT TERM
say "RUN $RUN_ID on $(uname -m) $(nproc) cpu, hermes $HERMES_COMMIT"
for t in git curl tar ss sudo "$PYTHON"; do command -v "$t" >/dev/null 2>&1 || fail "missing tool: $t"; done
sudo -n true 2>/dev/null || fail "sudo -n is needed for the two throwaway system users"
port_free "$LLM_PORT" || fail "port $LLM_PORT busy"
port_free "$EDGE_PORT" || fail "port $EDGE_PORT busy"
for u in "$EDGE_USER" "$SIGNER_USER"; do ! getent passwd "$u" >/dev/null || fail "user $u exists"; done
mkdir "$RUN" "$RUN/fakehome" "$RUN/sock"
pass "fresh run dir $RUN"

# ---- 1. repository tree (never this host's live install) ----
step source
mkdir "$REPO"
if [ -f "$SRC" ]; then
	run tar -xf "$SRC" -C "$REPO" || fail "cannot unpack $SRC"
else
	git -C "$SRC" archive --format=tar HEAD 2>>"$LOG" | tar -xf - -C "$REPO" || fail "git archive of $SRC failed"
fi
[ -f "$REPO/hermes-plugin/glasses/plugin.yaml" ] && [ -f "$REPO/$CONSTRAINTS" ] || fail "not a repository tree"
pass "$(find "$REPO" -type f | wc -l) files"

# ---- 2. pinned Hermes from GitHub ----
step hermes-fetch
run git init -q "$RUN/hermes-agent"
run git -C "$RUN/hermes-agent" fetch --depth 1 --no-tags "$HERMES_URL" "$HERMES_COMMIT" || fail "fetch failed"
run git -C "$RUN/hermes-agent" checkout -q FETCH_HEAD || fail "checkout failed"
head=$(git -C "$RUN/hermes-agent" rev-parse HEAD)
[ "$head" = "$HERMES_COMMIT" ] || fail "clone is at $head"
pass "$head"

# ---- 3. venv from the frozen, version-pinned list (docs/test-hermes.md recipe) ----
step venv
export PIP_CONFIG_FILE=/dev/null PIP_DISABLE_PIP_VERSION_CHECK=1 PIP_NO_INPUT=1
export PIP_CACHE_DIR="$RUN/pip-cache" # a new user has no wheel cache: every package is downloaded
run "$PYTHON" -m venv "$VENV" || fail "venv failed"
run "$VENV/bin/python" -m pip install --no-deps -e "$RUN/hermes-agent" || fail "pip install hermes failed"
run "$VENV/bin/python" -m pip install --no-deps --only-binary :all: -r "$REPO/$CONSTRAINTS" ||
	fail "pip install -r $CONSTRAINTS failed"
"$VENV/bin/python" -m pip check >"$RUN/pip-check.txt" 2>&1 || true
cat "$RUN/pip-check.txt" >>"$LOG"
if [ "$(grep -c . "$RUN/pip-check.txt")" -ne 1 ] || ! grep -qF "$PIP_CHECK_KNOWN" "$RUN/pip-check.txt"; then
	fail "pip check is not the one known line"
fi
pass "$("$VENV/bin/python" -m pip list --format=freeze | wc -l) packages, $(HX hermes --version 2>&1 | head -n 1)"

# ---- 4. the plugin from the repository tree into the new Hermes home ----
step plugin-install
mkdir -p "$HH/plugins"
cp -R "$REPO/hermes-plugin/glasses" "$HH/plugins/glasses"
[ -f "$HH/plugins/glasses/__init__.py" ] || fail "plugin copy incomplete"
pass "$HH/plugins/glasses"

# ---- 5. throwaway device and edge material, published by a signer stand-in user ----
step material
mkdir "$MAT"
dev=$(PYTHONPATH="$HH/plugins" "$VENV/bin/python" "$REPO/tools/lab/lab_material.py" "$MAT" "$LANE" 2>>"$LOG") ||
	fail "lab_material.py failed"
DEVICE_ID=${dev#device_id=}
case "$DEVICE_ID" in *[!0-9a-f]* | "") fail "no device id" ;; esac
grp=$(id -gn)
run sudo -n useradd --system --no-create-home --user-group --shell /usr/sbin/nologin "$SIGNER_USER" || fail "useradd"
USERS_MADE="$SIGNER_USER"
run sudo -n useradd --system --no-create-home --user-group --shell /usr/sbin/nologin -G "$grp" "$EDGE_USER" ||
	fail "useradd"
USERS_MADE="$USERS_MADE $EDGE_USER"
run sudo -n install -d -o "$SIGNER_USER" -g "$grp" -m 0750 "$RUN/public" || fail "public dir"
for f in devices.json device-ca.pem; do
	src=$MAT/signer/$f
	[ "$f" = devices.json ] && src=$MAT/signer/state/$f
	run sudo -n install -o "$SIGNER_USER" -g "$grp" -m 0640 "$src" "$RUN/public/$f" || fail "publish $f"
done
pass "device $DEVICE_ID, users $SIGNER_USER/$EDGE_USER"

# ---- 6. neutral config: glasses platform only, mock LLM, lane -> $DESK profile, no other platform ----
step config
mock_model() { # the one LLM of every profile: the loopback mock (no key, no network)
	printf '%s\n' '_config_version: 12' 'model:' '  default: mock-model' '  provider: mock' 'providers:' '  mock:' \
		"    api: http://127.0.0.1:$LLM_PORT/v1" '    api_key: not-a-secret-mock' '    transport: chat_completions' \
		'    default_model: mock-model' '    discover_models: false' '    context_length: 131072' '    models:' \
		'      mock-model:' '        context_length: 131072' 'platform_toolsets:' '  glasses: [memory]' \
		'  api_server: [memory]' 'agent:' '  clarify_timeout: 0'
}
glasses_platform() { # neutral values: loopback-only edge, no Telegram, long answers to the app
	printf '%s\n' 'plugins:' '  enabled:' '    - glasses' 'gateway:' '  multiplex_profiles: true' \
		'  profile_routes:' "    - name: glasses-$LANE" '      platform: glasses' "      chat_id: \"glasses:$LANE\"" \
		"      profile: $DESK" '  platforms:' '    glasses:' '      enabled: true' '      extra:' '        edge:' \
		"          socket: $SOCK" "          user: $EDGE_USER" '        signer:' "          user: $SIGNER_USER" \
		"          public_dir: $RUN/public" "        public_url: wss://localhost:$EDGE_PORT/ws" \
		"        lanes: [$LANE]" "        home_lane: $LANE" \
		'        client_cert_header: X-Client-Cert' '        client_cert_encoding: pem-urlescaped' \
		'        long_answers:' '          platform: app' '        weather:' '          enabled: false'
}
{
	mock_model
	glasses_platform
} >"$HH/config.yaml"
printf 'GLASSES_ALLOWED_USERS=%s\n' "$DEVICE_ID" >"$HH/.env"
mkdir -m 700 "$HH/glasses" # the plugin's state dir: owned by the gateway user, mode 0700 only
printf 'PROFILE-MARKER=default\nYou are the default lab profile.\n' >"$HH/SOUL.md"
run HX hermes profile create "$DESK" --no-alias --no-skills </dev/null || fail "hermes profile create $DESK"
mock_model >"$HH/profiles/$DESK/config.yaml"
printf 'PROFILE-MARKER=%s\nYou are the %s lab profile.\n' "$DESK" "$DESK" >"$HH/profiles/$DESK/SOUL.md"
pass "default + $DESK, lane $LANE"

# ---- 7. the plugin registers with this Hermes ----
step plugin-registers
HX hermes plugins list --plain --no-bundled </dev/null >"$RUN/plugins.txt" 2>&1 || true
cat "$RUN/plugins.txt" >>"$LOG"
grep -qw 'glasses' "$RUN/plugins.txt" || fail "hermes plugins list does not show glasses"
grep -w 'glasses' "$RUN/plugins.txt" | grep -qw 'enabled' || fail "glasses is not enabled"
pass "$(grep -m 1 -w 'glasses' "$RUN/plugins.txt" | tr -s ' ' | cut -c1-80)"

# ---- 8. config check, static and live ----
step config-check
run HX env PYTHONPATH="$HH/plugins" python -m glasses.admin config check --config "$HH/config.yaml" ||
	fail "config check rc=$?"
run HX env PYTHONPATH="$HH/plugins" python -m glasses.admin config check --live --config "$HH/config.yaml" ||
	fail "config check --live failed"
pass "static + --live"

# ---- 9. mock LLM, gateway, edge ----
step gateway-start
env -i PATH=/usr/bin:/bin setsid "$PYTHON" "$REPO/tools/mock-llm/mock_llm.py" --port "$LLM_PORT" \
	</dev/null >"$RUN/mock-llm.log" 2>&1 &
PIDS="$!"
wait_for 20 curl -sf "http://127.0.0.1:$LLM_PORT/v1/models" || fail "mock LLM not up on $LLM_PORT"
HX setsid hermes gateway run -v </dev/null >"$RUN/gateway.log" 2>&1 & # hermes forks: stopped by process group
PIDS="$PIDS $!"
wait_for "$START_TIMEOUT_S" test -S "$SOCK" || fail "edge socket not up after ${START_TIMEOUT_S}s"
# shellcheck disable=SC2024 # the log is ours (this user's), the edge stand-in only writes to the inherited fd
sudo -n -u "$EDGE_USER" "$PYTHON" "$REPO/tools/lab/lab_edge.py" "$EDGE_PORT" "$MAT/edge" "$SOCK" \
	</dev/null >"$RUN/edge.log" 2>&1 &
SUDO_PIDS="$!"
wait_for 20 grep -q listening "$RUN/edge.log" || fail "edge stand-in not up"
pass "gateway pid ${PIDS#* }, socket $SOCK, edge 127.0.0.1:$EDGE_PORT"

# ---- 10. fake phone: handshake and one round trip ----
step phone
"$VENV/bin/python" "$REPO/tools/lab/lab_phone.py" "$EDGE_PORT" "$MAT/phone" "$DEVICE_ID" "$LANE" "MOCK[$DESK]" \
	"$REPLY_TIMEOUT_S" >"$RUN/phone.txt" 2>&1 && ok=0 || ok=1
while IFS= read -r line; do say "$line"; done <"$RUN/phone.txt"
[ "$ok" -eq 0 ] || fail "see the phone lines above"
grep -q "$DEVICE_ID" "$HH/glasses/last-seen.json" 2>/dev/null || fail "last-seen.json does not list the device"
pass "last-seen updated"
