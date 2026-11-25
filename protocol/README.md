<!-- SPDX-License-Identifier: Apache-2.0 -->
# Wayfinch protocol — envelope v1

## Purpose

`envelope.schema.json` (JSON Schema draft 2020-12) is the contract between the phone app (**device**, D) and the
server plugin (**server**, S). Every WebSocket text frame is one JSON object (an *envelope*). Both stacks validate
frames against this schema; golden fixtures live in `fixtures/` (T1.03).

## Public API

- `envelope.schema.json` — the contract (JSON Schema draft 2020-12): the envelope, the `type` enum and one
  `$defs/body.<type>` per frame type.
- `fixtures/` — golden frames (`valid/`, `invalid/`, `codec-valid/`, `codec-invalid/`, `raw-invalid/`: text that is
  not JSON or repeats a key) and `lexical.json` (bare values, control characters, escapes, whitespace) both stacks
  test against.
- `files-upload-answer.schema.json` — the JSON answer of the HTTP `POST /files/` upload (level 4); it reuses the
  envelope's `$defs` (`ulid`, `fileSize`, `fileKind`, `mediaType`, `timestamp`); fixtures in `http-fixtures/valid/` and `http-fixtures/invalid/`.
- This document: the field, message-type, close-code and error-code tables below, the delivery rule, the HTTP
  `/enroll` request and answers (the one call outside the WebSocket before enrolment), the HTTP `/files/` requests
  and answers (attachments), and the
  limits table (UTF-8 byte limits per field) in *Limits and validation notes*. Tests and `tools/codegen/` parse the
  message-type and limits tables, so their row format is part of the API.

## Invariants

- One WebSocket text frame = one envelope object; no top-level field outside the envelope table, and every body
  schema has `additionalProperties: false` and a bound on every field — except the open objects
  `skill.call.args`, `skill.result.output` and `skill.manifest.skills[]` items, bounded only by `maxProperties`
  (see *Limits and validation notes*).
- The server negotiates no WebSocket extension, so `permessage-deflate` is never used: every frame is sent as written
  (`compress=False` on the glasses WebSocket, T1.334), and a frame taken off the send queue is handed to the transport
  before a later revoke, so nothing but the close frame is written after the revoke flip.
- String limits are byte limits, which the codecs must enforce: the server-side codec
  (`hermes-plugin/glasses/envelope.py`, `envelope_encode.py`) enforces them on every frame it decodes or encodes
  (the WS session that uses it is built, `hermes-plugin/glasses/server_session.py`, T1.07b, and served on the edge's unix socket; the phone's `decodeEnvelope` enforces only part of them and the phone's frame codec the rest, see *Kotlin decoder* below); the `codec-valid/` and
  `codec-invalid/` fixtures fix the behaviour. The schema's `maxLength` is the same number as a code-point bound,
  so the schema never rejects what the byte rule accepts.
- Schema, these tables and the fixtures change together; the generated Python and Kotlin types are regenerated
  (`make check-codegen`; the Kotlin ones are also tested against the fixtures on a machine with a JDK and the Android SDK, `make test-android-jvm`)
  and `make test-protocol` stays green.
- Delivery rule: S→D-only frames carry `seq` and stay outboxed until acked (`welcome`, `agent.status` and `voice.token`
  excepted: no `seq`, never outboxed); D→S frames never carry `seq` and are
  processed at most once (Delivery). The server-side codec enforces the `seq` rules (the WS session
  `server_session.py` uses it: T1.07b, served on the edge's unix socket); the outbox is built (T1.09b: `outbox.sqlite`, `seq` per device, ack, replay after `lastAckedSeq`, TTL 24 h, at most 500 per device, purge of a revoked device; the byte-bounded send queue and the session deadlines are T1.09c, planned); the dedupe by `id` is built for `msg.in` only (T1.08: in memory, per device, 10 min, at most 1024 ids, forgotten on restart).

## Envelope

| field | required | meaning |
|---|---|---|
| `v` | yes | protocol major, `1`. A mismatch ⇒ `error` `unsupported_version` + close `4400`. |
| `id` | yes | ULID, unique per sender. D→S frames are processed at most once (dedupe by `id` within 10 min). |
| `type` | yes | one of the types below; selects the `body` sub-schema. |
| `ts` | yes | RFC 3339 date-time with offset (`Z` or ±hh:mm ≤ ±14:00), e.g. `2026-10-03T18:00:00Z`; field ranges are checked (see Limits). |
| `seq` | S→D | per-device monotonic integer 1…2^53−1, acked by the device. **Required** on S→D-only types except `welcome`, `agent.status`, `reply.channel`, `voice.token` and the `weather.*` answers; **forbidden** on D→S-only types, on `ping`/`pong`, on `welcome`, on `agent.status`, on `reply.channel`, on `voice.token` and on the `weather.*` answers; **optional** on `error` only, except the provider-failure codes (rules in Delivery). |
| `corr` | no | ULID of the frame this one answers. |
| `lane` | no | lane name, pattern `^[a-z][a-z0-9_-]{0,31}$`. A pattern, not a list: which lanes exist is server config (examples here use `assistant` and `work`). |
| `body` | yes | type-specific object; every body schema has `additionalProperties: false` and bounds on every field. |

No other top-level field is allowed. Field names in the design marked `?` are optional; all others are required.

## Message types

`B` = UTF-8 bytes (see Limits).

| type | dir | body (required, `?` = optional) |
|---|---|---|
| `hello` | D→S | `appVersion`, `protocol` (the highest protocol level the device reads, 1–255: `1` = envelope v1, `2` = v1 plus the optional agent names, see below, `3` = level 2 plus the reply-channel frames `reply.channel` / `reply.channel.set`, `4` = level 3 plus the attachment fields `welcome.limits.maxUpload`, `msg.in.attachments` and `msg.out.file`, see "Attachments" below, `5` = level 4 plus the reply fields `welcome.limits.maxQuoteChars` and `msg.in.replyTo`, see "Reply to a message" below; the envelope `v` stays `1`), `lastAckedSeq`, `manifestHash`, `glasses{model, fw}` |
| `welcome` | S→D | `deviceId`, `serverTime`, `lanes[]` (≤32), `limits{maxFrame, maxAudioSec, maxUpload?, maxQuoteChars?}` (`maxUpload`: level 4, bytes 0…2^53−1, the largest file `POST /files/` takes, `0` = no cap of the server's own, absent = attachments off; `maxQuoteChars`: level 5, 0–2048, the characters of a quoted text the server keeps, `0` = no cut of the server's own, absent = the server does not read `msg.in.replyTo`), `resumeFrom` (the `seq` of the first frame the server replays on this connection; no `seq` on the `welcome` itself), `agents[]?{lane, profile, name?, about?}` (≤32, unique; the Hermes profile each lane is routed to and the lane's optional display name and description, see below) |
| `ping` | both | `{}` (every 25 s) |
| `pong` | both | `{}` |
| `ack` | D→S | `upToSeq` |
| `msg.in` | D→S | `text` (1–2048 B per frame, empty only when `attachments` is present; a text of any length: a longer one goes as parts, see "Whole `msg.in` texts" below), `attachments?[]` (level 4: 1–32 unique items `{fileId}`, each a ULID from a `POST /files/` answer, see "Attachments" below), `replyTo?{id, author, kind, text?, file?{name, size}}` (level 5: the message this one replies to; `id` ULID, `author` `user`\|`agent`, `kind` `text` (with `text`, 1–2048 B) \| `file` (with `file`: `name` 1–255 B as `msg.out.file.name`, `size` bytes); only on the frame that completes the text, never on a part with `final` false; see "Reply to a message" below), `part?`, `partOf?`, `final?` (the part fields, only on a multi-part text), `origin` `ptt`\|`wake`\|`typed` (`typed` reserved; `ptt` = any gesture that started the capture, long press or tap, so there is no `tap` value), `langHint?`, `stt?{sessionId, provider, audioMs}` (the streamed capture's metadata: `sessionId` ULID of the `voice.session`, `provider` `soniox`, `audioMs` 0–60000; absent for typed text and the clip fallback; the phone's claim, for logs only: the usage caps count the minted `sessionCapS`, never `audioMs`; the server writes it to one audit line only, T1.165b) |
| `audio.start` | D→S | `clipId`, `mime` = `audio/ogg;codecs=opus` |
| `audio.chunk` | D→S | `clipId`, `chunk` (standard base64 with padding, ≤31744 chars = 23808 audio bytes) |
| `audio.end` | D→S | `clipId`, `durationMs` (0–30000) |
| `voice.session` | D→S | `sessionId` (ULID of the capture), `origin` `ptt`\|`wake`, `followUp?` (bool; a follow-up capture of a talk session or a renewed key of a running turn; does not change the cap). Asks for a streaming speech-to-text session; one per capture |
| `voice.token` | S→D | `sessionId` + exactly one of `grant{provider, endpoint, token, expiresAt, sessionCapS, config{model, languageHints[]? ≤8, languageIdentification?, endpointDetection, maxEndpointDelayMs? 500–3000}}` or `refused{reason}` (`not_configured`\|`cap_reached`\|`rate_limited`\|`provider_error`\|`session_used`). `grant.token` is a **secret**; `grant.endpoint` is `wss://` + lower-case host + optional path; `sessionCapS` 1–18000. Ephemeral: no `seq`, never outboxed (Delivery) |
| `weather.request` | D→S | `lat` (number −90…90), `lon` (number −180…180), both rounded to 2 decimals by the phone. Asks for the current weather; the answer is one `weather.current` or `weather.unavailable` with `corr` = the request's `id` (see "Weather" below) |
| `weather.current` | S→D | `temp_c` (number −100…100, 1 decimal), `wmo_code` (integer 0–99), `is_day` (bool), `min_c?`, `max_c?` (number −100…100, 1 decimal; absent = unknown), `fetched_at` (timestamp, UTC). Ephemeral: no `seq`, never outboxed (Delivery) |
| `weather.unavailable` | S→D | `reason` `upstream`\|`invalid`\|`disabled`\|`rate`. Ephemeral: no `seq`, never outboxed (Delivery) |
| `msg.out` | S→D | `kind` `answer`\|`ack`\|`push`\|`delta`\|`heard`\|`notice`, `text` (≤2048 B; ≤512 B with `longRef`), `chatId` (`glasses:<lane>`), `final`, `notice?{kind, ref?}` (required when `kind` = `notice`, forbidden otherwise), `longRef?{id, channel, profile, status, fullText? ≤4096 B, truncated?}` — `channel` is a platform name (`glasses.long_answers.platform`, default `telegram`), `profile` a Hermes profile name; `agent?` (a Hermes profile name, `^[a-z0-9][a-z0-9_-]{0,63}$`: the profile the lane of `chatId` is routed to, see below), `file?{fileId, name, size, mime, kind, expiresAt}` (level 4: a file from the agent; `name` 1–255 B, one line, no `/`, `\`, control or bidi character; `mime` `type/subtype` ≤255; `kind` `image`\|`video`\|`audio`\|`document`; see "Attachments" below) |
| `long.status` | S→D | `id`, `status` `sent`\|`retrying`\|`failed` |
| `approval.request` | S→D | `approvalId`, `source` `hermes` (required; no other value: root-side, notify-only and phone-skill items never travel as this frame), `summary` (≤300 B), `detail?` (≤4000 B), `choices` ⊆ {`once`,`deny`} (1–2, unique) and **always containing `deny`** (`["deny"]` or `["deny","once"]`), `expiresAt`; allowlisted metadata, each optional: `profile?` (`^[a-z][a-z0-9_-]{0,31}$`), `tool?` (`^[A-Za-z][A-Za-z0-9_.-]{0,63}$`), `forText?` (≤200 B; the user's own `msg.in` text, absent when there is none), `requestedAt?` (timestamp), `cwd?` (≤512 B; phone only). No other field. The server sends `detail` only when `summary` had to be cut: the whole command (line breaks kept) when it fits 4000 B; a command over 4000 B is deny-only (`choices` `["deny"]`, `detail` its cut start). `profile` is the Hermes profile of the asking session, sent only when it matches the pattern, is served by this gateway and is not `root_side`, `rule_of_two`, `notify`, `hermes` or `system` |
| `approval.response` | D→S | `approvalId`, `choice` `once`\|`deny`, `via` `glasses`\|`phone`. The server accepts only `via` `phone`: any other `via` resolves nothing and the card stays |
| `clarify.request` | S→D | `clarifyId`, `question` (≤2000 B), `choices[]` (0–4, each ≤200 B), `detached` (bool). **No expiry field** |
| `clarify.response` | D→S | `clarifyId` + exactly one of `answer` (≤2000 B) or `dismiss: true` |
| `card.state` | S→D | exactly one of `approvalId` / `clarifyId`, `state` (see below) |
| `hud.state` | S→D | `hermes` `up`\|`degraded`, `pendingApprovals`, `unreadPushes`, `longChannel?` (platform name, or `none` when no long-answer channel is configured) |
| `agent.status` | S→D | `chatId` (`glasses:<lane>`), `state` `thinking`\|`tool`\|`approval`\|`queued`\|`streaming`\|`idle`, `step?{n, of}` (1–99 each, `n` ≤ `of`). Ephemeral: no `seq`, never outboxed (Delivery); no free string field |
| `reply.channel` | S→D | Level 3. `current` (a platform name: `glasses` = the app, else one of `channels[].platform`), `channels[]` (0–16, unique, `{platform, label}`; `label` 1–64 characters, one line, no control or bidi character; `glasses` never listed). Where agent answers go, see "Reply channel" below. Ephemeral: no `seq`, never outboxed (Delivery) |
| `reply.channel.set` | D→S | Level 3. `platform` only (a platform name: `glasses` or one of the last `reply.channel.channels`); no other field. Refused when not offered now: `error` `reply_channel_unavailable` with `corr` |
| `skill.manifest` | D→S | `manifestVersion`, `skills[]` (≤256 objects; entries validated by `skill-manifest.schema.json`, separate task) |
| `skill.call` | S→D | `callId`, `skill` (`^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$`), `args{}`, `mode` `read`\|`act`, `deadlineMs` (1–600000) |
| `skill.result` | D→S | `callId`, `status` `ok`\|`denied`\|`expired`\|`invalid`\|`error`\|`unavailable`, `output?{}`, `error?` (≤500 B) |
| `skill.cancel` | S→D | `callId` |
| `meeting.start` | D→S | Phase 4. `meetingId` (ULID), `langHints[]?` (0–8; absent or empty = auto-detect), `hintLevel` `off`\|`low`\|`medium`\|`high`, `prepTerms[]?` (≤50, each ≤100 B), `mic` = `glasses` |
| `meeting.audio` | D→S | Phase 4. `meetingId`, `seq` (per meeting), `mime` = `audio/ogg;codecs=opus` (v1 is Opus-only; PCM s16le 16 kHz only if a later measurement requires it — a schema change), `chunk` (base64, as `audio.chunk`) |
| `meeting.control` | D→S | Phase 4. `meetingId`, `action` `pause`\|`resume`\|`stop`\|`mark`\|`hint_level`, `hintLevel?` (required with `hint_level`) |
| `meeting.state` | S→D | Phase 4. `meetingId`, `state` `starting`\|`active`\|`paused`\|`finalizing`\|`done`\|`error`, `provider`, `elapsedMs`, `error?` (required with state `error`) |
| `meeting.hint` | S→D | Phase 4. `meetingId`, `hintId`, `kind` `TERM`\|`WHO`\|`ANS`\|`TODO`\|`FALSE`\|`TOPIC`, `text` (1–180 B), `ttlMs?` (1000–60000, default 10000) |
| `error` | both | `code` (snake_case ≤64), `message` (≤500 B; never secrets or message bodies) |

`config.change` is **not** a frame type: configuration changes travel as `skill.call` of built-in `config.*` skills.

**Agent names.** `msg.out.agent` and `welcome.agents` tell the phone which Hermes profile answers on a lane, so the
phone can label a message with the agent that wrote it. Both are optional and written by the server from its route
table (chat `glasses:<lane>` -> profile; no route, or a gateway that does not multiplex profiles = the gateway's own
profile, `default` on the default home), never from agent output; `welcome.agents`
holds at most one item per lane, each lane one of `welcome.lanes`. Absent means unknown: the phone shows the lane.
A lane routed to a profile the gateway does not serve gets no name (its `msg.in` is refused `lane_unrouted`). A
hand-off result arrives on the chat that created the hand-off (the Kanban notifier sends it to `glasses:<front-desk
lane>`, with no field naming the profile that did the work), so it carries the front-desk lane's profile.
Compatibility, both ways: a frame without them is valid, so a phone that reads them works with an older server; a
phone built before them refuses a body key it does not know (`invalid_frame`), so the server sends them only to a
device whose `hello.protocol` is `2` or more, and a server that ignores `hello.protocol` accepts `2`. The server keeps
each device's last `hello.protocol` in memory (none yet since the start = no names) and replays a stored `msg.out` to a
protocol-1 device without `agent`. Status: the schema, the generated types, both codecs and the server filling them
(`hermes-plugin/glasses/lane_agents.py`) are built; the phone sends `protocol` 2 and keeps each answer's name
(`android/app/.../conversation/ChatLog`); the Assistant tab shows them (`android/app/.../ui/pages/AssistantPage.kt`). The
phone sets a `msg.in`'s envelope `lane` (on every part) only to one of the live connection's `welcome.lanes`; any
other lane is refused on the phone before a frame leaves, and no `lane` means the server's `home_lane`.

**Agent display names.** A `welcome.agents` item may also carry `name` (the label the phone shows for the lane
instead of `profile`, 1-64 characters) and `about` (what the lane's agent does, 1-120 characters), both one line with
no control (U+0000-U+001F, U+007F-U+009F), line or paragraph separator or bidi override (U+202A-U+202E,
U+2066-U+2069) character, counted in code points. The server writes them only from its operator's config
(`agents.name` / `agents.about`, [docs/agent-lanes.md](../docs/agent-lanes.md)), never from agent output, only on the
items of the lanes the device holds, and leaves a key out when the lane has none (or a value the wire would refuse).
They come after `lane` and `profile`, so a positional constructor of the item keeps working, and they are part of
protocol level 2: no phone build that reads `welcome.agents` without them was released, and a level-1 phone gets no
`welcome.agents` at all. The phone shows `name`, else `profile`, else the lane, and removes those characters again
and cuts to the same bounds before showing them. Status: schema, generated types, both codecs, the server filling
them (`lane_agents.py`) and the phone's link and chat model (`LinkAgents.displayName` / `about`,
`ChatAgent.displayName` / `about`) are built; the Assistant tab and its agent picker show them.

**Voice path.** `audio.start` / `audio.chunk` / `audio.end` carry a command clip only on the **fallback** path, used
when streaming speech-to-text is not configured on the server or not available; the plugin then hands the clip to the
gateway's configured STT provider. The default path sends no audio to the server: the phone streams the command
directly to the streaming STT provider with a short-lived token minted by the plugin, and sends only the final text as
`msg.in` (with the `stt` block). The frames are defined (T1.164): at the start of one capture the phone sends
`voice.session` (`sessionId` = a new ULID, used once), the server answers with one `voice.token` carrying the same
`sessionId` — a `grant` (provider endpoint, the temporary key, `expiresAt`, the session cap, the start config) or a
`refused` with a closed `reason`. The server side is built: the mint adapter (T1.165a: a temporary key through a
secrets-broker wrapper child, plugin-side limits; `hermes-plugin/glasses/README.md`, `stt/`) and the handling of
both frames (T1.165b, `voice_session.py`; while `glasses.voice.stream_stt` is empty, every `voice.session` is
`refused{not_configured}`). The phone's link side is built (T1.445: `HermesLink.voice.requestGrant` sends one
`voice.session` and waits for its `voice.token` as long as the phone setting `voice.key_wait_ms` says (default 10 s,
T1.460; the turn's audio is kept in RAM meanwhile), `HermesLink.sendSpoken` sends the spoken `msg.in` live only);
its speech stream to the provider (T1.447) is planned. Rules of the pair, binding for both ends:

- **The token is a secret.** `voice.token.grant.token` is never logged, never stored on disk, never put in an error
  `message`, a metric label or a crash report; the phone holds it in RAM only and wipes it when the stream ends, the
  cap or `expiresAt` passes, or the device is revoked. The codecs never echo a field value in a refusal (the server's
  `FrameRejected` and `EncodeRefused` carry a fixed reason; a test pins that a rejected token is absent from both);
  producers log the frame type, `sessionId` and the outcome, never the body of a `voice.token`. The generated Kotlin
  model prints `grant.token` as `<redacted>` in its `toString` (schema marker `x-secret`), so a logged decode result
  or frame holds no token; on the server a frame is a plain dict, which no code may log or `repr`.
- **Short-lived, single-use, bound to the device** (built, T1.165a/b). The server
  mints a fresh key per `voice.session` only for the authenticated, non-revoked device that sent it (asked before every
  mint and again after it), records the `sessionId` (never the key), and sends the grant on that device's live
  connection only. One key per `sessionId`: a repeated `sessionId` (a new frame `id` included) gets
  `refused{session_used}` (the record is in memory, the last 4096 ids; a gateway restart forgets it). Who enforces
  `expiresAt`: the provider, on the key's lifetime fixed by the server at mint (config `glasses.voice.token_ttl_s`,
  default 60 s); the server copies the provider's expiry into `expiresAt`; both codecs check its
  shape and calendar only, and the phone treats it as advisory (it uses a grant at once and once; an open stream is
  bound by `sessionCapS`). `sessionCapS` is the provider's per-key maximum (18000 s for Soniox; T1.452, operator
  decision D5: no turn limit he did not ask for), whatever `followUp` says; only when the operator sets the optional
  daily limit (`glasses.voice.stream_minutes_per_day`, 0 = none, the default) is a key a metered slice of at most 60 s
  and of what is left of the day. It bounds one stream, not a turn: the phone renews keys while the user speaks. The phone ignores a
  `voice.token` whose `sessionId` or `corr` is not its open request's (no connection match, no use; a grant after the
  1.5 s wait is dropped), and uses a grant once (built, T1.445). The
  server accepts a `stt.sessionId` once, from the device that was granted it (planned; today `stt` is logged only).
- **Never replayed.** `voice.token` has no `seq` and is never outboxed: a connection that dropped between request and
  answer gets nothing, the phone treats a missing answer as "voice unavailable" and the user starts again. The server
  sends it with a live-only sender like `agent.status`; `encode` refuses a `seq` on it.
- **The phone decides where audio goes.** `endpoint` is only shape-bounded by the schema (`wss://`, lower-case host,
  no userinfo, query or fragment, ≤207 characters). The phone streams to the grant's `endpoint`, but only when the
  whole endpoint is exactly `wss://<host>/transcribe-websocket` (port 443, implicit or written) for one of the four
  speech hosts the app declares
  (`SpeechSockets.SPEECH_HOSTS`: `stt-rt.soniox.com`, `stt-rt.eu.soniox.com`, `stt-rt.jp.soniox.com`,
  `stt-rt.in.soniox.com`, the provider's real-time stream hosts of the United States, the European Union, Japan and
  India; exact names, no suffix or pattern match; built, T1.455); any other endpoint opens no connection whatever the
  server sends: the phone logs `speech: endpoint rejected host=<host>` and the turn shows the speech error screen
  (PROMPT 7). The server's grant picks the host among the four (its setting `voice.region`, `us`, `eu`, `jp` or `in`,
  selects the row of the plugin's one region table `REGIONS` in `hermes-plugin/glasses/stt/soniox_mint_worker.py`, and
  the grant carries that row's `stream_url`), so a switch between
  these regions needs no new APK; a fifth region needs a new APK, because the closed list is the security boundary.
  Moving that declaration into the talking module's `networkHosts` is planned (T1.166).
  The phone's speech socket follows no redirect: a 3xx answer to the upgrade ends that stream, so audio and the start
  message never go to a host the redirect names. A refused upgrade (any HTTP status 300-599: a redirect, a 4xx or a
  5xx) fails the turn (PROMPT 7; a phone dictation shows `Speech service refused the connection`) and asks no new key.
- **`origin`.** `ptt` stays the value for any gesture that started a capture (the glasses long press, a tap, a phone
  button): there is no `tap` value, and `msg.in.origin` is unchanged. `wake` is the wake word. Whether a capture is a
  follow-up inside a talk session is `voice.session.followUp`, not a third origin.
- **`stt` is the phone's claim.** The server uses `msg.in.stt` for one audit line only (device, `sessionId`,
  `audioMs`); the usage caps count what the server minted (`sessionCapS`), never `audioMs`, so a phone cannot refund its cap
  by reporting `audioMs: 0`. It grants nothing and authorises nothing. `msg.in` without `stt` stays valid (typed text,
  the clip fallback).
- Revocation is not a `refused.reason`: a revoked device is closed `4403` (HTTP `403` at the upgrade), the phone wipes
  the key and discards the capture.

**Weather.** The phone asks the server for the weather of one place; the server asks the weather provider, so the
provider never sees the phone's address and no key or provider host lives in the app. Rules of the three frames
(built on the server side: `hermes-plugin/glasses/weather*.py`; the phone side is a separate task):

- `weather.request{lat, lon}`: the phone rounds both to 2 decimals (about 1 km) and sends one when it wants fresh data.
  The server rounds again to 2 decimals, so every request inside one cell shares one cache entry. A coordinate out of
  range, `NaN`/`Infinity` (not JSON), a string or a boolean fails the schema or the codec: `error` `invalid_frame`, no
  weather answer. A request the server cannot use after its own checks is `weather.unavailable{reason: invalid}`.
- One answer per request, `corr` = the request's `id`: `weather.current` or `weather.unavailable{reason}` with
  `upstream` (provider error, timeout or nonsense), `invalid`, `disabled` (`glasses.weather.enabled` false) or `rate`
  (the device asked more often than `glasses.weather.per_minute` / `per_hour`). The answer is live only (no `seq`,
  never outboxed): a connection that dropped meanwhile gets nothing and the phone asks again later.
- `weather.current` carries the provider's values validated and clamped by the server: `temp_c`, `min_c`, `max_c`
  rounded to 1 decimal and clamped to −100…100, `wmo_code` 0–99, `is_day`, and `fetched_at` (UTC, `Z`) = when the
  server fetched the data (a cached answer keeps its first time, at most `glasses.weather.cache_minutes` old).
  `min_c` / `max_c` are absent when the provider gave no day range (the protocol has no `null`).
- Privacy: the server never logs or echoes the coordinates (its log lines carry a short hash of the cell), and no
  error text holds them. The data is Open-Meteo's (CC BY 4.0): the phone shows "Weather data by Open-Meteo.com" where
  it shows the weather.

**Reply channel** (protocol level 3; spec of the feature: where agent answers and hand-off results go). The server
keeps ONE operator-wide choice of where agent answers go: `glasses` (the app, always offered, the default) or one
platform the server offers now (a Hermes messaging platform that is enabled and configured and has a home channel for
the default profile; derived on the server at each read, never a list in the app). Rules of the two frames:

- `reply.channel{current, channels[]}` (S→D) tells the phone the choice in effect and the channels it may pick, by
  platform name and a display `label` only (1–64 characters, one line: no control character U+0000–U+001F,
  U+007F–U+009F, no line or paragraph separator, no bidi character U+061C, U+200E, U+200F, U+202A–U+202E,
  U+2066–U+2069; at most 16 items, unique; `glasses` is never an item). It carries no chat id, user id, home channel,
  profile or token. The server sends it right after `welcome` and after every accepted change, to every connected device
  whose `hello.protocol` is `3` or more; a level-1/2 device never gets it (it would refuse the unknown type). Ephemeral
  like `agent.status`: no `seq`, never outboxed, never replayed; a device that was offline gets the current state at its
  next `welcome`.
- `reply.channel.set{platform}` (D→S, level 3) is the phone's pick: `platform` only (`additionalProperties: false`, the
  platform pattern `^[a-z][a-z0-9_-]{0,31}$`), so a pick can never name a chat, user, address or profile; an extra field
  or a value off the pattern (`Telegram`, `glasses ` with a space) is `invalid_frame` and changes nothing. A pick that is
  `glasses` or offered now is stored, then `reply.channel` goes to every connected level-3 device. Otherwise the server
  answers `error` `reply_channel_unavailable` (connection-scoped, no `seq`, `corr` = the `reply.channel.set` frame's
  `id`), keeps the choice unchanged and sends that device a `reply.channel` with the unchanged state.
- `msg.out.longRef` (level 1, unchanged) is the pointer the server puts on the app's one-line note when an answer went
  to another channel.

Status: the two frames, the generated types and both codecs (the seq rules and the label's bidi rule) are built; the
server side (the offered list, the stored choice, the sends) and the phone side (the Settings row) are planned (rows
of the reply-channel spec).

**Attachments** (protocol level 4). Any file goes from the phone's chat to the agent and back; the BYTES never travel
on the WebSocket: they go over HTTP `/files/` (below), and the frames carry only ids and display metadata. Three
fields, all optional, so a frame without them is valid at every level:

- `welcome.limits.maxUpload` (integer bytes, 0…2^53−1): the largest file `POST /files/` takes (the server's setting
  `attachments.max_upload_bytes`); `0` = no cap of the server's own (the edge's body cap still applies); absent =
  attachments are off. The phone refuses a pick over it before any upload.
- `msg.in.attachments[]` (1–32 items, unique, each exactly `{fileId}`, a ULID from a `201` answer of `POST /files/`):
  the files sent with this text; `text` may then be empty (without `attachments` it needs at least 1 character, as
  before). The server checks each `fileId` belongs to the sending device, is unused and not expired; otherwise it
  answers `error` `attachment_unknown` (connection-scoped, no `seq`, `corr` = the `msg.in` id) and hands nothing on.
- `msg.out.file{fileId, name, size, mime, kind, expiresAt}` (server-written): a file from the agent; `text` is its
  caption or the server's one-line `File: <name>`. `name` is the server-sanitised display name (1–255 UTF-8 bytes,
  one line: no `/`, no `\`, no control character U+0000–U+001F, U+007F–U+009F, no line or paragraph separator, no
  bidi character U+061C, U+200E, U+200F, U+202A–U+202E, U+2066–U+2069); `size` bytes 0…2^53−1; `mime` `type/subtype`
  without parameters (≤255 characters, `$defs/mediaType`), a label and the viewer intent's type only, never
  trusted; `kind` `image`\|`video`\|`audio`\|`document` (`$defs/fileKind`, set by the server from the bytes, never the
  phone's word); `expiresAt` when the server deletes it. The phone fetches it with `GET /files/<fileId>` from its
  configured server: a frame never carries a URL or host, and the file is stored and opened by `fileId`, never by
  `name`.

Compatibility: a phone below level 4 refuses an unknown body key (`invalid_frame`), so the server sends
`maxUpload` and `file` only to a device whose `hello.protocol` is `4` or more; a lower device gets no `maxUpload` and,
for a file from the agent, the `msg.out` `text` line without `file`. A `msg.in` with `attachments` from a device whose
`hello.protocol` is below 4 is the server's to refuse. Status: the fields, the generated types, both codecs (the
patterns of `name`, `mime` and `fileId`, the 32-item bound and the 255-byte limit of `name`) and the fixtures are
built; on the server the level gating of `maxUpload` (`server_session.max_upload`) and of `file` (a lower device
gets the answer without `file`, live and on replay: `hermes-plugin/glasses/lane_agents.py`) is built; the rest of the
server side and the phone side are rows ATT-4 and ATT-5 of the attachments spec.

**Reply to a message** (protocol level 5). The operator quotes one message of the chat (his own or the agent's) in
his reply; the agent then sees Hermes' own reply context, as for a Telegram reply. Two fields, both optional, so a
frame without them is valid at every level:

- `welcome.limits.maxQuoteChars` (integer 0–2048, server-written): the server reads `msg.in.replyTo` and keeps at
  most this many characters (code points) of its quoted text (the server's setting `reply.quote_max_chars`, default
  500); `0` = no cut of the server's own (the 2048-byte bound below still applies); absent = the server does not read
  `replyTo` (an older plugin, or a device below level 5). The phone sends `replyTo` only while it is present and cuts
  the quote to it; without it the phone puts the quote into `text` itself (its fallback).
- `msg.in.replyTo{id, author, kind, text?, file?{name, size}}`: `id` = the ULID of the quoted message as the phone
  stored it (the envelope `id` of its `msg.in` part 0, or of the first `msg.out` frame of an answer; a phone-made
  ULID for a message that never had one); `author` `user` (the operator's own message) \| `agent` (the agent of this
  chat); `kind` `text` carries `text` (1–2048 UTF-8 bytes, the quoted text as the phone holds it, cut on a code-point
  boundary) and no `file`; `kind` `file` carries `file{name, size}` (the rule of `msg.out.file.name`, `size` bytes)
  and no `text`. No other key (`additionalProperties: false` on both objects). It rides only on the frame that
  completes the text: a one-frame text, or the last part of a multi-part text (`final` true); a part with `final`
  false that carries it is `invalid_frame`.

What the server does with it (built, `hermes-plugin/glasses/reply_quote.py`, `adapter_router.py`): for a device whose
last `hello.protocol` is 5 or more, the Hermes `MessageEvent` of the message gets `reply_to_message_id` = `id`,
`reply_to_text` = the quoted text with control characters removed (U+0000–U+001F except tab and line feed, U+007F–U+009F)
and cut to `reply.quote_max_chars` code points (a cut text ends with `…`), or `File: <name> (<size> bytes)` for a
file, and `reply_to_is_own_message` = (`author` is `agent`). Hermes then writes `[Replying to: "<text>"]` (for
`agent`: `[Replying to your previous message: "<text>"]`) above the operator's text for the agent. Nothing else reads
it: the server never routes, authorises, looks up or stores anything by `id` or `author` (the event's `user_id` stays
the authenticated device, the lane comes from the envelope as before), never renders or runs `text` (Markdown or HTML
in it stay literal characters for the agent) and logs the `id` only, never the text. A device below level 5 that
sends `replyTo` anyway: the field is ignored and the message goes on without reply context (one log line with the
`id`); it is not refused, because the operator's own text must not be lost for a quote, and there is no error code
the phone needs to learn. A quote that is empty once cleaned gives no reply context. Compatibility: a phone below
level 5 refuses an unknown body key, so `maxQuoteChars` goes only to a device whose `hello.protocol` is 5 or more; a
server below level 5 refuses a `msg.in` with `replyTo` (`invalid_frame`), which is why the phone waits for
`maxQuoteChars`. The phone side (the swipe, the quote bar, sending `replyTo`) is planned (row REPLY-PHONE).

`meeting.audio` belongs to an earlier meeting design in which the server relayed the audio; in the planned meeting
mode the phone streams to the provider directly and sends transcripts, and that frame is to be replaced.

### Card states

| card | allowed `state` |
|---|---|
| approval (`approvalId`) | `answered`, `expired`, `answered_elsewhere` |
| clarify (`clarifyId`) | `answered`, `answered_elsewhere`, `detached`, `dismissed` |

Approvals expire fail-closed. Clarify cards never expire: `detached` means Hermes moved on without an answer (the card
stays answerable; the answer becomes a new `msg.in`), `dismissed` means the operator dismissed it
(`clarify.response` with `dismiss: true`). The schema rejects `expired` for a clarify card and `detached`/`dismissed`
for an approval card.

## Delivery

One rule, used by the field table above and by both codecs:

- **S→D-only types** (except `welcome`, `agent.status`, `reply.channel`, `voice.token` and the `weather.*` answers) always carry `seq` and stay in the server outbox until acked (`ack.upToSeq`; TTL 24 h, max 500
  per device; overflow drops the oldest unpinned frames, `push` first, and stores `error` `outbox_overflow`; pending
  approval and clarify cards are exempt from TTL and eviction; built, T1.09b).
- **`ping` / `pong`** (keepalive, both directions) never carry `seq` and are never outboxed. The schema rejects `seq`
  on them.
- **`welcome`** (the server's answer to `hello`, S→D only) is outside the numbering: it never carries `seq`, is never
  stored in the outbox and is never replayed; each connection gets a fresh one. The schema rejects `seq` on it, and the
  codec refuses a `welcome` that arrives from the device. `resumeFrom` tells the device where the numbered frames
  resume: the `seq` of the first frame replayed on this connection, or the next `seq` the server will assign when
  nothing is queued, at most 2^53 − 1 (built, T1.09b; the replayed frames follow the `welcome` in `seq` order).
- **`agent.status`** (S→D only) is ephemeral like `welcome`: it never carries `seq`, is
  never stored in the outbox and is never replayed; a frame that cannot be sent on the live connection is dropped. The
  schema rejects `seq` on it and the server's `encode` refuses it with `seq`. Built (T1.351a): the frame, the codec
  rules (`n` ≤ `of` too) and `hermes-plugin/glasses/agent_status.py` (per-chat limit 1 frame per 350 ms, newest wins;
  live send to the devices of the chat's lane, never the outbox). Built (T1.351c, `status_wiring.py`): the Hermes
  hooks of a glasses session map to states (turn start, `pre_llm_call`, `post_tool_call` -> `thinking`;
  `pre_tool_call`, `post_approval_response` -> `tool`; `pre_approval_request` -> `approval`; `on_stream_start` ->
  `streaming`; turn end -> `idle`), at most 3 frames per device in any second across its chats, and the snapshot of
  the device's lanes right after `welcome`, before the replayed frames (`idle` for an unseen lane; exempt from the
  cap). The pinned Hermes has no plan hook, so `step` stays absent; `queued` is not sent.
- **`voice.token`** (S→D only) is ephemeral and secret: it never carries `seq`, is never stored in the outbox and is
  never replayed (a stale token is useless, and a secret must not sit in a database for 24 h). The schema rejects `seq`
  on it, the server's `encode` refuses it with `seq`, and the codec refuses a `voice.token` that arrives from the device.
  Built (T1.164, T1.165b): the frame, its codec rules and the live-only sender; a `voice.session` (D→S) gets one
  answer per `sessionId` (a repeat, a new frame `id` included, is `refused{session_used}`; the dedupe by `id` is for `msg.in` only).
- **`error`** is the only type where `seq` is optional. An S→D `error` that reports a state the device must not miss
  (e.g. `outbox_overflow`) carries `seq` and is outboxed like any S→D frame; a connection-scoped S→D `error` sent just
  before a close (e.g. `unsupported_version`) has no `seq` and is not outboxed. A D→S `error` never has `seq`. A
  provider-failure `error` (`rate_limited`, `out_of_credits`, `provider_down`, `provider_error`; T1.351b) is
  connection-scoped: the server's `encode` refuses a `seq` on it and it is never outboxed.
- **`weather.current` / `weather.unavailable`** (S→D only) are live answers to one `weather.request`: no `seq`, never
  stored in the outbox, never replayed; the schema rejects `seq` on them and the server's `encode` refuses it.
- **`reply.channel`** (S→D only, level 3) is ephemeral like `agent.status`: no `seq`, never stored in the outbox, never
  replayed; the schema rejects `seq` on it, the server's `encode` refuses it with `seq`, and the codec refuses a
  `reply.channel` that arrives from the device. `reply.channel.set` is D→S only and, like every D→S frame, never has
  `seq`.
- **D→S frames** never carry `seq`; they are processed at most once (dedupe by `id` within 10 min). Built for `msg.in`
  (T1.08): in memory per device, at most 1024 ids, forgotten on a restart; a repeated `id` is dropped without an
  answer (a durable dedupe with a receipt is T1.168, planned).

The schema cannot see the direction of a frame, so the codec (T1.06 on the server, the Android codec on the phone)
rejects `seq` on any D→S frame, including `error`; the server's `encode` also refuses every D→S-only type (reason
`direction`). On reconnect the server replays every outboxed frame after
`hello.lastAckedSeq`; the device de-duplicates by `seq`.

## WebSocket close codes

| code | name | meaning |
|---|---|---|
| `4400` | `unsupported_version` | envelope `v` / `hello.protocol` not supported (sent after an `error` frame). The phone handles it (stops, asks for an app update); the server does not send it yet (planned) |
| `4401` | `unauthorized` | device token or client-certificate fingerprint missing/invalid, detected after the WebSocket upgrade. The phone handles it (no automatic reconnect, nothing wiped); the server does not send it today: it checks the credentials before the upgrade and answers `401` (below) |
| `4403` | `revoked` | the device was revoked: sent at once to a connected device (transport aborted if the close handshake takes >500 ms) and to every reconnect attempt that reaches the upgrade. Built (T1.63a, `hermes-plugin/glasses/connections.py`, `revoke.py`): every close of a connection marked revoked is `4403`, whatever started it |
| `4409` | `replaced` | a newer connection for the same device took over (one connection per device). The client must not reconnect automatically sooner than 60 s and shows "connected elsewhere"; an app instance that itself holds the newer connection just drops the old socket. Built (T1.07c, `hermes-plugin/glasses/connections.py`): the old connection is closed with this code (transport aborted if the close handshake takes >500 ms) and anything queued for it is dropped; frames sent from then on go only to the new connection |
| `4410` | `reconnect` | the server asks the phone to reconnect now: the session's certificate was superseded or its granted lanes changed. Not a revocation: the phone wipes nothing, shows no banner and reconnects at once, outside its backoff (at most every other time unless the closed connection was up 60 s); the new `welcome` carries the current lanes and agents. Built for the lanes: with `lanes_live_refresh` on (the default) the server closes a session with this code, reason `lanes changed`, within about a second of a `devices.json` read that grants its device another lane set than the session was admitted with (`hermes-plugin/glasses/connections.py` `close_regranted`, fed by the `revoked_ids.py` poll; also right after the upgrade when the poll's current read already differs); a revoked device gets `4403` instead. The certificate case is not sent yet (planned) |
| `1000` | `normal` | standard RFC 6455 normal close |
| `1001` | `going_away` | standard RFC 6455: server shutdown / restart (built, T1.07c: every connection gets it on shutdown, also a device whose upgrade completes after shutdown began); also every connection while the plugin cannot read the signer's `devices.json` (missing, unreadable, malformed, wrongly owned, loose mode; built, T1.63c: the live sessions when the bad file is found, and every upgrade that completes until a valid file is read). Not a revocation: the phone wipes nothing and reconnects with its normal backoff; while the file stays bad the reconnect is answered `503` with `Retry-After` (the phone backs off and tries again, no re-enrol) |
| `1008` | `policy_violation` | standard RFC 6455: the connection exceeded its inbound byte budget (128 KiB per second, burst 128 KiB, each frame charged at least 256 bytes, WebSocket protocol pings included); the frame is not decoded or dispatched. Also a frame the connection's send queue refuses (full or ending): the outbox keeps it and replays it after the reconnect (built, T1.09b). T1.09c will also use it for the hello and idle deadlines (planned, not built) |
| `1009` | `message_too_big` | standard RFC 6455: frame over the size limit |
| `1011` | `internal_error` | standard RFC 6455: the server failed while handling a frame of this connection (the dispatch of a frame, or the outbox at `hello`, e.g. a registry read that failed inside it); nothing more is handled on it. Not a revocation: the phone wipes nothing, emits no `Revoked` and reconnects with its normal backoff |
| `1013` | `try_again_later` | standard RFC 6455: the server could not check the device for its `hello` (a changed `devices.json` it cannot read, or the outbox's revocation sweep that the `hello` waited for could not read the registry, T1.248); nothing was welcomed or replayed and the queued frames are kept for the next `hello`. Not a revocation: the phone wipes nothing, emits no `Revoked` and reconnects with its normal backoff |

Authentication that fails **before** the upgrade (the server checks credentials on the HTTP upgrade request) is
answered with an HTTP status and never reaches a close code; the `44xx` codes are for failures after the upgrade. The
check is built (`hermes-plugin/glasses/server_auth.py`, T1.07a) and called by the WebSocket server (`server.py`, session in `server_session.py`, T1.07b; served on the edge's unix socket only). A peer the server's own check refuses gets the unknown-path
`404` for every method (also `POST /ws`); an allowed peer gets `405` for any method but `GET`.
Every body is fixed JSON (`Content-Type: application/json`), never a token, hash, fingerprint or error text, and only the
revoked answer carries `device_revoked`:

| status | body | when |
|---|---|---|
| `503` | `{"error":"unavailable"}` | the server's allow-all gate is open, or its check fails or does not answer within 5 s: checked after the peer, the client certificate and the upgrade cap and before the token and any registry read (the order is peer, certificate, cap, gate, token, registry), so while the gate is open a request without a valid certificate still gets `401`; also the client certificate already has 8 upgrades in flight (T1.07c, T1.184c: refused before the gate and any registry read; the cap counts upgrades in flight per verified client certificate, so one certificate at the cap does not hold back another; how often one certificate reaches the plugin is the edge's: we recommend a `limit_req` zone keyed on `$ssl_client_fingerprint`, e.g. 30 r/m, burst 10 for `/ws`, status 429) or the server's registry reads are saturated (a flood of upgrades) or the injected revocation check raised or answered something other than a boolean (the device is not wiped; also when the server cannot read a changed `devices.json`: an upgrade that meets its re-read waits for it, at most 2 s, and is refused only when that read fails or times out or the file changed again during it, T1.248), or the server cannot read the device registry at its lookup (missing, unreadable, malformed, wrongly owned, loose mode, any read error; T1.63c: the phone backs off and reconnects instead of re-enrolling); every `503` of `/ws` carries `Retry-After: 5` (seconds; the gate bound) |
| `401` | `{"error":"unauthorized"}` | `Authorization: Bearer <token>` missing, repeated, over 512 bytes or of the wrong shape (a token is 1-256 of `A-Za-z0-9_-`: refused before any registry read); no forwarded client certificate, or one that does not verify against the signer's device CA bundle (checked before the upgrade cap and any registry read; a forwarded fingerprint header is never read); wrong token; the certificate of another device; a registry lookup that fails other than by a read error (an answer of the wrong type, an unexpected exception; fail closed) |
| `403` | `{"error":"device_revoked"}` | the device is revoked (registry entry, tombstoned fingerprint, or revoked while the server runs; an exact `true` answer of the revocation check): the phone wipes on this marker, an unmarked `403` wipes nothing (built on the phone: `RevocationMarker`, T1.24d, marks only media type `application/json` (ASCII, any case) with at most `charset=utf-8` and a body of at most 1 024 bytes, read through a cap, that is one strict JSON object whose `error` is exactly `device_revoked`) |

After the upgrade (built in T1.07b, `hermes-plugin/glasses/server_session.py`): the first frame must be `hello`, answered by
`welcome` (no `seq`; `resumeFrom` is the `seq` of the first frame replayed, else the next `seq`, at most 2^53 − 1, and the queued frames follow it in `seq` order, T1.09b); `ping` is
answered by `pong` (a server-initiated `ping` every 25 s is planned); a rejected frame gets the `error` frame below and the
session stays up; a message of up to 65 536 bytes (the `maxFrame` of `welcome`) is accepted and a larger one closes with `1009`; each connection has an inbound byte budget (128 KiB per second, burst 128 KiB, every frame charged at least 256 bytes, counted on the received bytes before the frame is decoded) and a frame over it closes the connection with `1008`; WebSocket protocol pings (opcode 9) are frames too: the server loop charges each one, then answers it with a pong of the same payload (a pong from the device is ignored), so a flood of pings is closed `1008` like any other flood while a phone's keepalive pings (e.g. OkHttp `pingInterval`) keep working; a frame of a device revoked in the plugin's deny overlay or by the signer, or one whose revocation check
fails, is dropped and never acknowledged, and a revoked device is closed with `4403` (T1.248: the plugin re-reads the signer's `devices.json` as soon as
its stat (mtime, ctime, size, inode) changes, found by a frame's own check or by a stat poll every 0.5 s, off the event loop on a worker of its own and
bounded by 2 s; a frame or upgrade that meets that re-read is held until it ends, not dropped (a second change of the file during that read: the frame is dropped, the upgrade answered `503`); while a changed file cannot be read (retried at most once a
second, a newer version at once) every frame of a device not already known as revoked is dropped and a `hello` is closed `1013`; a device a re-read finds
revoked is closed `4403` at once, an idle session too, within about a second of the signer's write; an idle session of a device revoked only in the
plugin's deny overlay is cut by `revoke_now` when it is revoked (T1.63a, through `close_device(deviceId, 4403)`, T1.07c). Every frame the
server sends goes through the connection's one send queue and writer task (protocol pongs aside: the frame loop writes
them directly), so closing a connection discards what is queued and the writer task writes nothing after the close frame.

## Error codes used so far

`unsupported_version`, `outbox_overflow`, `lane_forbidden`, `lane_unrouted`, `parts_broken`, `provider_down` (meeting state),
`reply_channel_unavailable` (level 3: a `reply.channel.set` naming a platform the server does not offer now; connection-scoped,
no `seq`, `corr` = the set frame's `id`; see "Reply channel"), `attachment_unknown` (level 4: a `msg.in` whose
`attachments` name a `fileId` that is unknown, of another device, expired or already used; connection-scoped, no `seq`,
`corr` = the `msg.in` id, nothing is handed on; see "Attachments").
New codes must match `^[a-z][a-z0-9_]{0,63}$`.

Provider failures (T1.351b, `hermes-plugin/glasses/provider_errors.py`) use a closed list, the schema's
`$defs/providerErrorCode`: `rate_limited`, `out_of_credits`, `provider_down` (also the meeting-state code) and
`provider_error` for any other or unknown provider failure. They go in connection-scoped `error` frames: no `seq` (the
codec refuses one on these four codes; other server `error` frames keep the optional `seq`), no `corr`, and a fixed
`message` per code. `message` is free text for logs only: the device shows its own word for the code and never the
message, and the provider's own error text never enters the frame. A code outside the list is refused at encode. The
mapping takes the Hermes failure reason (`FailoverReason`, as stamped on a failed turn result): `rate_limit` and
`upstream_rate_limit` -> `rate_limited`, `billing` -> `out_of_credits`, `overloaded`, `server_error` and `timeout` ->
`provider_down`; else the HTTP status: 429, 402, 5xx; else `provider_error`. Built (T1.351c): the plugin holds the
last `api_request_error` of a glasses turn (reason and status only), a later successful call or the next turn start
clears it, and at turn end the held failure is sent once, live, before the `idle` status.

`lane_forbidden` and `lane_unrouted` answer a `msg.in` (built, T1.08, `hermes-plugin/glasses/inbound.py`): its lane
(or the server's `home_lane` when it names none) is not one of the device's lanes or of the server's `lanes` (`lanes:
[]`: the device's lanes only) (`lane_forbidden`), or is routed to a Hermes profile the server does not serve
(`lane_unrouted`). The `error` is
connection-scoped (no `seq`), `corr` is the `msg.in` id, the `message` is fixed per code; the message is not handed
on. An accepted `msg.in` gets no frame back.

### Whole `msg.in` texts

A `msg.in` text has no length limit (T1.454; the old 2000-byte cut is gone). One frame carries at most 2048 UTF-8
bytes of `text`, the same part size as `msg.out` (T1.452). A longer text goes as consecutive `msg.in` frames, split by
the phone on code points (never inside a character): part 0 has `part` 0 and `final` false; part k > 0 has `part` k,
`partOf` = the envelope `id` of part 0, and `final` false except on the last part. A text that fits one frame carries
none of the three fields. Every part has its own envelope `id` (the dedupe is per frame `id`). The server
(`hermes-plugin/glasses/inbound_parts.py`, `inbound.py`) keeps at most one open text per device and hands the joined
text on once, in order, when its last part arrives, with the `id` of part 0 as the message id (the id the phone's
send returned). A part that does not continue the open text (no open text, another `partOf`, a skipped or repeated
index under a new `id`, another lane), part fields that disagree, or a new text while one is open refuse the open
text: an `error` `parts_broken` (connection-scoped, no `seq`, `corr` = the `id` of its part 0) and nothing is handed
on; every frame id of the refused text is released, so the phone may send it again. Nothing limits the number of
parts: the connection's inbound byte budget (128 KiB/s) paces a device.

The server-side codec (`hermes-plugin/glasses/envelope.py`) refuses a D→S frame with one of the codes below; its
`error_frame` builds the matching `error` frame without `seq` or `corr` (`server_session.py` sends it, T1.07b; no
listener yet). The checks run in the order of the module docstring; the first one that fails decides the code. The
`message` is fixed per code and never echoes input.

| code | rule that yields it |
|---|---|
| `frame_too_large` | payload over its frame cap (see *Frame caps* below) |
| `frame_too_deep` | the raw nesting pre-scan, or an open field (`skill.call.args`, `skill.result.output`, a `skill.manifest.skills[]` item) nested deeper than 32 |
| `invalid_text` | bytes that are not UTF-8; a string or key that is not Unicode scalar values (lone surrogate) |
| `invalid_json` | not one JSON text; `NaN`/`Infinity`; a number literal too large for a finite float (`1e999`); a key repeated in one object |
| `invalid_frame` | fails the envelope schema; Feb 29 of a common year; a non-integer spelling (`1.0`, `1e0`) in an integer field; `seq` on a D→S-only type, `ping`, `pong`, `welcome`, `agent.status`, `reply.channel`, `voice.token`, `weather.current` or `weather.unavailable`, and an S→D-only type (those six excepted) without `seq` (the schema refuses these first); a first frame that is not `hello`, and a second `hello` on one connection (session rules of `server_session.py`, the session stays up) |
| `invalid_seq` | `seq` on a device-sent `error`, or on an S→D-only type sent by the device (the schema requires `seq` there, so only the direction rule can refuse it; a `welcome` has no `seq`, so the direction rule refuses the one without; the same for `agent.status` and `voice.token`) |
| `field_too_long` | a string over its UTF-8 byte limit (limits table) |

## Limits and validation notes

**Frame caps** (bytes of the UTF-8 WebSocket payload): 64 KiB (65536 B) for every frame, checked by the codec
*before* JSON parsing; 32 KiB (32768 B) for `audio.chunk` and `meeting.audio`, checked before parsing when the raw
text spells the top-level `"type"` key and value verbatim, and after parsing when they are spelled with `\u`
escapes (the escaped spelling is refused there, so it gains nothing). Both refusals are `frame_too_large`.

**String limits are UTF-8 byte limits.** Both stacks measure a string as the number of bytes of its UTF-8 encoding
(Python `len(s.encode("utf-8"))`, Kotlin `s.encodeToByteArray().size`) — never code points, never UTF-16 units
(`String.length`), never graphemes. The codec (T1.06 on the server, the Android codec on the phone) enforces them
after parsing. JSON Schema cannot count bytes: each `maxLength` in the schema is the same number used as a
**code-point** bound, which is conservative (a string within N bytes has at most N code points, so the schema never
rejects a string the byte rule accepts). Producers truncate on a code-point boundary.

| field | max UTF-8 bytes |
|---|---|
| `msg.in.text` | 2048 |
| `msg.in.replyTo.text` | 2048 |
| `msg.in.replyTo.file.name` | 255 |
| `msg.out.text` | 2048 |
| `msg.out.text` with `longRef` | 512 |
| `msg.out.longRef.fullText` | 4096 |
| `msg.out.file.name` | 255 |
| `approval.request.summary` | 300 |
| `approval.request.detail` | 4000 |
| `approval.request.forText` | 200 |
| `approval.request.cwd` | 512 |
| `clarify.request.question` | 2000 |
| `clarify.request.choices[]` | 200 |
| `clarify.response.answer` | 2000 |
| `meeting.start.prepTerms[]` | 100 |
| `meeting.hint.text` | 180 |
| `error.message` | 500 |
| `skill.result.error` | 500 |
| `hello.appVersion`, `hello.glasses.model`, `hello.glasses.fw`, `meeting.state.provider` | 64 |
| `audio.chunk.chunk`, `meeting.audio.chunk` (base64, ASCII) | 31744 |

**Every schema-valid frame fits its cap**, even when the serialiser escapes every non-ASCII character as `\uXXXX`
(12 bytes for an astral code point such as an emoji; 6 bytes for an escaped control character). The test
`test_worst_case_frame_fits_cap` derives the worst case per type from the schema itself. Assumption: printable ASCII
in patterned fields (ids, lanes, base64) is not escaped. Exception: the open objects `skill.call.args`,
`skill.result.output` and `skill.manifest.skills[]` items are bounded only by `maxProperties` at their top level;
their size is bounded by the frame cap and their nesting depth by the codec (max depth 32). Second exception: a
`welcome` with 32 agents whose `name` and `about` are all at their limit of astral characters is 77 KB when every
character is escaped; as the server sends it (raw UTF-8, at most 4 bytes per character) it stays under half the cap,
and the size tests count these two fields that way. The same holds for the `label` of `reply.channel.channels[]`
(16 labels of 64 characters; about 13 KB even when every character is escaped, under the cap either way).

Other rules:

- Strings use `maxLength`, arrays `maxItems`, numbers `maximum`; open objects use `maxProperties`.
- Every `$`-anchored `pattern` also carries `"not": {"pattern": "[\\n\\r\\u0085\\u2028\\u2029]"}`: Python `re` lets `$`
  match before a trailing `\n`, and `java.util.regex` (without `UNIX_LINES`) also before `\r`, `\r\n`, `\u0085`,
  `\u2028`, `\u2029`.
- Display fields of approval and clarify cards (`approval.request.summary`, `.detail`, `.forText`, `.cwd`,
  `clarify.request.question`, `.choices[]`) reject Unicode bidi control characters (U+061C, U+200E, U+200F,
  U+202A–U+202E, U+2066–U+2069), so
  text on the glasses cannot be visually reordered to disguise what is being approved. Other text fields accept them.
- `format` is not used (not asserted by default validators). Timestamps use a `pattern` that checks RFC 3339 field
  ranges: month 01–12, day 01–31/30/29 by month (Feb 29 in a non-leap year is left to the codec), hour 00–23,
  minute and second 00–59 (no leap second), 1–9 fraction digits, offset `Z` or `+hh:mm`/`-hh:mm` up to ±14:00.
- The codec also rejects strings that are not valid Unicode scalar values (lone surrogates).
- JSON parsing is strict: a key repeated in one object is `invalid_json`, because parsers differ on which duplicate
  wins (a parser differential: the phone and the server could read different frames); so are `NaN`/`Infinity` and
  a number literal too large for a finite float (`1e999`). Integer fields (`v`, `seq`, `durationMs`, ...) must be
  integer literals: `1.0` or `1e0` passes the schema but is `invalid_frame`. The only fields typed `number` (a
  decimal is data there) are `weather.request.lat`/`lon` and `weather.current.temp_c`/`min_c`/`max_c`
  (`NUMBER_FIELDS` in `envelope_rules.py`); the generated Kotlin types read them as `Double`, and the byte size of
  such a literal is bounded by the frame cap (both encoders write the shortest form, at most 24 characters). Python's `json` also refuses a control
  character below U+0020 inside a string, a bare value that is not `true`/`false`/`null`/an RFC 8259 number (`ptt`,
  `01`, `+1`, `'x'`), an integer literal of more than 4300 digits (the interpreter's default limit) and whitespace other than space, tab, LF and CR.
- Kotlin decoder: the phone reads frames only with the generated `decodeEnvelope` (`Envelope.kt`), which refuses
  everything in the previous bullet and the nesting rule below (more than 35 open brackets), an explicit `null`, a
  quoted number or boolean, a non-integer spelling and an integer outside its schema bounds; `1e999` is refused (not a
  finite number) and `1e-999` is accepted, as in Python. Both stacks run the `raw-invalid/` and `lexical.json` cases.
  It is **not** equivalent to the Python codec in these known gaps (the `invalid/` and `codec-invalid/` fixtures it
  still accepts are listed by rule in the Kotlin tests, and a test fails when one starts or stops being refused):
  lane pattern, id pattern, base64 pattern, timestamp pattern, provider field pattern (the `voice.token` endpoint,
  token and model), approval profile pattern, agent profile pattern (`msg.out.agent`), agent label pattern
  (`welcome.agents[].name` / `.about`), channel label pattern (`reply.channel.channels[].label`), platform pattern
  (`reply.channel.set.platform`, `reply.channel.current` and `.channels[].platform`), file name pattern
  (`msg.out.file.name`, `msg.in.replyTo.file.name`), media type pattern (`msg.out.file.mime`), item count (the `minItems`, `maxItems` and
  `uniqueItems` of an array, e.g. `reply.channel.channels`, `msg.in.attachments`), one-value enum (`approval.request.source`), contains deny (an
  `approval.request.choices` without `deny`), bidi control characters, string length, conditional keywords, seq
  direction, number range (the `minimum` / `maximum` of the `weather.*` numbers), UTF-8 byte limit,
  calendar of ts, lone surrogate, depth 32 of an open field, and the frame
  size cap (the transport's job). Its error messages differ from the codec's. The phone's frame codec (`decodeIncoming`
  and `encodeOutgoing`, `android/protocol/.../codec/`, T1.18a) runs `decodeEnvelope` first and then closes these gaps
  with the refusal codes of the table above: the frame caps before any parse, lone surrogates (`invalid_text`), the
  patterns with their `maxLength` (checked before the pattern, so the work per field is bounded), every `const`
  (`audio.start.mime`, `meeting.audio.mime`, `meeting.start.mic`, `clarify.response.dismiss` = true,
  `voice.token.grant.provider` and `msg.in.stt.provider` = `soniox`; the one-value enum `approval.request.source` =
  `hermes`), `maxItems`
  (`welcome.lanes` 32, `welcome.agents` 32, `reply.channel.channels` 16, `msg.in.attachments` 32, `approval.request.choices` 2, `clarify.request.choices` 4, `skill.manifest.skills` 256,
  `meeting.start.langHints` 8, `meeting.start.prepTerms` 50, `voice.token.grant.config.languageHints` 8), `maxProperties` (`skill.call.args` 64,
  `skill.result.output` 256, each `skill.manifest.skills[]` item 64), bidi controls and the card, `longRef`,
  `voice.token` (exactly one of `grant` and `refused`), `approval.request.choices` (`contains: deny`) and `msg.in`
  (an empty `text` only with `attachments`; `attachments` non-empty and unique; `replyTo` with a non-empty `text` for `kind` `text`, a `file` for `kind` `file`, never on a part with `final` false)
  keywords (`invalid_frame`), `seq` direction, the `minimum` / `maximum` of the `weather.*` numbers (`invalid_frame`),
  depth 32, the UTF-8 byte limits (`field_too_long`) and Feb 29. A
  repeated key is `invalid_frame` there (the generated decoder does not say which rule it broke), and the phone
  sends no `error` frame for a refused server frame, so the code is only logged. Not checked on the phone, which
  accepts these frames and the server refuses them: `minLength` of the strings no pattern bounds from below (e.g.
  `hello.appVersion`, `clarify.response.answer` or `audio.chunk.chunk`; 15 fields in all, `msg.in.replyTo.text` aside, which the frame codec checks, counted
  from the schema; the corpus has no empty-string case for one of them, `skill.result.error`, a known gap), `minItems`
  (none left on its own: an empty `approval.request.choices` fails the `deny` rule above), `uniqueItems` (`welcome.lanes`, `welcome.agents`, `approval.request.choices`,
  `meeting.start.langHints`, `voice.token.grant.config.languageHints`) and the keywords that tie the fields of `msg.out` `notice`, `meeting.control`,
  `meeting.state` and `clarify.response` together. For a frame with two faults the phone's code can differ from the
  server's (a float beside a bad `seq`, an oversize string beside a `seq` fault); both refuse. The differential test
  (`CodecDifferentialTest`, 6 783 frames against the server codec, `envelope.py`) pins every such difference.
- Nesting depth of the open objects `skill.call.args`, `skill.result.output` and each `skill.manifest.skills[]` item
  (codec, max 32) is counted from the named value: the value itself (the `args` object, the `output` object, one
  `skills[]` item) is level 1, each nested object or array adds 1, scalars add none; depth 33 is rejected
  (`frame_too_deep`). This per-field count is authoritative. The codec's raw pre-scan of the whole frame is only a
  coarse recursion guard and uses the largest enclosing offset (envelope object, `body` object, `skills` array = 3),
  so it allows up to 35 nested open brackets (`{`/`[` outside strings) for any frame and rejects 36. Fixtures:
  `s2d-skill-call-args-depth-32/33`, `d2s-skill-result-output-depth-32/33`, `d2s-skill-manifest-item-depth-32/33`.
- `msg.out.longRef.truncated` (boolean, optional, requires `fullText`): `true` means `fullText` holds only the start
  of the answer (cut at 4096 B on a code-point boundary) and the phone shows `truncated — full text in <channel>`;
  absent means `fullText` is complete or absent. Producers omit `truncated` rather than send `false`; consumers
  accept both (absent and `false` both mean complete).

## HTTP `/enroll`

Enrolment is the one HTTP call of this protocol. It happens before the device has a certificate, so it is not a
WebSocket frame and carries no envelope. The phone sends it to the plugin's `/enroll` route; the plugin checks it and
relays it to the device-CA signer, which owns the enrolment window, the one-time code, the proof check and the
issuance. Status: the relay is built (`hermes-plugin/glasses/enroll.py`) and mounted by the WebSocket server's app for every method
(`hermes-plugin/glasses/server.py`, T1.07c; a peer the server refuses gets the unknown-path `404` for every method, and
`/enroll` never upgrades to a WebSocket); it is served on the edge's unix socket only (T1.184b); the phone's request and answer rules are built (pure, `android/protocol/.../enroll/`, T1.23a, T1.23c); the Keystore key and its proof-of-possession signature are built (`android/hermeslink/.../identity/`, T1.22b); the phone's POST is built (`android/hermeslink/.../enroll/`, T1.23b: pinned to the payload pins, TLS 1.3 only like the link (an edge that offers only TLS 1.2 fails the enrolment handshake), one shot, a 360 s wait); storing the answer is built in part (T1.23f: certificate key check, token, trust record, identity install last; T1.23g: the link canary, the old token wiped and the revocation flags cleared before the token; T1.23h: the in-flight marker and the start-up check of a killed attempt; T1.23i: a client or result-handling call that throws gives the failed state with its type name logged, never its message; T1.389: result kinds by phase, a failure before the request left keeps the code, a running attempt can be cancelled); the enrolment screen is built (`android/app/.../enroll/`, T1.23d).

| part | rule |
|---|---|
| request | `POST /enroll`; the phone sends no other method (the relay answers any other one with `405`, once the server has admitted the peer) |
| `Content-Type` | `application/json` |
| body cap | at most `4096` bytes; more is answered `413` |
| body | one strict JSON object: UTF-8, no repeated key, no `NaN`/`Infinity`, exactly the keys below, every value a string, no other key (a name, lanes or device info are refused) |

| key | value |
|---|---|
| `spki` | the SPKI DER of the device's public key (1..256 bytes) as canonical padded base64: standard alphabet, `=` padding, no line breaks |
| `code` | the 22-character base64url code from the enrolment payload, as received |
| `signature` | the DER ECDSA P-256 / SHA-256 signature (1..80 bytes), canonical padded base64, proving possession of the key over `b"wayfinch-enroll-v1\x00"` ‖ `code` (ASCII) ‖ the SPKI DER |

The relay forwards `signature` to the signer as `sig` (the signer's field name; the phone never sends `sig`). A value
in any other encoding is refused with `400`.

| status | meaning |
|---|---|
| `200` | JSON `{"cert", "token", "deviceId"}` with `Cache-Control: no-store`. The answer can take up to 340 s: the signer holds the call until the operator confirms |
| `400` | one generic answer for any bad request: wrong content type, a body or field that is not as above, a bad proof, a key that is already enrolled |
| `404` | refused (for example no enrolment window is open): the same bytes as an unknown path |
| `413` | body over the cap |
| `429` | rate limited (6 a minute in total) or two enrolments already running |
| `503` | the signer is unavailable, or any other failure |

Bodies of non-`200` answers are fixed texts. The phone acts only on the status code, on `429` and `503` also on a
`Retry-After` of delta-seconds (Try again waits that long, at most 10 min; any other form waits zero; T1.389), and,
on `200`, on the three keys. A marked `403` (the link's revocation signal) on `/enroll` is an ordinary failure: it
never starts the revocation (SEC-SPEC-09).

When the plugin shuts down it stops taking new connections and gives an open `/enroll` request at least 60 s (at most
120 s) to finish; a request still open after that is closed without an answer (retry later). A request that had not
reached the signer yet makes no signer call then; one that had may still complete at the signer, and its answer is
lost.

## HTTP `/files/`

Level 4 (see "Attachments"). The bytes of an attachment travel over HTTP beside the WebSocket, on the same edge
location pattern and the same plugin socket, never as frames: one request per file, the body is the raw file, no
encoding. Both requests authenticate exactly as the `/ws` upgrade (the edge's verified client certificate in
`X-Client-Cert` and `Authorization: Bearer <token>`; the same check, the same order and the same `401` / `403` / `503`
bodies as the table under "WebSocket close codes"). Status: the plugin routes and store are built (row ATT-4); the
phone's upload client is built in `:hermeslink` (`link/files/FileUpload.kt`: the link's own mTLS client and token,
one file after the other, a `503` sent again after the larger of `Retry-After` and 2 s, a setting) and the phone says
level 4 in `hello`; built, not yet tested on the device (JVM tests written, not run); the phone's file cards, Retry
and download are planned (row ATT-5); the edge location: the host admin, `deploy/examples/attachments/` (root's lines,
checked with `nginx -t`, applied with the plugin install). This
section and the answer schema are the contract both rows build to.

**Upload: `POST /files/`.**

| part | rule |
|---|---|
| body | the raw file bytes; `Content-Length` when the phone knows the size, else chunked transfer |
| `X-File-Name` | the original file name, UTF-8, percent-encoded, 1–255 bytes once decoded; display only (the server stores the file as its `fileId` and keeps the name, sanitised, as metadata) |
| `Content-Type` | the phone's MIME for the file; display only, never trusted (the server sets `kind` from the bytes) |
| `X-Upload-Id` | a ULID the phone makes per pick: a repeat after a success returns the same answer and stores nothing new |

| status | meaning |
|---|---|
| `201` | stored; JSON body per `files-upload-answer.schema.json`: `{fileId, size, sha256, kind, mime, expiresAt}` (`fileId` ULID, `size` bytes, `sha256` 64 lower-case hex digits of the stored bytes, `kind` `image`\|`video`\|`audio`\|`document`, `mime` the MIME passed to the agent, `expiresAt` when the server deletes it); fixtures `http-fixtures/valid/`, `http-fixtures/invalid/` |
| `400` | a header is missing or malformed (a name with nothing printable left once sanitised, a bad `X-Upload-Id`), or the body ended early (a `Content-Length` body stopped short, a chunked body with no last chunk, a reset; the edge cuts a chunked body past its cap this way): a failed upload, nothing is kept |
| `401` / `403` / `503` | as the `/ws` upgrade (same check) |
| `404` | attachments are off on the server (`attachments.enabled` false) |
| `413` | `Content-Length`, or the bytes read, pass `attachments.max_upload_bytes` (the value of `welcome.limits.maxUpload`); nothing is kept. The edge answers its own `413` (example edge: JSON `{"error":"too_large"}`) for a body over its `client_max_body_size` |
| `507` | the store's filesystem would fall below `attachments.min_free_bytes` of free space; nothing is kept |

**Download: `GET /files/<fileId>`** (`fileId` from a `msg.out.file`; the phone builds the URL from its configured
server, never from a frame).

| status | meaning |
|---|---|
| `200` | the exact bytes, streamed; `Content-Type: application/octet-stream`, `Content-Disposition: attachment`, `X-Content-Type-Options: nosniff`, `Content-Length` |
| `401` / `403` / `503` | as the `/ws` upgrade (same check) |
| `404` | an unknown id, or a file not sent to a lane of this device (never `403`, so the ids of other lanes are not confirmed); also when attachments are off |
| `410` | the file has expired (after `expiresAt`) |

The plugin never decodes, renders, unzips, runs or previews a file; `mime` is a label, never a branch in its code. A
revoked device's transfer stops at the revoke, as `/ws` closes.

Behind the example edge (`deploy/examples/attachments/nginx-files-location.conf.example`) the phone also meets the
edge's own answers before the plugin: `444` (connection closed, no answer) for no, a revoked, an unknown or an expired
client certificate and for any method but `GET` and `POST` (`HEAD` too; the plugin's `405` is only seen by a direct
caller); a refusal of the edge's rate zone (30 requests a minute per client certificate, burst 10); `413` above its
body cap (500 MiB, the plugin default `attachments.max_upload_bytes`).

## Tests

`make test-protocol` (fragment `mk/protocol.mk`), or directly:
`.local/venv-dev/bin/python -m pytest protocol/tests -q`.
