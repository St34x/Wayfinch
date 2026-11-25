// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.conversation.ConversationState
import app.hudcompanion.uitokens.generated.Opacity
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space

/**
 * What a refusal says in words (CODE-DIFF 27): the raw code (`lane_unrouted`) is never shown; the five upload words
 * of the attachments UX (section 2 step 10), never a status code.
 */
internal enum class RefusalWords {
    UNROUTED,
    FORBIDDEN,
    OTHER,
    NO_CONNECTION,
    TOO_LARGE,
    SERVER_FULL,
    UPLOAD_FAILED,
    FILE_GONE,
}

/** The server's refusal [code] in words; a code this app does not know reads as [RefusalWords.OTHER]. */
internal fun refusalWords(code: String): RefusalWords =
    when (code) {
        "lane_unrouted" -> RefusalWords.UNROUTED
        "lane_forbidden" -> RefusalWords.FORBIDDEN
        else -> RefusalWords.OTHER
    }

/** The string that words [why] (the view takes it from here, so the mapping is testable and no code is formatted). */
internal fun refusalWordRes(why: RefusalWords): Int =
    when (why) {
        RefusalWords.UNROUTED -> R.string.app_assistant_refused_unrouted
        RefusalWords.FORBIDDEN -> R.string.app_assistant_refused_forbidden
        RefusalWords.OTHER -> R.string.app_assistant_refused_other
        RefusalWords.NO_CONNECTION -> R.string.app_assistant_refused_offline
        RefusalWords.TOO_LARGE -> R.string.app_assistant_refused_too_large
        RefusalWords.SERVER_FULL -> R.string.app_assistant_refused_server_full
        RefusalWords.UPLOAD_FAILED -> R.string.app_assistant_refused_upload_failed
        RefusalWords.FILE_GONE -> R.string.app_assistant_refused_file_gone
    }

/** The line under the last question (PS-30 2c): it left, or it did not and why. */
internal sealed interface AssistantMarker {
    data object Sent : AssistantMarker

    data class NotSent(
        val why: RefusalWords,
    ) : AssistantMarker
}

/**
 * One entry of the message list: a question bubble (with its marker) or an answer card, with its label line. A
 * question's [Question.id] is the listed message's id (Retry of a message with files names it), its
 * [Question.files] his file cards (attachments UX step 8); an empty text with files draws no bubble.
 */
internal sealed interface AssistantItem {
    data class Question(
        val text: String,
        val marker: AssistantMarker?,
        val label: AssistantLabel? = null,
        val id: String? = null,
        val files: List<AssistantFileCard> = emptyList(),
    ) : AssistantItem

    data class Answer(
        val text: String,
        val label: AssistantLabel? = null,
        val files: List<AgentFileCard> = emptyList(),
    ) : AssistantItem
}

/** What PS-30 draws: the list (oldest first), the empty state, the offline caption above the composer. */
internal data class AssistantUi(
    val items: List<AssistantItem>,
    val empty: Boolean,
    val offline: Boolean,
)

/** Whether Send can leave now for [text]; [available] is the owner's "there is a link" word. */
internal fun sendEnabled(
    state: ConversationState,
    available: Boolean,
    text: String,
): Boolean = state.canSend(text, available)

/** PS-30 for [state]: refused shows in words under the last question; offline = no text could leave. */
internal fun assistantUi(
    state: ConversationState,
    available: Boolean,
): AssistantUi {
    val lastAsked = state.entries.indexOfLast { it.asked }
    val items =
        state.entries.mapIndexed { index, entry ->
            when {
                !entry.asked -> AssistantItem.Answer(entry.text)
                index == lastAsked -> AssistantItem.Question(entry.text, markerOf(state))
                else -> AssistantItem.Question(entry.text, null)
            }
        }
    return AssistantUi(items, state.entries.isEmpty(), offline = !state.linkOpen(available))
}

private fun markerOf(state: ConversationState): AssistantMarker? =
    when {
        state.sentId == null -> null
        state.refusal != null -> AssistantMarker.NotSent(refusalWords(state.refusal))
        else -> AssistantMarker.Sent
    }

/** The space above [item] when [previous] sits above it: 8 between a question and its answer, else 16 (PS-30). */
internal fun gapAboveDp(
    previous: AssistantItem?,
    item: AssistantItem,
): Int =
    when {
        previous == null -> 0
        previous is AssistantItem.Question && item is AssistantItem.Answer -> Space.GROUP_DP
        else -> Space.BETWEEN_GROUPS_DP
    }

/** The sizes of PS-30 in dp, from the token constants. */
internal object AssistantGeometry {
    const val SEND_DP: Int = Size.Phone.TOUCH_MIN_DP
    const val SEND_GLYPH_DP: Int = Size.Phone.ICON_DP
    const val STRIP_DP: Int = Size.Phone.ROW_H2_DP
    const val EMPTY_ICON_DP: Int = Size.Phone.ICON_L_DP
    const val MARKER_ICON_DP: Int = Size.Phone.ICON_S_DP
    const val BUBBLE_RADIUS_DP: Int = Radius.CONTAINER_DP
    const val BUBBLE_SIDE_DP: Int = Space.Phone.SM_DP
    const val BUBBLE_VERTICAL_DP: Int = Space.Phone.S_DP
    const val MARKER_GAP_DP: Int = Space.Phone.XS_DP

    /** 8 dp above each of his file cards (attachments UX section 5: 8 between his cards). */
    const val FILE_GAP_DP: Int = Space.Phone.S_DP // ui-literal-ok: the 8 dp between his cards (UX section 5)

    /** The composer (mockup v2): 16 dp from both edges, 8 above the bottom bar; Send at 38 % while it cannot send. */
    const val MARGIN_DP: Int = Space.Phone.MARGIN_DP
    const val COMPOSER_BOTTOM_DP: Int = Space.GROUP_DP
    const val SEND_DISABLED_PERCENT: Int = Opacity.Phone.DISABLED_PERCENT

    /** A bubble is at most [BUBBLE_PERCENT] % of the content width: 304 at 412 dp, 262 at 360 dp (spec: 264). */
    fun bubbleMaxDp(contentDp: Int): Int = contentDp * BUBBLE_PERCENT / PERCENT

    private const val BUBBLE_PERCENT = 80
    private const val PERCENT = 100
}
