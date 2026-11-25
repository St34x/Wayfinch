// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import kotlinx.serialization.json.JsonPrimitive

/** `type:path` -> max items of the array there: the `maxItems` of the schema (a test compares the two). */
@Suppress("MagicNumber") // the numbers are the data of the table
internal val itemLimits: Map<String, Int> =
    mapOf(
        "welcome:lanes" to 32,
        "welcome:agents" to 32,
        "reply.channel:channels" to 16,
        "msg.in:attachments" to 32,
        "approval.request:choices" to 2,
        "clarify.request:choices" to 4,
        "skill.manifest:skills" to 256,
        "meeting.start:langHints" to 8,
        "meeting.start:prepTerms" to 50,
        "voice.token:grant.config.languageHints" to 8,
    )

/** `type:path` -> max members of the object there: the `maxProperties` of the schema (a test compares the two). */
@Suppress("MagicNumber") // the numbers are the data of the table
internal val propertyLimits: Map<String, Int> =
    mapOf(
        "skill.call:args" to 64,
        "skill.result:output" to 256,
        "skill.manifest:skills[]" to 64,
    )

private const val OPUS = "audio/ogg;codecs=opus"
private const val STT_PROVIDER = "soniox"

/**
 * `type:path` -> the one value the schema's `const` or one-value `enum` allows there (the generated types are
 * `String` and `Boolean?`).
 */
internal val constValues: Map<String, JsonPrimitive> =
    mapOf(
        "audio.start:mime" to JsonPrimitive(OPUS),
        "meeting.audio:mime" to JsonPrimitive(OPUS),
        "meeting.start:mic" to JsonPrimitive("glasses"),
        "clarify.response:dismiss" to JsonPrimitive(true),
        "voice.token:grant.provider" to JsonPrimitive(STT_PROVIDER),
        "msg.in:stt.provider" to JsonPrimitive(STT_PROVIDER),
        "approval.request:source" to JsonPrimitive("hermes"),
    )
