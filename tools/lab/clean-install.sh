#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Clean install of the pinned Hermes Agent + the glasses plugin + a neutral config, as a NEW user would do it, in a
# fresh sandbox, then a smoke check over loopback and a full teardown. Built for the team's ARM lab host; runs on
# any Linux host with python3.14, git, curl, sudo -n (for the two throwaway system users) and outbound HTTPS to
# github.com and PyPI. Never touches ~/.hermes or any other Hermes home: HOME and HERMES_HOME point into the run dir.
#
# Usage: sh tools/lab/clean-install.sh [SRC]
#        LAB_MODE=upgrade LAB_UPGRADE_FROM=<LIVE> sh tools/lab/clean-install.sh [SRC]
#   SRC   the repository tree to install from: a tar of it, or a git checkout (git archive HEAD is used, so local
#         build leftovers never leak in); default: the checkout that holds this script.
#   LIVE  upgrade mode: the tree installed FIRST (the live one, tar or checkout); it runs a phone session that leaves
#         state (outbox, last-seen, devices.json), then the gateway stops, SRC's plugin replaces it in place (config
#         and state kept), config check runs again and the smoke runs on SRC.
# The lab helpers (lab_*.py) and the mock LLM come from the checkout that holds this script, not from SRC or LIVE.
# Prints one PASS/FAIL line per step, stops at the first FAIL (exit 1), always tears down (processes, the two
# system users, the run dir) and keeps only the log $LAB_ROOT/logs/<run-id>.log. Docs: docs/test-hermes.md.
set -eu
umask 022

# ---- settings (every path, version and pin; each can be set from the environment) ----
LAB_ROOT=${LAB_ROOT:-$HOME/lab}
RUN_HEX=${RUN_HEX:-$(od -An -N3 -tx1 /dev/urandom | tr -d ' \n')}
RUN_ID=${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-$RUN_HEX}
MODE=${LAB_MODE:-fresh}                    # fresh | upgrade
UPGRADE_FROM=${LAB_UPGRADE_FROM:-}         # upgrade: the live tree (tar or checkout), installed first
HERMES_URL=${HERMES_URL:-https://github.com/NousResearch/hermes-agent.git}
HERMES_COMMIT=${HERMES_COMMIT:-bf0203a794a07aac3ff764972ab9087baa4e4f4e}   # docs/test-hermes.md (Hermes 0.22.5)
CONSTRAINTS=${CONSTRAINTS:-tools/test-hermes/constraints-bf0203a.txt}      # the frozen venv of that pin
PIP_CHECK_KNOWN=${PIP_CHECK_KNOWN:-browser-harness 0.1.13 has requirement pillow==12.3.0}
PYTHON=${PYTHON:-python3.14}
LLM_PORT=${LAB_LLM_PORT:-18180}            # mock LLM, 127.0.0.1 only
EDGE_PORT=${LAB_EDGE_PORT:-18743}          # TLS edge stand-in, 127.0.0.1 only
API_PORT=${LAB_API_PORT:-18642}            # Hermes api_server (the second reply channel), 127.0.0.1 only
REPLY_CHANNEL=${LAB_REPLY_CHANNEL:-api_server} # the platform configured beside glasses, with a home channel
UPLOAD_BYTES=${LAB_UPLOAD_BYTES:-3145728}  # the smoke's file for POST /files/ and the agent's MEDIA: (3 MiB)
LANE=${LAB_LANE:-assistant}
DESK=${LAB_PROFILE:-desk}                  # the profile the lane is routed to (a front-desk-like stub)
START_TIMEOUT_S=${LAB_START_TIMEOUT_S:-120}
REPLY_TIMEOUT_S=${LAB_REPLY_TIMEOUT_S:-180}
EDGE_USER=${LAB_EDGE_USER:-glab-e-$RUN_HEX}
SIGNER_USER=${LAB_SIGNER_USER:-glab-s-$RUN_HEX}
TOOLS_SRC=${LAB_TOOLS_SRC:-$(cd "$(dirname "$0")" && pwd)} # lab_*.py here, the mock LLM in ../mock-llm

RUN=$LAB_ROOT/$RUN_ID
LOG=$LAB_ROOT/logs/$RUN_ID.log
SRC=${1:-$(cd "$(dirname "$0")/../.." && pwd)}
REPO=$RUN/repo
LIVE=$RUN/live-repo
TOOLS=$RUN/tools
HH=$RUN/hh
VENV=$RUN/venv
MAT=$RUN/material
SOCK=$RUN/sock/edge.sock
AGENT_FILE=$RUN/agent/lab-upload.bin
PIDS=
SUDO_PIDS=
GW_PID=
EDGE_PID=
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

unpack() { # $1 = a tar of a repository tree or a git checkout, $2 = the new dir it goes to
	mkdir "$2"
	if [ -f "$1" ]; then
		run tar -xf "$1" -C "$2" || fail "cannot unpack $1"
	else
		git -C "$1" archive --format=tar HEAD 2>>"$LOG" | tar -xf - -C "$2" || fail "git archive of $1 failed"
	fi
	[ -f "$2/hermes-plugin/glasses/plugin.yaml" ] && [ -f "$2/$CONSTRAINTS" ] || fail "$1 is not a repository tree"
}

install_plugin() { # $1 = the repository tree whose plugin goes into the Hermes home
	mkdir -p "$HH/plugins"
	cp -R "$1/hermes-plugin/glasses" "$HH/plugins/glasses"
	[ -f "$HH/plugins/glasses/__init__.py" ] || fail "plugin copy incomplete"
}

config_check() { # the plugin's own check of the config, static and against the running Hermes install
	run HX env PYTHONPATH="$HH/plugins" python -m glasses.admin config check --config "$HH/config.yaml" ||
		fail "config check rc=$?"
	run HX env PYTHONPATH="$HH/plugins" python -m glasses.admin config check --live --config "$HH/config.yaml" ||
		fail "config check --live failed"
}

start_gateway() { # the gateway (its own process group) and the edge stand-in as the edge user
	HX setsid hermes gateway run -v </dev/null >>"$RUN/gateway.log" 2>&1 & # hermes forks: stopped by process group
	GW_PID=$!
	PIDS="$PIDS $GW_PID"
	wait_for "$START_TIMEOUT_S" test -S "$SOCK" || fail "edge socket not up after ${START_TIMEOUT_S}s"
	: >"$RUN/edge.log"
	# shellcheck disable=SC2024 # the log is ours (this user's), the edge stand-in only writes to the inherited fd
	sudo -n -u "$EDGE_USER" "$PYTHON" "$TOOLS/lab/lab_edge.py" "$EDGE_PORT" "$MAT/edge" "$SOCK" \
		</dev/null >"$RUN/edge.log" 2>&1 &
	EDGE_PID=$!
	SUDO_PIDS="$SUDO_PIDS $EDGE_PID"
	wait_for 20 grep -q listening "$RUN/edge.log" || fail "edge stand-in not up"
}

gateway_gone() { ! pgrep -f "$VENV/bin/hermes gateway" && ! pgrep -u "$EDGE_USER"; }
stop_gateway() { # upgrade: the gateway and the edge stop (the mock LLM keeps running); the socket goes too
	# by command line and user: $GW_PID is the background subshell, not the process group setsid made
	sudo -n pkill -TERM -u "$EDGE_USER" >/dev/null 2>&1 || true
	pkill -TERM -f "$VENV/bin/hermes gateway" >/dev/null 2>&1 || true
	if ! wait_for 30 gateway_gone; then
		say "NOTE upgrade-swap: still running after TERM: $(pgrep -af "$VENV/bin/hermes gateway|^.*lab_edge" | cut -c1-120)"
		sudo -n pkill -KILL -u "$EDGE_USER" >/dev/null 2>&1 || true
		pkill -KILL -f "$VENV/bin/hermes gateway" >/dev/null 2>&1 || true
	fi
	wait_for 10 gateway_gone || fail "the gateway or the edge stand-in is still running"
	rm -f "$SOCK"
}

phone() { # the fake phone over the edge stand-in; extra arguments: lab_phone.py options
	"$VENV/bin/python" "$TOOLS/lab/lab_phone.py" "$EDGE_PORT" "$MAT/phone" "$DEVICE_ID" "$LANE" "MOCK[$DESK]" \
		"$REPLY_TIMEOUT_S" --tag "$RUN_HEX" "$@" >"$RUN/phone.txt" 2>&1 && ok=0 || ok=1
	while IFS= read -r line; do say "$line"; done <"$RUN/phone.txt"
	[ "$ok" -eq 0 ] || fail "see the phone lines above"
	grep -q "$DEVICE_ID" "$HH/glasses/last-seen.json" 2>/dev/null || fail "last-seen.json does not list the device"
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
say "RUN $RUN_ID mode $MODE on $(uname -m) $(nproc) cpu, hermes $HERMES_COMMIT"
case "$MODE" in
fresh) ;;
upgrade) [ -n "$UPGRADE_FROM" ] || fail "LAB_MODE=upgrade needs LAB_UPGRADE_FROM (the live tree)" ;;
*) fail "LAB_MODE is fresh or upgrade, not $MODE" ;;
esac
for t in git curl tar ss sudo "$PYTHON"; do command -v "$t" >/dev/null 2>&1 || fail "missing tool: $t"; done
sudo -n true 2>/dev/null || fail "sudo -n is needed for the two throwaway system users"
for p in "$LLM_PORT" "$EDGE_PORT" "$API_PORT"; do port_free "$p" || fail "port $p busy"; done
for u in "$EDGE_USER" "$SIGNER_USER"; do ! getent passwd "$u" >/dev/null || fail "user $u exists"; done
mkdir "$RUN" "$RUN/fakehome" "$RUN/sock" "$RUN/agent"
pass "fresh run dir $RUN"

# ---- 1. repository trees (never this host's live install) and the lab helpers ----
step source
unpack "$SRC" "$REPO"
FIRST=$REPO
if [ "$MODE" = upgrade ]; then
	unpack "$UPGRADE_FROM" "$LIVE"
	FIRST=$LIVE
fi
mkdir "$TOOLS"
if ! cp -R "$TOOLS_SRC" "$TOOLS/lab" || ! cp -R "$TOOLS_SRC/../mock-llm" "$TOOLS/mock-llm"; then
	fail "lab helpers not copied"
fi
head -c "$UPLOAD_BYTES" /dev/urandom >"$AGENT_FILE"
pass "$(find "$REPO" -type f | wc -l) files, installed first: ${FIRST#"$RUN"/}, helpers from $TOOLS_SRC"

# ---- 2. pinned Hermes from GitHub ----
step hermes-fetch
run git init -q "$RUN/hermes-agent"
run git -C "$RUN/hermes-agent" fetch --depth 1 --no-tags "$HERMES_URL" "$HERMES_COMMIT" || fail "fetch failed"
run git -C "$RUN/hermes-agent" checkout -q FETCH_HEAD || fail "checkout failed"
head=$(git -C "$RUN/hermes-agent" rev-parse HEAD)
[ "$head" = "$HERMES_COMMIT" ] || fail "clone is at $head"
pass "$head"

# ---- 3. venv from the frozen, version-pinned list of the tree installed first (docs/test-hermes.md recipe) ----
step venv
export PIP_CONFIG_FILE=/dev/null PIP_DISABLE_PIP_VERSION_CHECK=1 PIP_NO_INPUT=1
export PIP_CACHE_DIR="$RUN/pip-cache" # a new user has no wheel cache: every package is downloaded
run "$PYTHON" -m venv "$VENV" || fail "venv failed"
run "$VENV/bin/python" -m pip install --no-deps -e "$RUN/hermes-agent" || fail "pip install hermes failed"
run "$VENV/bin/python" -m pip install --no-deps --only-binary :all: -r "$FIRST/$CONSTRAINTS" ||
	fail "pip install -r $CONSTRAINTS failed"
"$VENV/bin/python" -m pip check >"$RUN/pip-check.txt" 2>&1 || true
cat "$RUN/pip-check.txt" >>"$LOG"
if [ "$(grep -c . "$RUN/pip-check.txt")" -ne 1 ] || ! grep -qF "$PIP_CHECK_KNOWN" "$RUN/pip-check.txt"; then
	fail "pip check is not the one known line"
fi
pass "$("$VENV/bin/python" -m pip list --format=freeze | wc -l) packages, $(HX hermes --version 2>&1 | head -n 1)"

# ---- 4. the plugin of the tree installed first into the new Hermes home ----
step plugin-install
install_plugin "$FIRST"
pass "$HH/plugins/glasses from ${FIRST#"$RUN"/}"

# ---- 5. throwaway device and edge material, published by a signer stand-in user ----
step material
mkdir "$MAT"
dev=$(PYTHONPATH="$HH/plugins" "$VENV/bin/python" "$TOOLS/lab/lab_material.py" "$MAT" "$LANE" 2>>"$LOG") ||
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

# ---- 6. neutral config: glasses + one loopback reply channel, mock LLM, lane -> $DESK profile ----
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
reply_platform() { # a second connected platform with a home channel, so reply.channel offers one (loopback only)
	key=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n') # throwaway, this run only, never logged
	printf '%s\n' "    $REPLY_CHANNEL:" '      enabled: true' '      home_channel:' "        platform: $REPLY_CHANNEL" \
		'        chat_id: lab-home' '        name: Lab home' '      extra:' '        host: 127.0.0.1' \
		"        port: $API_PORT" "        key: $key"
}
{
	mock_model
	glasses_platform
	reply_platform
} >"$HH/config.yaml"
printf 'GLASSES_ALLOWED_USERS=%s\n' "$DEVICE_ID" >"$HH/.env"
mkdir -m 700 "$HH/glasses" # the plugin's state dir: owned by the gateway user, mode 0700 only
printf 'PROFILE-MARKER=default\nYou are the default lab profile.\n' >"$HH/SOUL.md"
run HX hermes profile create "$DESK" --no-alias --no-skills </dev/null || fail "hermes profile create $DESK"
mock_model >"$HH/profiles/$DESK/config.yaml"
printf 'PROFILE-MARKER=%s\nYou are the %s lab profile.\n' "$DESK" "$DESK" >"$HH/profiles/$DESK/SOUL.md"
pass "default + $DESK, lane $LANE, reply channel $REPLY_CHANNEL on 127.0.0.1:$API_PORT"

# ---- 7. the plugin registers with this Hermes ----
step plugin-registers
HX hermes plugins list --plain --no-bundled </dev/null >"$RUN/plugins.txt" 2>&1 || true
cat "$RUN/plugins.txt" >>"$LOG"
grep -qw 'glasses' "$RUN/plugins.txt" || fail "hermes plugins list does not show glasses"
grep -w 'glasses' "$RUN/plugins.txt" | grep -qw 'enabled' || fail "glasses is not enabled"
pass "$(grep -m 1 -w 'glasses' "$RUN/plugins.txt" | tr -s ' ' | cut -c1-80)"

# ---- 8. config check, static and live ----
step config-check
config_check
pass "static + --live"

# ---- 9. mock LLM, gateway, edge ----
step gateway-start
env -i PATH=/usr/bin:/bin setsid "$PYTHON" "$TOOLS/mock-llm/mock_llm.py" --port "$LLM_PORT" \
	</dev/null >"$RUN/mock-llm.log" 2>&1 &
PIDS="$!"
wait_for 20 curl -sf "http://127.0.0.1:$LLM_PORT/v1/models" || fail "mock LLM not up on $LLM_PORT"
start_gateway
pass "gateway pid $GW_PID, socket $SOCK, edge 127.0.0.1:$EDGE_PORT"

# ---- 10. upgrade only: state from the live tree, then the candidate's plugin in its place ----
if [ "$MODE" = upgrade ]; then
	step populate
	phone --mode populate
	pass "the live tree answered; the answer stays unacked in the outbox"
	step upgrade-swap
	stop_gateway
	for f in "$HH/glasses/outbox.sqlite" "$HH/glasses/last-seen.json" "$RUN/public/devices.json"; do
		[ -s "$f" ] || fail "state file ${f#"$RUN"/} missing after the live run"
	done
	mv "$HH/plugins/glasses" "$RUN/plugin-live"
	install_plugin "$REPO"
	pass "live plugin moved out, ${REPO#"$RUN"/} plugin in; config, outbox, last-seen, devices.json kept"
	step config-check-upgraded
	config_check
	pass "static + --live on the upgraded plugin"
	step gateway-restart
	start_gateway
	pass "gateway pid $GW_PID, edge 127.0.0.1:$EDGE_PORT"
fi

# ---- 11. fake phone: handshake, round trip, files, reply quote, reply channel ----
step phone
if [ "$MODE" = upgrade ]; then set -- --replay; else set --; fi # upgrade: the live tree's answer comes back first
phone --mode smoke "$@" --file "$AGENT_FILE" --channel "$REPLY_CHANNEL" \
	--channel-file "$HH/glasses/reply-channel.json"
pass "last-seen updated"

# ---- 12. the quoted message reached the runner (the mock LLM's request log) ----
step reply-quote-runner
grep -F 'Replying to' "$RUN/mock-llm.log" | grep -qF "lab quote $RUN_HEX" ||
	fail "no mock LLM request carries the quoted text"
pass "the agent turn carried Hermes' reply context with the quote"
