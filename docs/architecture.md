<!-- SPDX-License-Identifier: Apache-2.0 -->
# Architecture

This document describes the target architecture of Wayfinch: what runs where, how data flows, how it is secured, and
why. **Most of it is not built yet.** The README's [Status](../README.md#status) section lists what exists today.
Terms follow [glossary.md](glossary.md). Wire-level details are in [protocol/README.md](../protocol/README.md).

## 1. Components

```mermaid
flowchart TB
    subgraph Glasses["G2 glasses (vendor firmware)"]
        FW["display · temple touchpads · mic · IMU · built-in wake engine · battery"]
    end
    subgraph App["Android app"]
        DRV["glasses: BLE driver + G2Page API"]
        HUD["hud: composer + scheduler (pure)"]
        INP["input: gesture reducer (pure)"]
        VO["voice: wake / push-to-talk capture"]
        LINK["link: WSS client, mTLS, acked inbox"]
        SK["skills + confirm + consent"]
        UI["companion · onboarding · emergency settings"]
    end
    subgraph Srv["Server"]
        PX["Reverse proxy (deployer's own)"]
        subgraph GW["Hermes gateway process"]
            PL["glasses plugin: WS server, registry, codec, outbox, cards, long-answer router"]
            BR["phone bridge (MCP, loopback)"]
            ME["meeting engine (later)"]
            AG["agent profiles"]
        end
        ADM["glasses-admin CLI"]
    end
    CH["Chat channel"]
    SP["Streaming STT provider (e.g. Soniox)"]
    STT["Gateway's configured STT provider (fallback)"]
    FW <-->|BLE| DRV
    DRV --- HUD & INP & VO
    VO -->|"command audio, short-lived token"| SP
    LINK <-->|"WSS / TLS / mTLS"| PX
    PX <-->|"unix socket"| PL
    PL <--> AG
    BR <--> AG
    PL -.->|"fallback clips"| STT
    AG -.-> CH
    ADM -->|"unix admin socket"| PL
```

**Glasses.** The G2 firmware owns the display (576×288, firmware fonts), the touchpads, the microphones, the IMU and a
built-in wake-phrase engine. The glasses have no speaker and no camera. Wayfinch ships no firmware and no vendor assets.

**Android app** (Kotlin, planned). One app with these modules:

| Module | Responsibility |
|---|---|
| `glasses` | The BLE link through a vendored copy of the open-source (Apache-2.0) G2 driver layer from MentraOS, behind our own `G2Page` / settings / mic API. No third-party UI and no analytics code. Every frame passes `FrameGuard` (`glasses/gate`: only the hardware-proven service/command rows, the text-page rows plus the image upload and the mic row (`0xE0:15`, only the driver's mic on / mic off message), everything else denied, IMU control included, decision line `ALLOW svc= cmd= bytes=` or `DENY svc= cmd= bytes=` without payload bytes); with no gate installed the driver writes nothing; a GATT connect after the final Disconnect is vetoed. `G2GlassesText` (`glasses/text`, behind the `GlassesText` interface: connect, show text, clear, release, forget) installs the gate and raises the veto before it builds the driver, lowers the veto only in its own `connect()`, and the connect shim refuses every GATT callback that is not one of its driver's two and every device that is not the pinned pair by address (pinned on the first connect that completes auth, in app-private storage; before a pin only the bonded pair; an unreadable store connects nothing; a pin write the store did not take puts the adapter in ERROR with one fixed line and refuses its later connects; `forget()` drops the pin and reports false when the store did not take it); every driver line and the gate's decision line reach the app's log port (`GlassesLog`) through a sink that masks them: every driver line with a detail after its label is cut after the label, and addresses with or without separators, serials and hex runs are replaced anywhere in a line. Connects only to the enrolled glasses. `G2GlassesPort` (`glasses/port`, behind `GlassesPort`: declare, relayout, setText, setImage by box id, release, `events`) sits on a `G2GlassesText` and reaches the glasses only through `G2Page`: a new link starts with an empty page, the text path (`showText`, `clear`) drops the declared page with a `PageLost` event, and `rebuildPending` clears when the page's create frame has passed the gate (the driver reports no completion); battery and gesture events come from the driver's typed callbacks (an out-of-range battery value is unknown, the gesture source number is kept); the interface has no method that takes bytes, base64 or coordinates for an image. Both `GlassesPort` and `GlassesText` expose `picture` (T1.417), a read-only `GlassesPicture` of what the page shows now (layout, last text and tile per box; the text path gives a full-canvas text wall): RAM only, never logged (`toString` prints box counts), set after each call that handed the driver a frame, null before a link's first write and after reset, release, a lost link or the text path. `FakeGlasses` is the test double |
| `hud` | Pure Kotlin. Fixed layout skeletons, glyph and width budgets, text wrapping and paging, a small animated finch face, and a scheduler that turns screen changes into the fewest display operations within the BLE budget |
| `input` | Pure state machine: gestures from the touchpads → UI actions (idle / listening / answer / card) |
| `voice` | Push-to-talk and the glasses' wake event. The mic is on only from the wake/press until end of speech or 30 s. The audio streams from the phone directly to the streaming STT provider with a short-lived token from the plugin, and only the final text goes to the plugin. Fallback, when streaming STT is not configured or not available: the clip goes to the plugin as Opus chunks while capturing |
| `link` | One persistent WSS connection: TLS with a client certificate from the Android Keystore, a per-device token, a pin on the server's CA set, reconnect with backoff, heartbeat, an acked inbox and replay |
| `skills`, `confirm`, `consent` | Phone-skill registry and executor; the single authority for side-effect confirmations; biometric-bound consent for widening access |
| `companion`, `onboarding`, `emergency` | A full-screen companion (the finch face mirroring the state), the setup steps Android forces on-device, and emergency settings behind the device credential |

The phone has no typing UI. Configuration happens by voice or through the agent's chat channel, within the limits in §4.

**Server.** Everything server-side runs inside the deployer's Hermes gateway; the only separate service is the device-CA
signer (planned, built outside this repository). Built today: the plugin's platform registration, configuration check (`config check`), the device CRL commands (`crl` asks
the device-CA signer to generate and publish it, `crl --check`; the plugin holds no CA key), `revoke` (the signer's
tombstone and CRL, then the plugin's admin socket), the signer client, the `/enroll` relay (mounted on the WebSocket server's HTTP app, which
is served on the edge's unix socket only), device registry and allow-all gate, the read-only reader of the signer's published registry with the plugin's
deny overlay and last-seen file (`registry_signer_file.py`; wired by the adapter's `connect()`),
the server-side envelope codec and the WebSocket session that calls it (`server_session.py`, run by `server.py`), the edge listener on the unix socket `edge.socket` with the check of the forwarded client certificate (`edge_listener.py`, `edge_auth.py`, `edge_cert.py`), and an adapter that fails closed (`connect()` starts the listener only while the allow-all gate is closed and the edge settings are usable, otherwise it reports "not connected" and retries; a `msg.in` on an allowed lane becomes a gateway text event with the authenticated device's id as `user_id`, which the gateway checks against `GLASSES_ALLOWED_USERS` (`inbound.py`, in-memory dedupe by `id`; a text over 2048 bytes arrives as `msg.in` parts that `inbound_parts.py` joins in order before the hand-on, T1.454; any other frame type is not dispatched yet) and `send()` stores one `msg.out` per recipient (every non-revoked registry device holding the lane) in the outbox, writes it to a welcomed connection and replays it on the next `hello` until acked (`outbox.py`, `outbound.py`, T1.09b). Everything else in this table is planned.

| Component | Responsibility |
|---|---|
| Reverse proxy | The deployer's own nginx, Caddy or similar. It terminates TLS, requires on `/ws` a client certificate and verifies it against the **device CA only**, forwards the certificate to the plugin in a header (stripping any client-supplied copy), and proxies `/ws` and `/enroll` (always routed: the signer refuses an enrolment while no window is open) |
| `glasses` plugin | A Hermes gateway platform plugin. WebSocket server on the edge's unix socket only (no TCP listener), one connection per device, no WebSocket extension negotiated (never `permessage-deflate`, T1.334); credentials checked at the HTTP upgrade; device registry; envelope codec; short-lived speech-to-text tokens minted per command or meeting session (the long-lived provider key stays here); inbound text (incl. the final text of a command) and fallback voice clips → gateway message events; `send()` → notice classification → long-answer router → durable outbox with sequence numbers and acks; approval and clarify cards; HUD state; audit log; the weather answer (`weather.request` → Open-Meteo over HTTPS, cached per rounded ~1 km cell, no coordinate in any log line) |
| Phone bridge | Planned (Phase 2). An MCP endpoint inside the plugin on a second loopback port. It offers four stable meta-tools (list skills, describe a skill, read, act) and forwards validated calls to the phone over the existing connection |
| `glasses-admin` | Operator CLI. Today it has `config check` (`--live` also checks the host and the routed Hermes profiles; it writes nothing into the Hermes home, reads `<home>/.env` (a regular file of at most 1 MiB, never rewritten; names that load code or move directories, such as `PATH`, `LD_*` or the plugin switches, are not taken from it, and the plugin discovery never sees it) for the `${VAR}` refs, `HERMES_LOCAL_STT_LANGUAGE` and the `allow_all_users` grant of `config.yaml` (top level or under `gateway:`) the gateway would see, prints no `.env` value of four characters or more and no value that a `${VAR}` puts into a timeout or into the whole name of a routed profile (a shorter `.env` value, or a process-environment value, inside a longer profile name can still be printed, and so can a `.env` value padded with white space inside quotes, `NAME=" value "`, when it is used as a whole route profile name: Hermes strips and lower-cases that name, the mask and the hiding compare the raw value, so it is printed in its stripped, lower-cased form; tool names outside Hermes' toolset table are only counted, profile names must be plain identifiers, Hermes' own log output is silent), and refuses, exit 2, a home the effective user does not own; plugins installed under a profile's own home are not discovered by this check, so tool parity is computed from the config only) and `crl` / `crl --check` (`crl` asks the device-CA signer over `signer.socket` to generate and publish the device CRL and prints one line per CA; a signer that is down, slow or refuses is one fixed error line and exit 1; the plugin holds no CA key and never signs; `crl --check` checks the CA and CRL bundles the signer publishes in `signer.public_dir`: it warns 14 days before a CRL and 180 days before a CA expires, exits 1 on errors and 3 on warnings only, and never reads the edge copy), `list` (the signer-published device registry, read-only: one line per device with state, last seen and lanes, the name escaped; never a token, hash or fingerprint), and `revoke DEVICE_ID` (asks the signer's `revoke` op for the tombstone and the CRL, then the running plugin over `$state_dir/admin.sock`; exit 0 only when both confirm; the admin-socket server and the live cut are built, T1.63a: `4403` within one second, then `403 device_revoked`; the outbox, voice, approval and clarify steps are T1.63b). The signer itself (device CA, issuance) is a separate service, planned; enrolment windows are opened only from the root side, never by this CLI. Planned: the revoke hooks (T1.63b), the plugin's daily `crl --check`, and server pins. Command reference: [admin-cli.md](admin-cli.md) |
| Meeting engine | Later (Phase 4). It mints a short-lived provider token per meeting session (the phone streams the audio to the streaming STT provider directly, with speaker labels), receives the transcript text from the phone, and runs tool-less LLM passes for hints, notes and the summary. It never receives meeting audio |

## 2. Data flows

None of these flows is built yet; this section describes the target design.

### 2.1 Voice command → answer on the glasses

```mermaid
sequenceDiagram
    participant G as Glasses
    participant A as App
    participant S as Streaming STT provider
    participant P as Plugin
    participant H as Gateway + agent
    G->>A: wake event (built-in engine) or long press
    A->>P: request a speech-to-text token
    P-->>A: short-lived, single-use token
    A->>G: "listening" screen, mic on
    G-->>A: mic audio (until end of speech, ≤30 s)
    alt default: streaming speech-to-text from the phone
        A->>S: audio stream (TLS, token)
        S-->>A: live words, final text, end of utterance
        A->>P: msg.in (final text, lane)
        P->>H: text message event, agent answers
    else fallback: streaming not configured or not available
        A->>P: audio.start / audio.chunk… / audio.end (lane)
        P->>H: voice message event (temp file, deleted after)
        H->>H: transcribe with configured STT, agent answers
        H-->>P: transcript echo
        P->>A: msg.out kind=heard
    end
    H->>P: send(answer)
    P->>A: msg.out kind=answer (seq)
    A->>P: ack upToSeq
    A->>G: answer, paged
```

Nothing is captured or sent outside this window, except in meeting mode, which the user starts explicitly.

By default the command audio goes from the phone straight to the streaming STT provider over TLS, and only the final
text reaches the server. The phone holds only a short-lived, single-use token that the plugin mints for this one
command, and only for a registered, non-revoked device. The long-lived provider key stays on the server. The token
frames are planned additions to the protocol (§3). The **fallback** clip path through the plugin and the gateway's
configured STT provider is used only when streaming STT is not configured on the server or not available (token
refused, provider unreachable, stream failed, daily usage cap reached). A revoked device gets no token and sends no
fallback clip. On the fallback path, answer latency depends mainly on the deployer's STT provider and model.

### 2.2 Long answers and the reply channel

The **reply channel** is where answers and hand-off results reach the operator: the Wayfinch app (`glasses`, default,
always offered) or a platform Hermes reports as enabled and configured with a home channel of the default profile
(narrowed by `reply_channel.platforms`; names and registry labels only). Built: `reply.channel` / `.set` at protocol
level 3, the choice in `<state dir>/reply-channel.json` (atomic, 0600; the host's card-result sweep reads it; anything
odd = the app), a per-turn line naming it (RC-2a); with another platform chosen at `send()` time, a final answer goes
once, whole, to ONE profile's bot and home channel (the lane's route-table profile if it has both, else the default's;
nothing in the answer picks the target) and the app gets one stub with `longRef`, or on failure a `notice` and the
full answer (RC-2b, `reply_delivery.py`; details: `hermes-plugin/glasses/README.md`). T1.41's router is planned.

### 2.3 Slow work and later pushes

A fast front-desk profile answers short questions itself. Longer jobs go to other profiles through the agent
framework's own task hand-off. The glasses show a short "handed off" acknowledgement. Later results, blocked tasks
and notices arrive through `send()`, are classified (agent reply, task notice, system notice, transcript echo) and
pushed as `msg.out`. While the phone is offline they wait in the outbox (TTL 24 h, at most 500 per device) and are
replayed after `hello.lastAckedSeq` on reconnect. Such a result comes back on the front-desk chat, so for a phone that reads agent names (`hello.protocol` 2; built on the server, `lane_agents.py`) it is labelled with the front-desk lane's profile: the notifier passes no field naming the profile that did the work.

**A hand-off is one hop** (hand-off loop guard, built): what the plugin's `pre_tool_call` hook refuses, what its
terminal rule does not read, and the residual risks are in [handoff-guard.md](handoff-guard.md).

### 2.4 Approvals and clarifying questions

The plugin overrides the gateway's approval and clarify prompts:

- **Exec approvals** become `approval.request` cards: choices `once` or `deny` only, *deny* always offered and
  preselected, confirming takes two steps, expiry fails closed; Hermes approvals only (`source` `hermes`; root-side and
  notify-only items never use it) with allowlisted metadata only. Built (T1.354b, `glasses/approval_request.py`): the
  `pre_approval_request` hook of a glasses session with Hermes' `gateway` surface (never `smart`, `cli`, MCP or vault
  prompts) becomes a sequenced outbox request for the lane's devices: `summary` (the command filtered: NFKC, card
  glyphs mapped, no controls, bidi or zero-width; one line, cut with `…` within 300 B), `choices` `deny` (+ `once`;
  `session`/`always` dropped), `requestedAt`, `expiresAt`, `forText` only when the plugin's own `msg.in` started the
  turn; a cut summary adds `detail`, the whole command filtered alike (line breaks kept) up to 4000 B, else deny-only;
  `profile` only from Hermes' session context and route table (`approval_profile.py`; served, pattern-valid, not
  reserved). An `approval.response` must name an id we issued to a device holding the lane, with `via` `phone`
  (another `via`: no-op, card kept), before `expiresAt`; an unoffered choice is `deny`; an unknown, second or late
  answer is a no-op. It resolves only the card's own Hermes entry (never the session's oldest, Hermes' default without
  a request id): at show time the plugin binds the first free `list_gateway_approvals` entry with the card's command
  and pattern keys (T1.354c). No such entry or the list raised: no card, no id drawn; Hermes resolved none: outcome
  `gone`; resolve raised: `port_error`. Residual: identical prompts give interchangeable cards, each bound to one
  entry. Coalesced follower hooks get no card. Hermes' `post_approval_response` (`gateway` surface only) closes the
  session's cards whose bound entry is gone, never by command (all of them if the decided pattern keys are missing or
  the list raised). One audit line per answer, errors included (`approvalId`, choice, `via`, outcome; never the
  texts). One live card per session (`approval_cards.py`); a second prompt waits. `card.state` (sequenced, outboxed,
  own ids): `answered`, `expired` (at `requestedAt` + setting `approval_ttl_s`, 120 s default, 30-900 s, `config check
  --live` warns above `approvals.timeout`; or a late answer), `answered_elsewhere`. Live count per device (0-99): no
  `hud.state.pendingApprovals` producer yet. Text is cut on code points; bidi controls refused.
- **Clarifying questions** never expire. If the agent moves on, the card stays as a *detached* question, and answering
  it later starts a new turn. Only an explicit dismissal or a revocation removes it.

### 2.5 Phone skills (Phase 2)

An agent calls the bridge's meta-tools. The bridge validates the arguments against the device's skill manifest and
sends `skill.call`. The phone validates again, checks that the skill is enabled and its permission granted, and, if
the skill has side effects, renders the exact action from its own template on the glasses and as a phone
notification. A single-use nonce, bound to the call and an argument hash, must be confirmed within 120 s. Rejections
and timeouts return `denied` / `expired`. A write that times out is reported as uncertain and never retried.

### 2.6 Meeting mode (Phase 4)

Meeting mode starts only by an explicit user action and only on devices with the `meeting` feature. The glasses show a
reminder to announce it, and the phone shows a persistent "recording" notification. Glasses-mic audio streams from the
phone directly to a streaming STT provider with speaker labels, using a short-lived token that the plugin mints for
that meeting session. The long-lived provider key stays on the server and never reaches the phone. The phone sends
the transcript text to the plugin, and the server never receives meeting audio. Tool-less LLM passes turn the rolling
transcript into short hints
(one at a time on the glasses), periodic notes, and a final summary and transcript delivered to the chat channel.
**No audio is stored anywhere.** Transcript text is kept on the server for a limited, configurable time. Meeting
participants are untrusted input: their speech never reaches an agent session that has tools.

## 3. Protocol overview

The app (device, D) and the plugin (server, S) exchange JSON *envelopes* over one WebSocket. The single source of truth
is [`protocol/envelope.schema.json`](../protocol/envelope.schema.json) (JSON Schema 2020-12). Its rules are documented
in [`protocol/README.md`](../protocol/README.md). Python and Kotlin types are generated from it (`tools/codegen/`; the
Kotlin envelope types are in the `:protocol` module). The server-side codec that enforces these rules on every frame it
decodes or encodes is built (`hermes-plugin/glasses/envelope*.py`); the WebSocket session that calls it on every frame is
built too (`server.py`, `server_session.py`, `server_auth.py`, `connections.py`; served on the edge's unix socket by `edge_listener.py`); the dedupe by `id`
is built for `msg.in` (in memory, `inbound.py`, T1.08; durable dedupe planned, T1.168); the outbox is built (`outbox.py`,
T1.09b); the Android codec is built (`android/protocol/.../codec/`, T1.18a: `decodeIncoming`, `encodeOutgoing`; property tests planned, T1.18b).

- **Envelope:** `v`, `id` (ULID), `type`, `ts`, optional `seq`, `corr`, `lane`, and a strict `body` (no extra fields;
  every field bounded).
- **30 frame types:** session (`hello`, `welcome`, `ping`, `pong`, `ack`, `error`), messages (`msg.in`, `msg.out`,
  `long.status`), voice (`audio.*`: the fallback clip path; `voice.session` / `voice.token`: the request for a
  short-lived speech-to-text key and its answer: the frames, the server's key mint (T1.165a) and its handling on the
  server (T1.165b) are built, the phone link lane too (T1.445), its speech stream is planned), cards (`approval.*`, `clarify.*`, `card.state`), HUD state (`hud.state`),
  agent status (`agent.status`: the frame, its send limits, the Hermes hooks that send it and the snapshot after
  `welcome` are built; `queued` and `step` are not sent),
  phone skills (`skill.*`) and meeting mode (`meeting.*`).
- **Delivery:** server-to-device frames carry a per-device `seq` and stay in the outbox until acked. Device-to-server
  frames are deduplicated by `id`. Keep-alives are never queued. The phone's session (T1.24b) takes the numbered
  frames of a connection only from the `welcome`'s `resumeFrom` upwards and rising (gaps are legal), else it ends the
  connection without raising its floor; a `seq` is handed on and raises the floor in one step, and the floor (which
  the `ack` and the next `hello` report) rises only once the frame is in the inbox, so two connections never deliver
  it twice and no frame is acked before it is delivered; a `welcome` counts only while its connection is the live one;
  it ends a connection whose `welcome` is not there 10 s after the upgrade, and OkHttp pings every 25 s.
- **Limits:** frame caps are checked before parsing (64 KiB; 32 KiB for audio). String limits are **UTF-8 byte**
  limits. A test proves that every schema-valid frame fits its cap even with worst-case escaping.
- **Close codes:** `4400` unsupported version, `4401` unauthorised, `4403` revoked, `4409` replaced by a newer
  connection, `4410` reconnect now (certificate superseded or granted lanes changed). Pre-upgrade auth: HTTP `401`/`403`.
- **Reconnect (phone; the T1.24g policy, used by `HermesLink` since T1.24h):** the waits are 1, 2, 4 ... 60 s, each
  shortened by up to a fifth (jitter); the step goes back to 1 s only when a drop comes at least 60 s after a `welcome`;
  that up time keeps counting across a `4410` reconnect (the gap up to the next `welcome` included) until the next drop
  or refusal, and a drop in that gap, before the reconnect is welcomed again, never resets the step; so a server that
  accepts and closes at once cannot make the phone reconnect every second. A refused
  upgrade (`429`, `503`) waits max(`Retry-After`, the next step) and never resets the step (the floor is 1 to 3600 s).
  Close `4410` reconnects at once outside the sequence, at most every other time unless that connection was up for 60 s
  (counted per connection from its `welcome`), and never inside a `4409` hold or a `Retry-After` wait. A test checks
  these loops against a model of the edge's `/ws` rate zone (30 a minute, burst 10) for 10 minutes.
- **Failure classes (phone, T1.393):** each failed attempt also names the hop that broke, for the Home row only: no
  validated network or a sign-in page (the system's network view), an unknown host, a server certificate or pin the
  stored trust does not cover (read from the exception types, never a message), busy (`429`/`503`), replaced (`4409`),
  an unmarked `403`, and unreachable for everything else (EOF, reset, timeout, the edge's silent drop, other closes, no
  `welcome`). A class never changes what the link does and is never a revocation signal: only `4403` and the marked
  `403` revoke, and no class erases anything. The third unmarked `403` in a row (any other end in between, or a
  `welcome`, ends the run) reads "Not accepted"; the first two read as unreachable; an unreachable or DNS row reads
  "Connecting…" for the first 30 s of an outage; a store fault or a refused plan reads as the fault row, never
  "Connecting…".

## 4. Security model

An enrolled device can ask agents that may have powerful tools to act, so **a device credential is treated as
privileged**. Every control below follows from that.

This section is the target design. Built today: device tokens stored only as SHA-256 hashes and verified in constant
time, revocation tombstones in the registry, a registry that fails closed on a corrupt or foreign-owned file, refusal
of allow-all or wildcard user settings, validated `edge.socket` (an absolute path, at most 107 bytes, no `..`) and `edge.user` (a system user name, never `root`) settings, the client of the
device-CA signer's socket (owner and peer-uid checks, no CA key in the plugin), the plugin's side of enrolment (the
`/enroll` relay: request checks and a rate limit, then the signer's `enrol` op; mounted by `server.py`), the WebSocket session (`server_session.py`: hello/welcome, frame loop) and the authentication of its upgrade
(`server.py`, `server_auth.py`: token and verified certificate fingerprint, registry and revocation answers), the check of the forwarded client certificate (`edge_cert.py`: verified against the signer's `device-ca.pem`; the device identity is the SHA-256 of that certificate, a forwarded fingerprint header is never read), the edge listener (`edge_listener.py`, `edge_auth.py`: `/ws` and `/enroll` served only
on the unix socket `edge.socket`, mode 0660, no TCP listener; a path that is not a stale socket of the plugin's user is
left untouched and the listener does not start; every connection whose `SO_PEERCRED` uid is not `edge.user`'s, or
whose credentials cannot be read, is closed before a byte of it is read, and the same check guards each request), the reader of the signer-published `devices.json` (`registry_signer_file.py`: the directory opened once, refused when it is a symlink, owned by the plugin user or writable by group or others, then a regular file in it owned by the signer user, mode 0640 or stricter, read-only, no cached copy, any other state is an error and no device authenticates; a symlink is refused for the last path component only, the parents of `signer.public_dir` are the operator's job: root- or signer-owned, not writable by the plugin user; the plugin's own deny overlay `revoked-local.json` and `last-seen.json` beside it, the overlay a convenience copy held by the plugin's own user: a process with that uid can drop an entry (effective at the next gateway restart) or add one (that phone is told it was revoked and wipes itself), real revocations go through the signer, whose tombstone that user cannot edit (removing an id from `revoked-local.json` does not bring a purged device back: its outbox purge is permanent and it gets no outbox rows again, a revoked id is never reused); the live cut is T1.63a (built); a file that turns bad closes every live session `1001` and refuses every upgrade `503` until a valid read, with one alert `registry_bad` per episode, T1.63c (built)), the
signer-then-admin-socket client of `glasses-admin revoke`, and the pinned secret
scan in `make test`. Everything else here (the signer service itself, mTLS verification of the
enrolment window and the app's enrolment, the live cut's other hooks (T1.63b), the phone bridge, the
app's controls, CI and release signing) is planned.

| Boundary | Controls |
|---|---|
| Glasses ⇄ phone (BLE) | Connect only to the enrolled glasses; the mic is off unless listening, with a visible indicator; secrets are never drawn on the display |
| App ⇄ other apps | No exported components beyond the launcher, immutable notification intents and the foreground service; no local servers; settings behind the device credential |
| Third-party code in the app | Vendored driver reviewed at a pinned commit and on every sync; dependencies pinned with checksums (Gradle dependency verification); no analytics code, enforced by a guard and an egress test; licence check |
| Phone ⇄ proxy (internet) | TLS, with mTLS against a dedicated device CA on `/ws` (`/enroll` cannot require one: the device has none yet); client key non-exportable in the Keystore; server trust = system anchors + a CA-set pin (Certificate Transparency stays on); rate limits; only `/ws` and `/enroll` exposed (`/enroll` always routed and rate-limited; without an open enrolment window the signer refuses it) |
| Phone ⇄ streaming STT provider (internet) | TLS to the provider's host only, while a command capture or a meeting is open; the phone holds only short-lived, single-use, scope-limited tokens in memory (never stored or logged), minted by the plugin per command or meeting session and only for non-revoked devices; the long-lived provider key never leaves the server; the provider sees the phone's IP address |
| Proxy ⇄ plugin (unix socket) | The plugin serves `/ws` and `/enroll` only on the unix socket `edge.socket` (mode 0660; no TCP listener) and admits a connection only when its `SO_PEERCRED` uid is the uid of `edge.user` (any other peer is closed before a byte is read, so the forwarded certificate header counts only from the edge); it verifies the forwarded client certificate against the signer's device CA bundle (signature, validity, `CA:false`, key usage, clientAuth, no critical extension it does not process, EC key and SHA-2 strength) and checks the bearer token (constant-time, on SHA-256) **and** that the verified certificate's fingerprint matches the registry; the edge must set the certificate header from the TLS handshake (proof of possession happens there) |
| Plugin ⇄ agents | Lanes allow-listed per device; glasses approvals limited to once/deny; inbound text treated as user input, never as a gateway command or an answer to a pending approval or clarify prompt (the plugin's text events carry `allow_gateway_control=False`, built); skill outputs wrapped as data, never instructions |
| Agents ⇄ phone bridge | Loopback bind and a separate bearer secret; configured only in the profiles the deployer lists |
| Chat channel ⇄ agents | Requests from chat can only **narrow** phone access; **widening** needs a biometric-bound consent signature made on the phone |

**Enrolment (planned, not running yet).** The device CA key and certificate issuance live in a separate signer service
under its own user, built and reviewed outside this repository; the plugin
holds no CA key and asks the signer over its unix socket. Only the root side opens an enrolment window: the operator
from a root-side confirmation card on his phone, a root-side administrator at his request, or the signer's root CLI - never
`glasses-admin`, the plugin or an agent. The window's payload (URL, one-time code, server pins) goes to the operator as
an app link or QR text (the app reads the link, a pasted link or the pasted JSON with one strict parser, built in
`:protocol`, T1.23a; its enrolment POST is built, `android/hermeslink/.../enroll/`, T1.23b; storing the answer is built in part, T1.23f-T1.23i, T1.376a: certificate key check, canary, then the kill-safe identity swap (`enroll/IdentitySwap.kt`, ARC-3): the new token and trust record staged in their own sealed files (`identity/token-staged.bin`, `trust-staged.bin`, own Keystore keys), the commit record (`swap_alias`, `swap_cert` in `hermeslink_enrol`) written, then the old link stopped, then the token and trust record written over the current ones, the flags cleared, `install` last (it retires the old key), the record removed, then the staged files (a kill between their two deletes leaves no record, so the next start drops what is left and never refuses the link); nothing of the current identity is touched before the commit, so a failed, refused, timed-out, cancelled or killed attempt leaves the old identity usable, and a kill after the commit is finished by the start-up check (which resumes the swap before it reads the in-flight marker) so the new identity is the one left; the in-flight marker and start-up check (a marker an earlier attempt kept, or an unreadable one, gets the full check before the next attempt's write, which sends nothing while it stays; the check abandons the pending key but never wipes the token, T1.376a R3-1), and the catch rule around the client and the result handling; the one public entry is `EnrolEntry.get(context)`, T1.23k0: one per process, it builds the attempt, the marker in `hermeslink_enrol`, the one `RevokeWiring` over `hermeslink_link`, the one `IdentityStores`, `HARDWARE` keys and the app logger `AppLog` as its log, T1.338 (09-log: SAT-PL-09 allows `android.util.Log` only there; fixed event words to Logcat under the tag `HudLink` in every build, any other line written as `unlisted`, every call site pinned by a source test; the link owner logs through the same object), and offers seven blocking methods refused on the main thread; its one caller is the enrolment screen, T1.23d, built in part: T1.23k reads the link from `intent.data` only, shows "Enrol at <host>" of the one parser output, enables the tap only after `startupCheck` returned and starts one attempt per tap with that same payload; T1.23l shows the waiting state with the T1.23c fingerprint of the attempt's key and the result (the device id next to that fingerprint, then `MainActivity`; a new-link text after no answer), keeps the running attempt in one process-wide holder that a recreated screen re-attaches to, and shows or logs no exception message; T1.23m adds the guards (T1.376a, B3: a link opened while enrolled whose origin OR pin set differs from the stored trust record, `enroll/Enrolled.kt` `isOtherServer`, is refused as not usable before any confirm, attempt, key or marker, until the other-server screen PS-12b exists; a code pasted in the app keeps the re-enrol confirm; the re-enrol mode comes from the stored identity only, never from an intent extra, and the debug Settings page offers "Enrol this phone again" for an enrolled phone, which asks the RE-1 step-1 confirm (`app_reenrol_confirm_title`/`_body`, Continue/Cancel, covered touches dropped, its window always `FLAG_SECURE`, OPEN-S3-3) and then opens the paste input, shown for an enrolled phone with the `app_reenrol_title` title and the `app_reenrol_notice` notice); T1.23n the paste input without a link (the same parse and confirm, the text in memory only, a primary clip equal to it cleared once the attempt ended and a screen of it has window focus; the attempt holds the text in memory until then) and shows a non-null start-up check result in place of the payload: `Failed` asks for a new link, `Stored` says "enrolled" without a device id). The app generates its key in the Android Keystore (built: `android/hermeslink/.../identity/`, T1.22b - a fresh non-exportable P-256 key per attempt, StrongBox or TEE only; the token and the server origin and pins sealed with AES-256-GCM Keystore keys in credential-encrypted storage) and sends the public key with a
proof-of-possession signature to `/enroll`; the plugin relays it to the signer (`enroll.py`, built: request checks, rate
limit, then the signer's `enrol` op; mounted for every method by `server.py`, T1.07c, and served on the edge's unix socket). The signer issues a
short-lived certificate and a 256-bit token only after the operator confirms the key fingerprint on a root-side card;
the code is single-use, and the window closes after use. Certificates are renewed over the authenticated channel.

**Revocation is immediate and does not depend on the proxy.** `glasses-admin revoke DEVICE_ID` (built, T1.15e) first
asks the signer's `revoke` op to write the tombstone and the new CRL (the CLI writes no file itself), then calls the
running plugin over the unix-domain admin socket `$state_dir/admin.sock` (one JSON line each way,
`glasses.admin_protocol`; the client refuses a path that is not a socket owned by its own user or a peer of another
uid). It exits 0 only when both confirm; any signer failure, `unknown_device` included, still calls the socket (the cut
only narrows access) and then exits 1. A config with errors stops `revoke` before both steps (neither the signer nor
the plugin is asked): fix the config first (`glasses-admin config check`), or the open session stays until a gateway
restart. The socket server and the live cut are built (T1.63a): `revoke_now` marks the device revoked in memory,
closes its connection with `4403` within one second (every close of a revoked connection is `4403`, whatever started
it), writes the deny overlay in a worker thread while the close runs, and writes one audit entry; one revocation is one
run (the signer's file poll and the socket share it). When the deny record could not be written the socket answers
`not_persisted` and `revoke` says so; the plugin retries the write itself (1 s, 5 s, 30 s, then every 60 s until it
persists, one alert per episode, T1.63c), and running `revoke` again also retries it. Planned with T1.63b and later:
the plugin then also kills the token, keeps the fingerprint
only as a tombstone, purges the outbox, drops unhandled inbound
frames and in-flight voice, denies pending approvals, cancels clarify cards, closes phone-bridge sessions, stops
minting speech-to-text tokens and stops a running meeting. The revocation signal is close `4403` or a marked `403`
(`RevocationMarker`, `:protocol`, T1.24d: media type `application/json`, at most `charset=utf-8`, a body of at most
1 024 bytes, read through a cap, whose strict JSON object has `error` = `device_revoked`); any other `403` is "access
denied" and wipes nothing. On the phone, `LinkStates` (T1.24e) takes the signal and the WebSocket session (T1.24b)
feeds it one terminal event per connection; the facade `HermesLink` (T1.24h; the sequence class is `:core`, T1.24c)
starts the link. On the revocation signal it runs the ordered, fail-safe `RevocationSequence` (steps 0 to 6; every hook
is guarded): step 0 stores the revoked flag in a `commit()`ed preference (the sequence reports step 0 as failed when
the flag is not set afterwards, and the facade shows that persist failure), step 1 stops the link, step 3 wipes the
token under a wipe-pending flag, and the app's enrolment entry adds the server trust record and the Keystore identity
aliases to that step (T1.371), so a revoked phone reads as not enrolled and opens the enrolment screen; at start a set revoked flag or a set wipe-pending flag
re-runs the sequence (through `LinkStates`, which ends in `REVOKED`; step 0 records the stored device identity; while
the run of this process failed to write the flag, every `start()` re-runs it, so a disk that recovers gets the flag),
and a flag that cannot be read means no attempt. A content-free canary (`link_canary`) sits in the same preference
file: preferences that read without it while a token is stored count as unreadable (no attempt, nothing wiped); the
start check reads the canary before either flag. Enrolment (`enroll/EnrolResultHandler`, T1.23g, T1.376a) arms the canary
through `RevokeWiring.armCanary()`; its swap writes the new token over the stored one and only then calls
`RevokeWiring.clearAfterNewEnrolment()`, which clears the wipe-pending flag before the revoked flag (never cleared over an old token): the only clear
path outside the link module. A revocation signal is bound to the identity generation it came on (T1.376a, B1):
each `HermesLink` attempt records the SPKI SHA-256 of the identity it was built from, and `LinkStates` asks the facade
before it runs the sequence; a signal whose generation is not the stored identity any more (a re-enrolment swap
replaced it) runs nothing (no flag, no wipe, no state change, a plain stop; log `link: revoked signal stale=true`) and
leaves no trace of the old generation (the read retires any installed alias but the newest, and the stored leaf
becomes the identity a later revocation records); unknown on either side runs the wipe as before. The swap stops the
old link before it writes anything over the old identity (B1 point 3, SEC-SPEC-02, T1.376a QA I-1): `IdentitySwap`
runs a `stop_old` step right after the commit, before the current writes and `install`;
`EnrolEntry.swapLinks` carries it to `LinkOwner.retire` (`HermesLink.stop(retire = true)`: every later revocation
signal of that link is stale, a signal being decided finishes first, and `start()` never runs it again; then stop and drop the live link: its epoch
ends, so a pending reconnect wait runs no attempt, and its session is closed `1000`; the close is sent, not awaited). While the commit
record is on disk the owner hands out no link (`none reason=swapping`); a stop hook that throws fails the step, so the
old key is kept and the swap finishes at the next start. After `SWAPPED`, `LinkEntry.onSwapped` callers (the debug
`ProtoController.restart`) ask the owner again and get the link of the new key. A `REVOKED` link stays `REVOKED` for the life of its `HermesLink` (enrolment never
resets `LinkStates`); after a `Stored` enrolment result the owner must build a new `HermesLink` (that owner, T1.23d's success path and later T1.25, is planned and takes the `RevokeWiring` and `IdentityStores` that `EnrolEntry` owns, never a second one; no main code builds a `HermesLink` today). After step 1 the facade
hands on no more frames. An
automatic attempt refused inside a minimum wait (`4409`,
`Retry-After`) is retried once after the rest of it and at least 1 s; in `REENROL`, `UPDATE_APP` or `REVOKED` none is.
`send` returns the `msg.in` id, and a numberless `error` `lane_forbidden` or `lane_unrouted` naming it reaches the
facade's `refusals`. Steps 2 and 4 to 6 (provider streams, shown and
stored content, audit; no fallback clip) are planned for their owners. On the server, a revocation the signer
confirmed refuses new connections (tombstone and CRL); an already open session, idle or not, is closed with `4403`
within about a second (the plugin polls the stat of the signer's `devices.json` every 0.5 s and re-reads it when it
changes, T1.248) and gets no queued answer replayed, so the signer's revocations need no restart; a revocation through
the admin socket is cut by `revoke_now` at once; `revoke` says so when the socket leg is not confirmed. That poll is
the file-change backstop for the signer's revocations even when the socket was unreachable (it runs the same
`revoke_now`); a bad file (missing, unreadable, malformed, wrongly owned, loose mode) cuts every live session with
`1001` and raises one alert per episode until a valid file is read (T1.63c); the token kill and the other
hooks (T1.63b). A regenerated CRL for the proxy
is optional extra hardening.

**Secrets and logs.** Nothing secret is in git (`make test` runs a pinned gitleaks scan). Tokens are stored only as
hashes, the plugin holds no CA key (it stays with the separate signer service under its own user; planned), and
long-lived provider keys stay on the server in the gateway's environment (supplied
from a secret manager, not a plaintext file) and never reach the phone. Logs and audit entries carry ids,
counts and sizes, never tokens, certificates, audio, transcripts or message text.

**Fail closed.** An unknown state, an expired approval, an unreadable or corrupt config/registry, a wildcard or
allow-all user setting, or an edge socket path that is not a stale socket of the plugin's user is refused.

**Supply chain and CI (planned for the public repo).** CI runs on `pull_request` only, with read-only permissions and no
repository secrets, and actions are pinned by SHA. Release APKs are signed offline by the maintainer and published
with checksums and the signing-certificate fingerprint.

## 5. Key design decisions

| Decision | Why | Rejected |
|---|---|---|
| Own Android app on direct BLE, no vendor phone app or cloud in the data path | Full control of the UI and the data path | Vendor plugin ecosystems (need the vendor app and cloud) |
| Vendored, Apache-2.0 G2 driver layer behind our own API | Stable API, no third-party UI or analytics, upstream fixes still reachable by diff | Shipping a full SDK with its UI and analytics; writing our own driver from scratch |
| Hermes **gateway platform plugin** | The only interface that has push, approvals, clarify, scheduled/hand-off delivery and profile routing in one place | The agent's HTTP API (no push, no clarify, unattended approvals) |
| Phone bridge as MCP with four stable meta-tools inside the plugin | One phone socket and one auth system; a fixed tool list (no schema churn per skill) | One MCP tool per skill; a separate bridge process |
| Built-in G2 wake phrase; push-to-talk always available | No phone-side wake engine, licence or model; no always-on phone mic | Phone-side keyword spotting |
| Command STT streamed from the phone directly to a streaming provider with a short-lived token from the plugin; the gateway's **existing** STT path (voice message events) as the fallback | Live words while speaking and a semantic end of utterance, one hop less; the long-lived key stays on the server; deployers without a streaming provider keep whatever STT they already use | Relaying the stream through the server; batch STT only; a dedicated STT service; on-phone STT |
| Persistent WSS with an acked outbox; no push service in v1 | No third-party cloud or server key in the trust path | Push-notification wake-ups (possible later) |
| Long answers to the owning profile's chat channel, routed by the plugin | The glasses show short text only; the chat is an existing reading surface | Paging long text on the glasses |
| Phone-rendered, nonce-bound confirmations | The agent cannot word or forge what the user approves | Relying only on the agent framework's approval policy |
| Ports and adapters with a pure core; enforced import boundaries | Deterministic, fast tests; adapters stay thin | Business rules inside socket handlers |
| Schema-driven codegen from one JSON Schema | One contract for both stacks; drift fails the build | Hand-written types; generic generators that cannot express the body dispatch |
| Fail-closed defaults everywhere | A misconfiguration must never grant access | Permissive defaults with warnings |
| Deployer's own reverse proxy; no proxy-less mode | TLS and client-cert handling stay in proven software; the plugin listens only on a unix socket for the edge's user | Exposing the plugin directly |
| Config-driven deployment, no host-specific values in code | Others can deploy it; examples use `example.com` | A single-operator runbook |
| Meeting audio streamed from the phone directly to the provider with a short-lived token minted by the plugin; no audio stored | Lower latency; the long-lived key stays server-side; the server never receives meeting audio; minimal retention | Relaying the stream through the server; long-lived keys on the phone |
| English UI from message catalogs | Translatable without code changes; budgets tested per locale | Hard-coded strings |

## 6. Deliberately out of scope

- Glasses other than the G2, and phones other than Android. v1 targets Android 17 (API level 37) only.
- Any server component outside the Hermes gateway: no docker-compose stack, no separate STT service, no proxy-less
  mode.
- Agent logic in the app. The agents stay the brain; the app is a front-end and a set of phone capabilities.
- A typing UI or a general settings app on the phone.
- Continuous listening outside a command or an explicitly started meeting. Wayfinch never stores meeting audio.
- Phone-side wake-word engines.
- Reverse engineering of the glasses protocol by this project, and bundling any vendor firmware, fonts or logos.
- Distribution through app stores in v1: source and signed APKs only.
