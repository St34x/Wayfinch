// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import app.hudcompanion.protocol.generated.ApprovalRequestBody
import app.hudcompanion.protocol.generated.ApprovalRequestChoicesItem
import app.hudcompanion.protocol.generated.Body
import app.hudcompanion.protocol.generated.CardStateBody
import app.hudcompanion.protocol.generated.CardStateState
import app.hudcompanion.protocol.generated.MsgInBody
import app.hudcompanion.protocol.generated.MsgInReplyToKind
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.VoiceTokenBody
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

private val approvalStates = CardStateState.entries - CardStateState.DETACHED - CardStateState.DISMISSED
private val clarifyStates = CardStateState.entries - CardStateState.EXPIRED
private val patternRows =
    patternFields.flatMap { (name, fields) -> fields.split(' ').map { it to patterns.getValue(name) } }
private val bidiRows = BIDI_FIELDS.split(' ').map { it to Unit }
private val itemRows = itemLimits.toList()
private val propertyRows = propertyLimits.toList()
private val constRows = constValues.toList()
private val numberRows = numberLimits.toList()

private fun JsonElement.isNumberOutside(range: ClosedFloatingPointRange<Double>): Boolean =
    this is JsonPrimitive && !isString && doubleOrNull?.let { it !in range } == true

/**
 * The schema's own keywords of a field, as `INVALID_FRAME` (the server's schema step): the pattern with its
 * `maxLength` first, `maxItems`, `maxProperties`, `const`, the `minimum`/`maximum` of a `number`, the bidi controls and
 * the conditional keywords.
 */
internal fun shapeRule(frame: ReadFrame): CodecResult.Refused? {
    val bad =
        firstBad(frame, patternRows) { pattern, text -> !pattern.accepts(text) }
            ?: tooManyMembers(frame)
            ?: firstValue(frame, constRows) { expected, value -> value != expected }
            ?: firstValue(frame, numberRows) { range, value -> value.isNumberOutside(range) }
            ?: firstBad(frame, bidiRows) { _, text -> bidiControls.containsMatchIn(text) }
            ?: conditionPath(frame.envelope.body)
            ?: textOrAttachmentsPath(frame.envelope.body)
            ?: replyToPath(frame.envelope.body)
    return bad?.let { refused(RefusalCode.INVALID_FRAME, it) }
}

private fun tooManyMembers(frame: ReadFrame): String? =
    firstValue(frame, itemRows) { limit, value -> value is JsonArray && value.size > limit }
        ?: firstValue(frame, propertyRows) { limit, value -> value is JsonObject && value.size > limit }

/**
 * The keywords of the schema that tie fields together: a card id and its states, `truncated` and `fullText`, and
 * exactly one of `grant` and `refused` in a token answer; and `contains: deny` of `approval.request.choices` (the
 * `msg.in` text and attachments rule is [textOrAttachmentsPath]).
 */
private fun conditionPath(body: Body): String? =
    when {
        body is CardStateBody && !body.fitsItsCard() -> "body.state"
        body is MsgOutBody && body.truncatedWithoutText() -> "body.longRef.truncated"
        body is VoiceTokenBody && (body.grant == null) == (body.refused == null) -> "body"
        body is ApprovalRequestBody && ApprovalRequestChoicesItem.DENY !in body.choices -> "body.choices"
        else -> null
    }

/**
 * For a `msg.in`: `body.text` when the text is empty without attachments, `body.attachments` when they are empty or
 * repeated; null for any other body.
 */
private fun textOrAttachmentsPath(body: Body): String? {
    val files = (body as? MsgInBody)?.attachments
    return when {
        body !is MsgInBody -> null
        files == null -> "body.text".takeIf { body.text.isEmpty() }
        files.isEmpty() || files.toSet().size != files.size -> "body.attachments"
        else -> null
    }
}

/**
 * For a `msg.in` with `replyTo` (level 5): `body.replyTo` when it rides on a part with `final` false, when `kind`
 * `text` lacks its (non-empty) `text` or carries a `file`, or when `kind` `file` lacks its `file` or carries a `text`;
 * null for any other body.
 */
private fun replyToPath(body: Body): String? {
    val reply = (body as? MsgInBody)?.replyTo ?: return null
    val fits =
        when (reply.kind) {
            MsgInReplyToKind.TEXT -> !reply.text.isNullOrEmpty() && reply.file == null
            MsgInReplyToKind.FILE -> reply.file != null && reply.text == null
        }
    return "body.replyTo".takeIf { !fits || body.final == false }
}

private fun CardStateBody.fitsItsCard(): Boolean =
    (approvalId == null) != (clarifyId == null) && state in (if (approvalId != null) approvalStates else clarifyStates)

private fun MsgOutBody.truncatedWithoutText(): Boolean =
    longRef?.let { it.truncated != null && it.fullText == null } == true
