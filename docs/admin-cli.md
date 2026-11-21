<!-- SPDX-License-Identifier: Apache-2.0 -->
# Admin CLI (`glasses-admin`)

The operator CLI of the `glasses` plugin. This page lists what the code does **today**; the design around it is in
[architecture.md](architecture.md) (§1 and §4). The CLI reference is hand-written until the planned generated one
lands ([ENGINEERING.md §10](../ENGINEERING.md#10-gates)); `--help` of every command is authoritative.

Run it with the Python of the Hermes venv and the plugin directory on the module path:
`python -m glasses.admin <command> ...` (the program name in `--help` is `glasses-admin`). Every command that reads a
config takes `--config FILE` (default `$HERMES_HOME/config.yaml`) and `--hermes-home DIR` (default `$HERMES_HOME`, else
`~/.hermes`). The signer commands (`crl`, `revoke`) and `list` print fixed texts: no traceback and no answer text of the signer or the plugin.
A value that contains `://` in `--config`, `--hermes-home`, `$HERMES_HOME` or `$HOME` is refused with exit 2 and one line
(`error: $HOME: not a local path ...`) that names the source, never the value; `$HOME` is tested only when it supplies
the default home, that is when neither `--hermes-home` nor a non-empty `$HERMES_HOME` does.
The `--config` file (or `$HERMES_HOME/config.yaml`) is opened without blocking and must be a regular file of at most
1 MiB (`CONFIG_CAP`); a FIFO, a directory or a device is `error: <path>: not a regular file` and a bigger file is
`error: <path>: larger than 1 MiB`, both exit 2 and neither shows file content. A symlink to a regular file is followed.
`config check --live` reads the launch home's `config.yaml` and that of every routed profile the same way.

- The default profile's `config.yaml` (the Hermes root's, when it is read) gives the one line
  `error: hermes: <path>: not a regular file` (or `larger than 1 MiB`), exit 1.
- Hermes' `profiles_to_serve` opens every named profile's `config.yaml` with a blocking `open()`. Hermes'
  `read_gateway_config` opens the launch home's `gateway.json` the same way and reads it whole. Before it calls them,
  `--live` checks (stat) each of those files and refuses the first one that is not a regular file of at most 1 MiB.
- The files checked are `<root>/profiles/<name>/config.yaml` for the profiles Hermes itself would list (a valid id and
  an identity marker file, not deleted) and `<launch home>/gateway.json`. `<root>` is the Hermes root, also when
  `--hermes-home` is a named profile.
- The line is `error: hermes: <path>: not a regular file (FIFO)` or `larger than 1 MiB`, exit 1. Hermes is not called (`hermes_cli.config` and `gateway.*` are not imported),
  and there is one error line, a FIFO included. The kind in brackets can also be `socket`, `directory`,
  `character device` or `block device`. A symlink is judged by its target, so a link to `/dev/zero` is a
  `character device`.
- This kind form is what a **named profile's** `config.yaml` and the `gateway.json` get. The plain form is the default
  profile's.
- The launch home's own `config.yaml` gets the exit 2 form above only when it is the `--config` file, which is the
  default. With an explicit `--config` it is read as a plain `error: hermes: <path>: ...` line, exit 1. When the launch
  home is a named profile, the guard checks it (stat) first, in the kind form.
- An absent file or a dangling symlink is skipped, as Hermes skips it.
- Not checked because Hermes never opens it on this path (T1.332, one test row per kind): the identity marker of a
  profile, its tombstone and `gateway.parked` (stat only), `profiles/` when it is not a directory (no profiles), and
  the Hermes root's `config.yaml` when the root is not the launch home and no lane routes to the default profile. A
  `.env` that is not a regular file of at most 1 MiB (a link included) is an `allow-all gate` error line.
- The managed-scope files `config.yaml` and `.env` in `$HERMES_MANAGED_DIR` (else `/etc/hermes`; Hermes' own
  `get_managed_dir()` decides) get the same stat guard, in the kind form, before `hermes_cli.config` and `gateway.*` are
  imported: Hermes reads them while it imports `hermes_cli.config` (the guard itself imports only light Hermes modules
  that open no file). The directory is normally admin-owned (`/etc/hermes`; `$HERMES_MANAGED_DIR` can name any
  directory) and outside every Hermes home. Absent files are skipped.
- The check refuses a special profile `config.yaml` whether or not the gateway serves or routes that profile (it cannot
  know which profiles Hermes will open): a never-served profile fails the check too.
- The Hermes root's `config.yaml` is not stat'ed as a profile file. Hermes opens it only when the root is the launch
  home, and then it is the launch home's `config.yaml`, which our bounded read has already accepted before Hermes is
  called (`profiles_to_serve` only tests the parked marker of the root). When the root is not the launch home, no
  Hermes call of the check opens it.

Known limit (T1.328): the stat and Hermes' later open are two steps, so a process of the same user that swaps a
good `config.yaml` (or `gateway.json`) for a FIFO between them can still block the check; the check is read-only and that process
already has this user's rights.
A path in a message is escaped (T1.330): a backslash is doubled and every character Python's `str.isprintable` refuses
shows as `\xNN` (up to U+00FF), `\uNNNN` (up to U+FFFF) or `\UNNNNNNNN`, in lower-case hex. That covers C0 (newline,
carriage return, ESC), DEL, C1, U+2028/U+2029, all bidi controls including U+061C, format characters such as U+200B,
non-ASCII spaces such as U+00A0, tag characters and lone surrogates; a byte of the path that is not UTF-8 shows as
`\udcNN` (`surrogateescape`). Two different paths without `@` or `://` give two different strings, but not always two
different screens: a printable character that draws nothing or looks like another one (U+3164 HANGUL FILLER, a
combining mark, a Cyrillic letter shaped like a Latin one) is printed as is. A path with `@` or `://` is still hidden as
a whole (checked on the raw text first), so every such path shows the same mask text.
Output integrity of the CLI (T1.331): the usage error text of argparse (`unrecognized arguments: ...`) is escaped token by
token the same way, and a token with `@` or `://` is masked (word by word: an argument that itself holds a space is
judged per word, so the part before the space is printed if it holds neither); `glasses.state_dir` is masked on the raw
config string
(`Path` would have collapsed the `//` of a URL); the name of an `ImportError` or `AttributeError` raised inside Hermes
is escaped; stdout and stderr replace a character their encoding lacks (`PYTHONIOENCODING=ascii`) with a backslash
escape (`\xNN` up to U+00FF, `\uNNNN` or `\UNNNNNNNN` above), never a traceback. `config check --live` refuses (exit 2,
one line, nothing read, no Hermes import) a Hermes home whose text ends in whitespace (a space, U+2028, U+0085) or
contains `$NAME` (`NAME` = ASCII letters, digits and `_`) or `${...}` with any text up to a closing brace (an
environment name can hold other characters, so `${a b}` and `${}` are refused too; the pattern of
`posixpath.expandvars`). The test is on the text alone: it refuses whether or not the variable is set, in this process
or in the home's `.env`. Pinned Hermes strips and expands `HERMES_HOME`, so it would read another install than the one
named. A `$` followed by nothing of that kind (`hx$`, `$-x`, `${NAME` without a closing brace) is not refused.

| Command | What it does | Exit status |
|---|---|---|
| `config check [--live]` | Validates `gateway.platforms.glasses` the way the gateway merges and validates it, plus the allow-all gate; one line per problem and a summary. `--live` also checks the host and the routed Hermes profiles (state dir, `bridge_port` free on 127.0.0.1, `public_url` DNS, lane routes, STT, tool set, clarify and approval timeouts). Per routed profile: `platform_toolsets.glasses` must equal the profile's `platform_toolsets.api_server` list (resolved the way Hermes resolves it; any difference, in either direction, is an error that names the tools; an `api_server` list that is not set is an error that names it, with no fallback to the `telegram` list); `approvals.timeout` must be positive (error otherwise), and a warning (no number shown) when the glasses setting `approval_ttl_s` is longer than it (Hermes would deny before the card on the phone expires); `agent.clarify_timeout` above 0 is a warning only (the key is profile-wide and Hermes has no per-platform clarify timeout; 0 or less never expires). `--live` imports Hermes under a throwaway home and writes nothing into the Hermes home | 0 no errors (warnings allowed), 1 errors, 2 cannot check (unreadable file (missing, not a regular file, larger than 1 MiB), missing module, `--live` on a home the effective user does not own, `--live` on a home whose text Hermes would change (whitespace at its end, `$NAME` or `${...}`; see above), a `://` in `--config`, `--hermes-home`, `$HERMES_HOME` or the `$HOME` that supplies the default home) |
| `crl` | Asks the device-CA signer (`signer.socket`, `signer.user`) to generate and publish the device CRL; prints one line per CA. The plugin holds no CA key and signs nothing | 0 published, 1 signer call failed or refused (or the config has errors), 2 unreadable config (missing, not a regular file, larger than 1 MiB), a `://` in `--config`, `--hermes-home`, `$HERMES_HOME` or the `$HOME` that supplies the default home, a `signer.*` key not set, a module missing |
| `crl --check` | Checks the CA and CRL files the signer publishes in `signer.public_dir` (needs `cryptography`): CRL expiry and rollback (record `crl-seen.json` in the state dir), CA validity. Warns 14 days before a CRL and 180 days before a CA expires. Never reads the proxy's copy | 0 clean, 1 errors, 3 warnings only, 2 as for `crl` |
| `revoke DEVICE_ID` | `DEVICE_ID` is 16 lower-case hex. Asks the signer's `revoke` op to write the tombstone and the CRL, then asks the running plugin over `$state_dir/admin.sock` for the live cut. A plugin that cut the session but could not write its deny record answers `not_persisted`: the command says so and exits 1; running it again retries the write. A signer that does not know the device, or fails, still gets the plugin leg asked, and the exit is then 1. A config with errors stops it before both steps. Writes no file | 0 signer and plugin confirmed, 1 a leg not confirmed or the config has errors, 2 bad device id, unreadable config (missing, not a regular file, larger than 1 MiB), a `://` in `--config`, `--hermes-home`, `$HERMES_HOME` or the `$HOME` that supplies the default home, missing module, usage error |
| `list` | Prints the devices of the signer-published `devices.json` (read through the T1.179 read-only reader: owner = the signer user, mode 0640 or stricter, regular file, no symlink), with `$state_dir/last-seen.json` and the deny overlay `$state_dir/revoked-local.json`. **Run it as the plugin's own user:** the two state files must be owned by the effective user and `devices.json` must be readable by it (member of the signer's group); as another user (root, your own login) it exits 1 with a `RegistryPermissionError` line, which means "not readable as this user", not "corrupt". One header line, one line per device in registry order, columns separated by two spaces: device id, state (`active`, `revoked`, `revoked-local`), last seen (`YYYY-MM-DD HH:MM` UTC or `never`), created (`YYYY-MM-DD`), lanes (comma-separated, `-` for none), name (escaped: a backslash and every non-printable character become `\xNN`, `\uNNNN` or `\UNNNNNNNN`). Last line: `<n> device(s), <m> active and never seen`, plus ` - revoke any you do not recognise` when m > 0. Never prints a token, `tokenSha256`, a fingerprint, a path or file content; no `--json`. Writes no file | 0 printed (also with no devices), 1 a file refused (one fixed line naming the file and the error type, no device line): `devices.json` missing (`RegistryMissingError`: the signer has not published it), `devices.json`, `revoked-local.json` or `last-seen.json` not readable as this user or with a wrong owner or mode or a symlink (`RegistryPermissionError`), or malformed, too large or not a regular file (`RegistryCorruptError`; for `last-seen.json` the line adds that the plugin replaces it at the next device login); also a config with errors, or a `signer.user` the reader refuses; 2 unreadable config (missing, not a regular file, larger than 1 MiB), a `://` in `--config`, `--hermes-home`, `$HERMES_HOME` or the `$HOME` that supplies the default home, `signer.public_dir` or `signer.user` not set (the line names the key), missing module, usage error |

`--live` and the other options of `config check` are described in the module docstring of `hermes-plugin/glasses/admin.py`;
what `--live` may print of a `.env` or of the environment, and its known limits, are in
[test-hermes.md](test-hermes.md). The settings the commands read are in the
[configuration reference](reference/config.md) (`signer.*`, `state_dir`).

## Live cut (`revoke`, T1.63a)

The running plugin serves `$state_dir/admin.sock` (0600, own user only). On `revoke` it closes the device's open
session with `4403` within one second, writes the deny overlay `revoked-local.json` and refuses every reconnect with
`403 device_revoked`; a tombstone the signer writes cuts a live session within about a second without the socket (the
stat poll of `devices.json`). An id the plugin does not hold is answered with zero counts. The device's outbox rows
are purged when `devices.json` lists it as revoked (the same stat poll) and at its first refused reconnect. A failed
overlay write is retried by the plugin itself: it raises one alert (`overlay_write_failed`, by default one WARNING
line) and writes the record again after 1 s, 5 s, 30 s, then every 60 s until it persists, with no further `revoke`;
a later revoke of the same device also retries it, and when the write itself failed (not the read of `devices.json`
before it) a later revoke of any other device the plugin holds also writes it. A retry still pending when the
plugin stops is dropped and its device id named in one WARNING line (`shutdown drops the overlay retry`): run
`revoke` again for it after the restart.

A bad `devices.json` (missing, unreadable, malformed, not owned by the signer user, or a mode wider than `0640`; also a
signer directory that turns group- or other-writable, is handed to the plugin user, or no longer lets the plugin
user read or search it, while the file itself is untouched: the plugin records the directory's mode, owner uid and
ctime, so any change of them triggers one extra read of the file; a change that takes away the plugin user's right
to read or search the directory makes that read fail closed, while any other change, such as an owner of root or
of another user or a narrower mode that still lets the plugin user read and search it, reads fine and cuts nothing;
the directory's parents are not watched) cuts
every live session with `1001 going_away`, never `4403` (the phone reconnects with its backoff and wipes nothing), and
raises one alert (`registry_bad`) per episode; while the file stays bad every upgrade is refused `503` with
`Retry-After: 5` (the phone backs off and reconnects by itself, no re-enrol tap) and
a session that completes its upgrade meanwhile is closed `1001` at once. The next valid read ends the episode
(`registry_restored`): devices authenticate again, the deny overlay applied (a device in `revoked-local.json` is still
`403`). A device revoked while the file is bad was already closed `1001` by the cut (the answer counts
`sessions_closed` 0), but the revocation is kept in the running process and its next upgrade after the file is valid
gets the marked `403`; across a restart during the episode it holds only once its overlay record was written or the
signer recorded it, otherwise run `revoke` again (see the dropped-retry line above).
The HUD and Telegram notice of the alerts is planned (T1.46).

## Not built yet

- Revocation (planned): the revoke hooks of the cut itself for the outbox purge, voice, approvals and clarify steps
  (T1.63b).
- Opening an enrolment window, the device CA and certificate issuance: these belong to the separate signer service,
  which is built outside this repository (planned). Windows are opened from the signer's own root side, never by
  `glasses-admin`, the plugin or an agent. There is no `ca` or `enroll` command in this CLI.
- The plugin's daily `crl --check` run: planned; schedule it yourself (see
  [CRL has expired](troubleshooting/nginx-crl-expired-rejects-all-devices.md)).
