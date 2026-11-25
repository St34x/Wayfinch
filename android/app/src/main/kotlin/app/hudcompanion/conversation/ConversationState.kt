// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkStatus

/**
 * One line of the conversation: a sent question ([asked]) or a `msg.out` answer. Agent text is untrusted: it is plain
 * text for every view, never parsed, never logged; this list is never stored (the per-agent chat is [ChatLog]'s).
 */
internal data class ConversationEntry(
    val text: String,
    val asked: Boolean,
)

/**
 * What a conversation screen shows of the link: [held] is the last sent text, kept in the field until an answer
 * arrives (a resend is one tap); [sentId] is the "Sent" mark and the id a lane refusal names; [entries] are every
 * question and answer of this process, oldest first, with no count limit (memory only, cleared on `Revoked`).
 * Every change is a pure function of the state, so the owner can apply it atomically.
 */
internal data class ConversationState(
    val link: LinkStatus = LinkStatus(),
    val held: String? = null,
    val sentId: String? = null,
    val entries: List<ConversationEntry> = emptyList(),
    val refusal: String? = null,
    val revoked: Boolean = false,
    val uploads: Map<String, UploadShare> = emptyMap(),
) {
    /** His message [id]'s upload moved to [share] (the card's caption and bar). */
    fun moving(
        id: String,
        share: UploadShare,
    ): ConversationState = copy(uploads = uploads + (id to share))

    /** His message [id]'s upload ended (stored or failed): its bars go. */
    fun uploaded(id: String): ConversationState = copy(uploads = uploads - id)

    /** Whether a text could leave now: the owner has a link, nothing was revoked, the link is up and not in error. */
    fun linkOpen(available: Boolean): Boolean = available && !revoked && link.connected && !link.isError

    /**
     * Whether [text] may leave now: [linkOpen], and a question that is not only white space. No length limit (T1.454):
     * the link sends a long text as `msg.in` parts.
     */
    fun canSend(
        text: String,
        available: Boolean,
    ): Boolean = linkOpen(available) && text.isNotBlank()

    /** The question [text] left as `msg.in` [id]. */
    fun asked(
        text: String,
        id: String,
    ): ConversationState = copy(held = text, sentId = id, refusal = null, entries = entriesWith(text, true))

    /** A `msg.out` answer: the field is free again. */
    fun answered(text: String): ConversationState =
        copy(entries = entriesWith(text, false), held = null, refusal = null)

    /** A lane refusal shows only for the id of the last sent text. */
    fun refused(refusal: LaneRefusal): ConversationState =
        when (refusal.id) {
            sentId -> copy(refusal = refusal.code)
            else -> this
        }

    /** The `Revoked` signal: everything of the conversation is gone and nothing is listed again. */
    fun revokedNow(): ConversationState =
        copy(revoked = true, held = null, sentId = null, entries = emptyList(), refusal = null, uploads = emptyMap())

    private fun entriesWith(
        text: String,
        asked: Boolean,
    ): List<ConversationEntry> = entries + ConversationEntry(text, asked)
}
