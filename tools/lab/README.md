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
- Prerequisites: Linux, `python3.14`, `git`, `curl`, `tar`, `ss`, `setsid`, `pgrep`/`pkill`, `sudo -n` (for
  `useradd`/`userdel` of the two throwaway system users) and outbound HTTPS to github.com and PyPI.
- Helpers run by the script, not meant to be run alone: `lab_material.py` (throwaway device CA, device certificate and
  token: a stand-in for the device-CA signer), `lab_edge.py` (TLS edge stand-in on 127.0.0.1) and `lab_phone.py`
  (fake phone: handshake and one round trip over the edge stand-in).

## Invariants

- Never touches `~/.hermes` or any other Hermes home: `HOME` and `HERMES_HOME` point into the run dir.
- Listens on 127.0.0.1 only; every path, version and pin is a setting at the top of the script.
- Always tears down (processes, the two system users, the run dir), also after a failed step.
