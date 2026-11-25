<!-- SPDX-License-Identifier: Apache-2.0 -->
# android/protocol

## Purpose
The phone's side of the envelope protocol (`protocol/README.md`): the generated envelope types, the frame codec, the
strict JSON reader, enrolment and the revocation marker. Pure `kotlin("jvm")` module, no Android or network dependency.

## Public API
- `codec/`: `decodeIncoming(text): CodecResult<Envelope>` for server-to-device frames, `encodeOutgoing(frame):
  CodecResult<String>` for device-to-server frames (text only when the rules below pass; a frame that breaks a rule
  under "Not checked" is still returned). `CodecResult` is `Ok(value)` or `Refused(code, path)`; `RefusalCode.wire` is
  one of `frame_too_large`, `frame_too_deep`, `invalid_text`, `invalid_json`, `invalid_frame`, `invalid_seq`,
  `field_too_long`; `path` names the field, never the text.
- `generated/Envelope.kt`: the types, `decodeEnvelope` (strict reader) and `encodeEnvelope`; generated, never edited.
- `json/StrictJson`, `enroll/` (payload, proof, request, answer), `revoke/RevocationMarker`.

## Invariants
- A frame is read with `decodeIncoming` and written with `encodeOutgoing` only; no other JSON decode of a frame in the
  app. No `Exception` or `StackOverflowError` reaches the caller for any text or caller-built frame: the work is bounded
  (caps before any parse, a pattern's `maxLength` before its regex, the two patterns with a repeated group matched by
  splitting, an open field nested over 32 levels refused before it is encoded). A refusal never contains input text.
- Rules (the server codec's, `hermes-plugin/glasses/envelope.py`): frame cap 65 536 UTF-8 bytes (32 768 for
  `audio.chunk`, `meeting.audio`) before any parse, nesting pre-scan, syntax, `decodeEnvelope`, lone surrogates, the
  schema keywords the decoder leaves out (pattern with `maxLength`, `maxItems`, `maxProperties`, every `const` and
  one-value `enum`, bidi controls, card, `longRef`, `contains: deny` and `msg.in.replyTo` keywords), `seq` by
  direction, depth 32 of the open fields, UTF-8 byte limits, Feb 29.
- Same refusal, other code: an overlong ASCII string is `field_too_long` here, `invalid_frame` on the server; for two
  faults in one frame the order differs (a float beside a bad `seq`: `invalid_frame` here, `invalid_seq` there; an
  oversize string beside a `seq` fault: `invalid_seq` here, `invalid_frame` there); a repeated key is `invalid_frame`
  (the decoder does not say which rule); a raw lone surrogate counts 1 byte. The phone sends no `error` frame for a
  refused server frame, so the code is only logged. `CodecDifferentialTest` pins each difference against Python.
- Data tables: `ByteLimits.kt`, `TypeDirections.kt` (from the generated type sets), `FieldPatterns.kt`, `ShapeLimits.kt`.
  Tests compare them with the schema, the README tables and the fixtures; a new schema field or type without a row
  fails (they walk `properties`, `items` and `$ref`: a keyword added under `allOf`, `if`, `then`, `else`, `oneOf`,
  `anyOf` or `not` is not seen).
- Not checked on the phone (accepted here, refused by the server): `minLength` of strings no pattern bounds from below (`hello.appVersion`, `clarify.response.answer`, ... and an empty `audio.chunk.chunk`; an empty `msg.in.text` is refused by `ShapeRules.kt` unless `attachments` is present, level 4; an empty `msg.in.replyTo.text` and a `replyTo` whose `kind` does not match its `text` / `file`, or that rides on a part with `final` false, are refused there too, level 5), `minItems` (none on its own: an empty `approval.request.choices` fails the `contains: deny` rule and an empty `msg.in.attachments` the `msg.in` rule of `ShapeRules.kt`, which also refuses a repeated `fileId`), `uniqueItems` (`welcome.lanes`, `welcome.agents`, `approval.request.choices`, `meeting.start.langHints`, `voice.token.grant.config.languageHints`), and the keywords that tie `msg.out` `notice`, `meeting.control`, `meeting.state` or `clarify.response` fields together.
