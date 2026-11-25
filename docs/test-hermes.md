<!-- SPDX-License-Identifier: Apache-2.0 -->
# Integration test instance (pinned Hermes Agent)

`make test` needs no Hermes install: the plugin tests use fakes (the live ones are skipped without the venv below),
and `make test-hermes-harness` tests the harness scripts with a fake `hermes`. This page is for the things that do
need a real Hermes Agent:

- `tools/lab/clean-install.sh`: a clean install of Hermes, the plugin and a neutral config in a fresh sandbox, with a
  smoke check (see [Clean install](#clean-install));
- `make test-hermes-up` / `make test-hermes-down`: a real Hermes gateway with the minimal test platform
  `tools/test-hermes/glasses_min` (a WebSocket server on loopback) and the scripted mock LLM `tools/mock-llm/`;
- the live tests in `hermes-plugin/tests/test_config_check_live.py`, `test_config_check_edges.py`,
  `test_config_check_live_readonly.py`, `test_config_check_live_home_exact.py`, `test_config_check_live_names_exact.py`,
  `test_config_check_allow_all.py`, `test_config_check_live_allow_all_launch_env.py`, `test_config_check_env_secrets.py`,
  `test_config_check_live_secret_edges.py`, `test_config_check_live_timeouts_and_names_not_echoed.py`,
  `test_config_check_live_output_independent_of_env.py`, `test_config_check_names_and_masks.py`,
  `test_config_check_merge.py` and `test_config_check_env_overlay.py`
  (`config check --live` against real Hermes code; `live_readonly` and `live_home_exact` also prove the scratch home
  is unchanged by a run, `allow_all` that `allow_all_users` of a config fails the check, `env_secrets`,
  `live_secret_edges`, `live_timeouts_and_names_not_echoed` and `names_and_masks` what a `.env` value may do to the
  output, `live_output_independent_of_env` that the output is byte-identical with and without an environment value,
  `live_names_exact` that names and arguments are never echoed, `merge` that the glasses platform is merged
  as the gateway merges it, `env_overlay` that a `.env` makes the checker run no code). Without the venv below they
  are skipped, and the fakes in the same file still run.
- `hermes-plugin/tests/test_gate_served_profiles_real.py` runs the allow-all gate and the adapter's `gate_ok_async()` in the
  real Hermes venv: parked and standalone profiles are not read, a change of a served `.env` or of the served set
  shows within a second, and a switch in the administrator-managed `.env` is refused within a second and at every later
  expiry (a clean verdict is never renewed). It is skipped without the venv below.
- `hermes-plugin/tests/test_handoff_guard_live.py`, `test_handoff_guard_live_edges.py`,
  `test_handoff_guard_live_scope.py` and `test_handoff_guard_live_board.py` run the hand-off loop guard in the real
  Hermes venv (real plugin manager, real
  Kanban board, a worker env set like the dispatcher's, the real `hermes kanban notify-unsubscribe`, the terminal env
  of a worker). **A Hermes pin bump runs these four files first**, before any Hermes home is moved: the guard reads
  private Hermes names (worker variables, board and subscription reads, tool names, the hook name), and a renamed
  hook is not visible from inside the plugin. A flipped result of `test_cli_created_card_has_no_creator_chain` or of
  the fence test is reported, not edited to green. They are skipped without the venv below.
- `hermes-plugin/tests/test_gate_active_scope_real.py` installs a secret scope that holds an allow-all switch in a copied
  context of the real Hermes venv and checks that the adapter refuses that context inside the second in which a clean
  context was accepted (the verdict key holds the caller's active scope). It is skipped without the venv below.
- `hermes-plugin/tests/test_inbound_pinned_hermes.py` runs the real adapter's inbound path in the real Hermes venv: a
  `msg.in` becomes the pinned `MessageEvent(TEXT)` with the device id as `user_id` and the profile of
  `gateway.profile_routes` on its source, a lane routed to a profile that is not served gets `lane_unrouted`, and
  the gateway's own user check admits the source with `GLASSES_ALLOWED_USERS=<deviceId>` and refuses it with another
  id or with the list empty or unset. It also checks that the clone is at `HERMES_REF`. It is skipped without the venv
  below.
- `hermes-plugin/tests/test_inbound_gateway_control_pinned.py` sends `/approve always`, `/yolo`, `yes`, `always`,
  `session` and `approve` as `msg.in` text through the real adapter and the pinned base `handle_message` while the
  session is busy and a dangerous-command approval is pending: none is a gateway command or resolves the approval (the
  same event with `allow_gateway_control=True` does, as a control). It is skipped without the venv below.
- `hermes-plugin/tests/test_inbound_gateway_control_strings_pinned.py` sends more texts as `msg.in` (`restart gateway`,
  `/stop`, `/new`, `/update`, `/model --global ...`, odd spellings of `/approve`) through the real adapter and the
  pinned base `handle_message` on an idle session: the message handler gets the text unchanged and no command, while
  the same event with `allow_gateway_control=True` is rewritten or parsed as a command. It is skipped without the venv
  below.

`make test-hermes-up` / `make test-hermes-down` are not part of `make test`: they need the pinned venv and run a real
gateway. The live tests are part of `make test`: it runs the whole plugin suite (`test-plugin`), so they run when `.local/venv314`
exists in the checkout (or in the main checkout of a worktree) and are skipped otherwise. Both stay away from any
Hermes install you use: every `hermes` call runs with a clean environment (`env -i`), `HOME` and `HERMES_HOME` point
into the scratch directory, and all ports are on `127.0.0.1`.

What `config check --live` does with environment references: it does not evaluate them. A field of `config.yaml`
that holds `${VAR}` or `${env:VAR}` is detected from the raw text of the file, never from the value of the variable;
the check prints one fixed line for it (`<field>: uses an environment reference, not checked`, a warning) and skips
every check that depends on the field, so stdout, stderr and the exit status are the same for any value of the
variable. Otherwise a reader who can edit `config.yaml` could learn whether a secret equals a text of their choice
(a tool set compared with another, a route `chat_id` with a lane name). The fields, per routed profile:
`platform_toolsets` (with the other keys that decide a tool set: `toolsets`, `agent.disabled_toolsets`,
`context.engine`, `known_*_toolsets`, `mcp_servers.<name>.enabled`), `stt.provider`, `stt.language`
(`stt.language`, `stt.<provider>.language`, `language_code`), `agent.clarify_timeout` and `approvals.timeout`; for the
gateway: `gateway.profile_routes` and `gateway.multiplex_profiles`, whose reference leaves no lane and no profile
checked. A reference in `allow_all_users` is an error line, not a skip: a grant to every sender cannot be ruled out.
Nothing is masked, and a route to a profile this gateway does not serve is shown as one fixed placeholder (the line
still names the lane; the exit status is 1). A served profile is named, a tool name only when it is in Hermes' toolset
table (any other is counted), a gate line only in its known shape. Not references, so still read as Hermes reads them:
`HERMES_LOCAL_STT_LANGUAGE` and the allow-all variables of the environment and of the `.env` files, whose effect (a
language hint of `en` or not, a gate that passes or fails) is what the check reports. A reference inside the managed
overlay of Hermes (pinned by an administrator, not written in the `config.yaml` being checked) is still expanded.

## One-time setup

Requirements: git, network access, and **Python 3.14** for the Hermes venv (every core dependency of the pinned Hermes
is marked `python_version >= '3.14'`; on an older Python the install succeeds but nothing runs, see
[troubleshooting](troubleshooting/test-hermes-venv-no-module-ruamel.md)). From the repository root:

```sh
C=$PWD/tools/test-hermes/constraints-bf0203a.txt   # absolute: the commands below run in .local (or another root)
mkdir -p .local && cd .local
git init -q hermes-agent
git -C hermes-agent fetch --depth 1 --no-tags https://github.com/NousResearch/hermes-agent.git bf0203a794a07aac3ff764972ab9087baa4e4f4e
git -C hermes-agent checkout -q FETCH_HEAD
python3.14 -m venv venv314
venv314/bin/python -m pip install --no-deps -e ./hermes-agent
venv314/bin/python -m pip install --no-deps -r "$C"   # every package, extras [messaging,mcp] and PyYAML included
venv314/bin/python -m pip check   # exactly one line: browser-harness 0.1.13 has requirement pillow==12.3.0, ...
cd ..
```

- The commit is the Hermes version this repository is tested against. `setup_home.sh` refuses a clone at another
  commit (`HERMES_REF`, default `bf0203a794`, Hermes 0.22.5). Moving to a newer Hermes is its own change (see
  [Moving the pin](#moving-the-pin)).
- `$C` is an absolute path, so the recipe works from any root: to build in a scratch root outside the repository
  (`TEST_HERMES_LOCAL`, see Settings) replace `.local` by that directory and leave `$C` as it is.
- The constraints file `$C` holds the core requirements and two extras: `[messaging]` provides `aiohttp` (the test platform's WebSocket
  server); `[mcp]` provides `jsonschema` (plugin config validation). `PyYAML` is needed by `config check --live` and
  comes with neither extra ([troubleshooting](troubleshooting/test-hermes-venv-pyyaml-missing.md)); it is in the list too.
- `tools/test-hermes/constraints-bf0203a.txt` fixes every package version of the venv (a `pip freeze` of the
  reference venv at this pin, without the editable Hermes; 98 packages), so the venv is the same on every host.
  Versions only, no hashes: it is a test fixture, not shipped, and not the dev venv (`make venv`, which is hash-pinned).
  No make target builds this venv; the recipe above is the only place that installs it.
- Why `--no-deps` and the whole file as `-r`: at this pin Hermes pins `Pillow==13.0.0` while its own dependency
  `browser-harness==0.1.13` pins `pillow==12.3.0`. Upstream resolves that with an override in `[tool.uv]` of
  `pyproject.toml` (`override-dependencies`), which pip does not read, so a one-shot `pip install -e ".[messaging,mcp]"`
  (with or without `-c`) stops on that conflict and installs nothing. Installing the frozen list without resolution gives the
  reference venv; `pip check` then reports exactly that one mismatch and nothing else. Without a full list, pip would
  also resolve the transitive dependencies on the install date (fastapi 0.143.3 on one host, 0.148.0 on another, seen
  at an earlier pin).

## Run

```sh
make test-hermes-up      # test home + mock LLM (background) + gateway (foreground); Ctrl-C stops the gateway
make test-hermes-down    # from a second shell: stops the gateway and the mock LLM via their pid files
mkdir -p .local/pytest-tmp && .local/venv-dev/bin/python -m pytest --basetemp=.local/pytest-tmp/manual \
    hermes-plugin/tests/test_config_check_live.py -q -rs
```

`test-hermes-up` builds the test home `.local/hh` (a default profile and the test profiles `alpha` and `beta`, each
answering through the mock LLM), starts the mock LLM on port 18080 and runs the gateway with the test platform on
port 18700. When `test-hermes-down` stops the gateway, `make test-hermes-up` ends with `Error 1`: the gateway exits
with code 1 on a signal, which is expected. The live tests find `.local/venv314` on their own.

## Settings

Environment or `make` command-line variables, read by `mk/test-hermes.mk` and the scripts in `tools/test-hermes/`:

| Variable | Default | Meaning |
|---|---|---|
| `TEST_HERMES_LOCAL` | `<repo>/.local` | Scratch root: the clone `hermes-agent/`, the test home `hh/`, `fakehome/`, pid and log files |
| `TEST_HERMES_VENV` | `$TEST_HERMES_LOCAL/venv314` | Venv holding the pinned Hermes (also used by the live tests) |
| `HERMES_REF` | `bf0203a794` | Commit the clone in `$TEST_HERMES_LOCAL/hermes-agent` must be at |
| `TEST_LLM_PORT` | `18080` | Loopback port of the mock LLM |
| `TEST_GATEWAY_PORT` | `18700` | Loopback port of the test platform |
| `TEST_PROFILES` | `alpha beta` | Test profiles; the first is the default lane |

The mock LLM runs as `/usr/bin/python3` with a clean environment. It needs only the standard library (any Python
3.11 or newer), but the path is fixed in `mk/test-hermes.mk`; on a system without `/usr/bin/python3`, start it by hand
or adjust that line locally.

Example with a scratch root outside the repository and other ports:
`make test-hermes-up TEST_HERMES_LOCAL=/tmp/th TEST_HERMES_VENV=/tmp/th/venv TEST_LLM_PORT=18091 TEST_GATEWAY_PORT=18791`
(the clone must then be in `/tmp/th/hermes-agent`). Stop it with the same root and mock LLM port:
`make test-hermes-down TEST_HERMES_LOCAL=/tmp/th TEST_LLM_PORT=18091`. A plain `make test-hermes-down` looks for the
pid files in the default root, prints "nothing to stop" and leaves this gateway and mock LLM running.

## Clean install

`tools/lab/clean-install.sh` proves that the pinned Hermes, the glasses plugin and a neutral config install and work
the way a new user would set them up, from nothing: every run makes a fresh sandbox `$LAB_ROOT/<run-id>/` (never
reused), installs, runs a smoke check over loopback and removes everything again. Not part of `make test`: it needs
outbound HTTPS to github.com and PyPI, Python 3.14, `sudo -n` for two throwaway system users (`useradd`, `userdel`)
and the tools `git`, `curl`, `tar`, `ss`, `setsid` and `pgrep`/`pkill` (the preflight checks `git`, `curl`, `tar`,
`ss`, `sudo` and Python and stops with a `missing tool` line). Run it on a lab host
(never on a host that runs a Hermes you use; it does not touch `~/.hermes`, but it adds and removes system users):

```sh
sh tools/lab/clean-install.sh            # from a checkout: installs `git archive HEAD` of it
sh tools/lab/clean-install.sh tree.tar   # or from a tar of the repository tree
LAB_MODE=upgrade LAB_UPGRADE_FROM=live.tar sh tools/lab/clean-install.sh candidate.tar   # upgrade over a live tree
```

The lab helpers (`lab_material.py`, `lab_edge.py`, `lab_phone.py`) and the mock LLM are copied from the checkout that
holds the script (`LAB_TOOLS_SRC`), not from the installed tree, so one checkout of the script can test older trees.
In the upgrade mode the live tree is installed first (its venv list, its plugin) and runs the `populate` phone
session, then its plugin is replaced in place by the candidate's; config, `outbox.sqlite`, `last-seen.json` and
`devices.json` stay. The Hermes venv is the live tree's (a plugin upgrade does not rebuild Hermes' venv).

Steps, one `PASS <step>` line each; the first `FAIL <step>: <reason>` ends the run with exit 1:

1. `preflight` — tools, free ports, a run dir that does not exist yet; `source` — the tree(s) unpacked into the run
   dir, the lab helpers copied, the smoke's random file (`LAB_UPLOAD_BYTES`) made.
2. `hermes-fetch` — the pinned commit (`HERMES_COMMIT`, the pin of this page) from GitHub, checked with `rev-parse`.
3. `venv` — the recipe of [One-time setup](#one-time-setup) with an empty pip cache, `--only-binary :all:` for the
   frozen list, and `pip check` = exactly the one known line.
4. `plugin-install` — `hermes-plugin/glasses` copied to `$HERMES_HOME/plugins/glasses`; `plugin-registers` —
   `hermes plugins list` shows it enabled (`plugins.enabled: [glasses]`).
5. `material` — `lab_material.py` makes a new device CA, a device certificate and token (registered with the plugin's
   own registry writer) and a loopback edge certificate; `devices.json` and `device-ca.pem` are published into
   `signer.public_dir` owned by a throwaway signer user, mode 0640. The real signer is a separate service, not in this
   repository; this is a stand-in for the test only.
6. `config` — the default profile carries the glasses platform (long answers to `app`) and one loopback reply channel
   (`LAB_REPLY_CHANNEL`, Hermes' `api_server` on `127.0.0.1:LAB_API_PORT` with a throwaway key and a home channel, so
   `reply.channel` offers a second channel; no messaging platform), the lane is routed to a second profile
   (`LAB_PROFILE`, `desk`), both answer through the mock LLM;
   `config-check` — `glasses.admin config check`, static and `--live`, both with exit 0.
7. `gateway-start` — mock LLM, `hermes gateway run`, then `lab_edge.py` as the throwaway edge user: TLS with client
   certificates on `127.0.0.1:LAB_EDGE_PORT`, forwarding the verified certificate as `X-Client-Cert` to `edge.socket`
   (a plain `/files/` request goes upstream with `Connection: close`: one request per connection).
8. Upgrade mode only: `populate` — `lab_phone.py --mode populate` on the live tree (`hello` level 1, one round trip,
   no `ack`); `upgrade-swap` — gateway and edge stopped, the state files checked, the live plugin moved out and the
   candidate's copied in; `config-check-upgraded` — static and `--live` again; `gateway-restart`.
9. `phone` — `lab_phone.py --mode smoke`: upgrade with the device certificate and token, `hello` (level 5) ->
   `welcome` (device id, lane); in the upgrade mode first the live tree's unacked answer replayed from the outbox;
   one `msg.in` -> the `msg.out` of the routed profile (`MOCK[desk] ...`); `POST /files/` of the random file (`201`
   with its size and sha256) and a `msg.in` with that `fileId`; a `msg.in` `MEDIA:<the same file>` (the mock LLM
   echoes it, so Hermes sends the file) -> `msg.out.file` -> `GET /files/<fileId>` with the same sha256; a `msg.in`
   with `replyTo` (the answer echoes the quote); `reply.channel.set` of `LAB_REPLY_CHANNEL` -> the pushed
   `reply.channel` names it and `reply-channel.json` is a 0600 file with exactly one key; `ack`; `last-seen.json`
   lists the device. A Hermes notice before an answer (the home-channel hint) is printed as a `NOTE` line.
   `reply-quote-runner` — a request in the mock LLM's log carries Hermes' `[Replying to ...]` context with the quote.
10. `teardown` (always, also after a FAIL) — process groups stopped, both users removed, the run dir deleted; the log
   `$LAB_ROOT/logs/<run-id>.log` keeps every command's output and the tails of the gateway and Hermes logs.

| Variable | Default | Meaning |
|---|---|---|
| `LAB_ROOT` | `$HOME/lab` | Parent of the run dirs and of `logs/` |
| `LAB_MODE`, `LAB_UPGRADE_FROM` | `fresh`, empty | `upgrade`: install the tree `LAB_UPGRADE_FROM` (tar or checkout) first, then upgrade it to `SRC` |
| `LAB_TOOLS_SRC` | the script's directory | Where `lab_*.py` come from (the mock LLM from `../mock-llm` beside it) |
| `HERMES_URL`, `HERMES_COMMIT` | upstream, `bf0203a794...` | Where and which Hermes commit to fetch |
| `CONSTRAINTS`, `PIP_CHECK_KNOWN` | `tools/test-hermes/constraints-bf0203a.txt`, the browser-harness line | Frozen list and the one accepted `pip check` line |
| `PYTHON` | `python3.14` | Interpreter of the venv, the mock LLM and the edge stand-in |
| `LAB_LLM_PORT`, `LAB_EDGE_PORT`, `LAB_API_PORT` | `18180`, `18743`, `18642` | Loopback ports of the mock LLM, the edge stand-in and the reply channel platform |
| `LAB_REPLY_CHANNEL` | `api_server` | The platform configured beside glasses with a home channel (one that connects on loopback with `extra.key/host/port`) |
| `LAB_UPLOAD_BYTES` | `3145728` (3 MiB) | Size of the smoke's file for `POST /files/` and the download |
| `LAB_LANE`, `LAB_PROFILE` | `assistant`, `desk` | The lane and the profile it is routed to |
| `LAB_START_TIMEOUT_S`, `LAB_REPLY_TIMEOUT_S` | `120`, `180` | Wait for `edge.socket`, wait for the answer |
| `LAB_EDGE_USER`, `LAB_SIGNER_USER` | `glab-e-<hex>`, `glab-s-<hex>` | Throwaway system users made and removed per run |

The venv is version-pinned, not hash-pinned (see [One-time setup](#one-time-setup)); every package is downloaded on
each run. No secret is used: the LLM is the loopback mock, the token goes from a file of the run dir to a header, and
every key is new on every run.

## Moving the pin

The pin is bumped by its own change (T1.217: `a4648c5f58`, 0.21.4, to `d923a5eb48`, 0.22.2; last, T1.322:
`d923a5eb48` to `bf0203a794`, 0.22.5). Steps:

1. Build the new clone and venv next to the old ones (`hermes-agent-<short>`, `venv314-<short>`) with the clone steps of
   the recipe above (new directory names, new commit) but **not** its last install line: the old frozen list (`-r "$C"`) is
   the old pin's versions and must not be installed next to the new Hermes. Read the new `pyproject.toml` first
   (`requires-python`, extras, `[tool.uv] override-dependencies`). Keep the old pair until the suite is green.
   1. Fresh resolve, no old constraints: `pip install -e "./hermes-agent-<short>[messaging,mcp]"`, then `pip install PyYAML`,
      with the new venv's `bin/python -m pip`. If this succeeds, go to (3).
   2. If it stops on a conflict because two packages pin one dependency differently (0.22.5: `Pillow==13.0.0` in Hermes,
      `pillow==12.3.0` in `browser-harness==0.1.13`; upstream settles it with an entry of `[tool.uv] override-dependencies`,
      which pip ignores), build in steps and keep the upstream winner. `<loser>` is the package that holds the losing pin
      (0.22.5: `browser-harness`, version `0.1.13`); its other requirements (0.22.5: `cdp-use==1.4.5`, `fetch-use==0.4.0`) are
      the `Requires-Dist` lines of its `METADATA` after the `--no-deps` install. Apply **every** `override-dependencies`
      entry of the new Hermes, not only the one that conflicted (at 0.22.5: `pynacl`, `cryptography`, `Pillow`, and a
      `spacy-curated-transformers` marker entry that excludes a package). Run from `.local`, with `V=venv314-<short>/bin/python`:

      ```sh
      $V -m pip install --no-deps -e ./hermes-agent-<short>
      $V reqs.py hermes-agent-<short>/pyproject.toml <loser> > req-<short>.txt   # reqs.py: the script below
      $V -m pip install -r req-<short>.txt                       # core + [messaging] + [mcp] without <loser>, markers kept
      $V -m pip install --no-deps <loser>==<version>
      $V -m pip install <its other requirements, from METADATA>
      $V -m pip install PyYAML
      ```

      `reqs.py` is not in the repository: save the script below as `.local/reqs.py` (it needs `tomllib`, Python 3.11 or newer:
      run it with the dev venv's Python if the new venv does not have it yet) or read the lists by hand. This is the same logic as the script that
      was run once on the 0.22.5 `pyproject.toml`:

      ```python
      import sys, tomllib
      p = tomllib.load(open(sys.argv[1], "rb"))["project"]
      for r in p["dependencies"] + p["optional-dependencies"]["messaging"] + p["optional-dependencies"]["mcp"]:
          if not r.lower().replace("_", "-").startswith(sys.argv[2]):
              print(r)
      ```
   3. `pip check` must list only the known mismatch (0.22.5: one line, `browser-harness 0.1.13 has requirement
      pillow==12.3.0`). Then freeze the new venv into the new constraints file:
      `$V -m pip freeze --exclude-editable --disable-pip-version-check > ../tools/test-hermes/constraints-<short>.txt`, then
      put the header comments back (name the mismatch and the steps used) and `git rm` the old file; point the recipe above at the
      new one. Prove it: build a scratch venv with the recipe (`--no-deps -e`, `--no-deps -r` of the new file) and compare its
      `pip freeze` and `pip check` with the reference venv.

   These steps (2) were reconstructed in T1.322 from the build log of 2026-10-25 (the NOTE in the header of
   `constraints-bf0203a.txt`: `--no-deps -e`, the requirements minus `browser-harness`, `--no-deps browser-harness==0.1.13`,
   then `cdp-use==1.4.5 fetch-use==0.4.0`, then `PyYAML==6.0.3`) and are **not re-run**. Only the extraction was run once on
   the 0.22.5 `pyproject.toml`: 55 lines, which is 56 direct requirements minus `browser-harness`. Expect to adjust a step the
   first time a bump uses it.
2. Move the commit everywhere: `HERMES_REF` in `tools/test-hermes/setup_home.sh`, the fetch recipe and the table here, and every
   `pinned <hash>` comment (`git grep -n <old short hash>` outside `docs/troubleshooting/`). The "Verified on ... `<old>`"
   lines of the troubleshooting entries are dated facts and stay.
3. Re-check every `file:line` citation of the Hermes source in `hermes-plugin/` against the new tree (the lines move even when the
   code does not) and the field sets that mirror a Hermes table (`PLATFORM_ENTRY_FIELDS`, `HERMES_TOP_LEVEL`). Also re-read
   where the new Hermes runs a turn of a plugin platform: at `bf0203a794` only `LOCAL` sessions go to a managed worker
   subprocess (`gateway/session_policy.py` `policy_for_source`, `gateway/session_managed_worker.py` `managed_policy`), so the
   adapter, its state directory and its socket stay in the gateway process. A Hermes that moves platform turns into workers
   (possibly under another uid) changes which process needs access to them.
4. Run the live tests against the new pair first (`TEST_HERMES_LOCAL=<root>` with the clone at `<root>/hermes-agent` and
   `TEST_HERMES_VENV`, or a worktree whose `.local/hermes-agent` and `.local/venv314` are symlinks to the new pair):
   `hermes-plugin/tests/test_config_check_live.py`, `make test-hermes-harness`, then the full `make test`. Each drift
   found is a finding.
5. At merge time, do on every machine that runs the tests three things, in this order:
   1. Build the new pair next to the old one, with the recipe above and the committed constraints file, under its final
      names `.local/hermes-agent-<new>` and `.local/venv314-<new>` (the venv holds absolute paths of its own directory and of
      the editable clone, shebangs and `direct_url.json`, so it cannot be renamed afterwards).
   2. Swap with the script, not by hand: `sh tools/test-hermes/swap-pin.sh swap <new> <old>`, while holding every lock that
      serialises the test runs of the host (all slots of a runner that has several: a run in the other slot would read a
      half-swapped pair) and with no run in progress. The script works in one directory (`TEST_HERMES_LOCAL`, default
      `.local`) and changes `hermes-agent` and `venv314` into links to the new pair, each with an atomic rename. It checks
      first, and changes nothing when the new pair is missing or incomplete, when the two names are not both plain directories
      or both links of the same pin, or when a name is odd. The first time on a host both names are plain directories and
      `<old>` is the short name they are kept under (`hermes-agent-<old>`, `venv314-<old>`); later they are links, and the next
      swap is the same command without `<old>`. `sh tools/test-hermes/swap-pin.sh -n swap ...` only prints the plan. It prints what it did and the command to undo it.
   3. Undo, if needed, with `sh tools/test-hermes/swap-pin.sh rollback` under the same locks: the links go back to the pair
      the last swap replaced (a second rollback swaps again). Nothing may be run from a venv that the links do not point at:
      the editable install of the old venv names `.local/hermes-agent`, which after the swap is the new clone.

   A worktree whose `.local/hermes-agent` and `.local/venv314` are symlinks to the checkout's follows the swap. After the
   swap no host can run a commit from before the bump (the old venv is not usable and the old `setup_home.sh` refuses the new
   clone): every open branch merges `main` before its next full run.
