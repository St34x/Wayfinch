<!-- SPDX-License-Identifier: Apache-2.0 -->
# Lab clean install

## Purpose

Proves on a throwaway lab host that the pinned Hermes Agent, the glasses plugin and a neutral config install and work
the way a new user would set them up, from nothing, and removes everything again. Not part of `make test` (it needs
the network and `sudo -n`); the full description is in [docs/test-hermes.md](../../docs/test-hermes.md#clean-install).

## Public API

- `sh tools/lab/clean-install.sh [SRC]`: one run in a fresh sandbox `$LAB_ROOT/<run-id>/`; `SRC` is a tar of the
  repository tree or a git checkout (default: the checkout that holds the script). One `PASS <step>` line per step,
  the first `FAIL <step>: <reason>` ends the run with exit 1; the log stays in `$LAB_ROOT/logs/<run-id>.log`.
- `LAB_MODE=upgrade LAB_UPGRADE_FROM=<live tree> sh tools/lab/clean-install.sh [SRC]`: the live tree is installed
  first and leaves state (outbox, last-seen, devices.json), then `SRC`'s plugin replaces it in place, `config check`
  (static + `--live`) and the gateway run again and the smoke runs on `SRC`. Both modes run the same smoke: round
  trip, `POST /files/` + download of a `LAB_UPLOAD_BYTES` file, `msg.in.replyTo` reaching the mock LLM,
  `reply.channel.set` and its `reply-channel.json`.
- Prerequisites: Linux, `python3.14`, `git`, `curl`, `tar`, `ss`, `setsid`, `pgrep`/`pkill`, `sudo -n` (for
  `useradd`/`userdel` of the two throwaway system users) and outbound HTTPS to github.com and PyPI.
- Helpers run by the script, not meant to be run alone: `lab_material.py` (throwaway device CA, device certificate and
  token: a stand-in for the device-CA signer), `lab_edge.py` (TLS edge stand-in on 127.0.0.1: `/ws` and `/files/`)
  and `lab_phone.py` (fake phone: `--mode basic|populate|smoke`, handshake, round trips, files, reply quote and reply
  channel over the edge stand-in). The script copies them (and `../mock-llm`) from its own checkout, so an older
  tree without them can be installed.

## Invariants

- Never touches `~/.hermes` or any other Hermes home: `HOME` and `HERMES_HOME` point into the run dir.
- Listens on 127.0.0.1 only; every path, version and pin is a setting at the top of the script.
- Always tears down (processes, the two system users, the run dir), also after a failed step.
