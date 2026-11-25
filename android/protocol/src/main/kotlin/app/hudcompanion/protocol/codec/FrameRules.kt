// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.Body
import app.hudcompanion.protocol.generated.SkillCallBody
import app.hudcompanion.protocol.generated.SkillManifestBody
import app.hudcompanion.protocol.generated.SkillResultBody
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Year

private const val MAX_FIELD_DEPTH = 32
private const val YEAR_DIGITS = 4
private const val FEB_29 = "-02-29"
private val depthRows = listOf("skill.call:args", "skill.result:output", "skill.manifest:skills[]").map { it to Unit }
private val calendarRows =
    listOf(
        "*:ts",
        "welcome:serverTime",
        "approval.request:expiresAt",
        "approval.request:requestedAt",
        "voice.token:grant.expiresAt",
        "weather.current:fetched_at",
        "msg.out:file.expiresAt",
    ).map { it to Unit }

/** The first rule [frame] breaks after it decoded, in the server codec's order, or null. */
internal fun refuseByRules(frame: ReadFrame): CodecResult.Refused? =
    shapeRule(frame) ?: seqRule(frame) ?: depthRule(frame) ?: bytesRule(frame) ?: calendarRule(frame)

private fun depthRule(frame: ReadFrame): CodecResult.Refused? =
    depthRows
        .firstOrNull { (field, _) -> valuesAt(frame, field).any { nestsDeeperThan(it, MAX_FIELD_DEPTH) } }
        ?.let { refused(RefusalCode.FRAME_TOO_DEEP, pathOf(it.first)) }

/**
 * The path of the open field of a frame the caller built that nests deeper than the depth rule allows, or null: the
 * encoder recurses once per level, so [encodeOutgoing] looks before it encodes.
 */
internal fun deepOpenField(body: Body): String? {
    val (path, open) =
        when (body) {
            is SkillCallBody -> "body.args" to listOf<JsonElement>(body.args)
            is SkillResultBody -> "body.output" to listOfNotNull<JsonElement>(body.output)
            is SkillManifestBody -> "body.skills[]" to body.skills
            else -> return null
        }
    return path.takeIf { open.any { nestsDeeperThan(it, MAX_FIELD_DEPTH) } }
}

/** True when [value] nests objects or arrays more than [limit] levels (itself = 1). */
private fun nestsDeeperThan(
    value: JsonElement,
    limit: Int,
): Boolean {
    val pending = ArrayDeque(listOf(value to 1))
    while (pending.isNotEmpty()) {
        val (item, level) = pending.removeLast()
        if ((item is JsonObject || item is JsonArray) && level > limit) return true
        pending.addAll(childrenOf(item).map { it to level + 1 })
    }
    return false
}

private fun bytesRule(frame: ReadFrame): CodecResult.Refused? {
    val withLongRef = frame.type == "msg.out" && valuesAt(frame, "msg.out:longRef").isNotEmpty()
    val rows = byteLimits.toList() + if (withLongRef) listOf("msg.out:text" to LONG_REF_TEXT_BYTES) else emptyList()
    return firstBad(frame, rows) { limit, text -> text.encodeToByteArray().size > limit }
        ?.let { refused(RefusalCode.FIELD_TOO_LONG, it) }
}

private fun calendarRule(frame: ReadFrame): CodecResult.Refused? =
    firstBad(frame, calendarRows) { _, stamp -> isFeb29OfCommonYear(stamp) }
        ?.let { refused(RefusalCode.INVALID_FRAME, it) }

private fun isFeb29OfCommonYear(stamp: String): Boolean {
    val common = stamp.take(YEAR_DIGITS).toLongOrNull()?.let { !Year.isLeap(it) } == true
    return common && stamp.drop(YEAR_DIGITS).startsWith(FEB_29)
}
