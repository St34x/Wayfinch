// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.ChatFile
import app.hudcompanion.conversation.UploadShare
import java.text.NumberFormat
import java.util.Locale

/**
 * One file he picked in the system picker and has not sent yet (a pending chip): the picker's [uri] (the app reads it
 * through the picker's grant only), its shown [name] (control and bidi characters removed), its [size] in bytes when
 * the provider knows it, and its [mime] as the provider says (shown and sent, never trusted).
 */
internal data class PendingFile(
    val uri: String,
    val name: String,
    val size: Long?,
    val mime: String?,
)

/**
 * The pending files of the composer and its one reason line (attachments UX section 2 steps 3-7): a pick adds a chip
 * unless the same file is already there or its known size passes the server's cap, which sets [tooLarge] instead; any
 * pick, add or remove clears that line. No timer.
 */
internal data class PendingFiles(
    val files: List<PendingFile> = emptyList(),
    val tooLarge: Boolean = false,
) {
    /** After a pick of [file] (null: the picker returned nothing readable) under [cap] (`welcome.limits.maxUpload`). */
    fun picked(
        file: PendingFile?,
        cap: Long?,
    ): PendingFiles =
        when {
            file == null -> copy(tooLarge = false)
            overCap(file.size, cap) -> copy(tooLarge = true)
            files.any { it.uri == file.uri } -> copy(tooLarge = false)
            else -> PendingFiles(files + file, tooLarge = false)
        }

    /** After the x of the chip of [uri]. */
    fun removed(uri: String): PendingFiles = PendingFiles(files.filterNot { it.uri == uri }, tooLarge = false)
}

/** Whether a file of [size] bytes (null: unknown, the server decides) passes [cap] (null or 0: no cap of ours). */
internal fun overCap(
    size: Long?,
    cap: Long?,
): Boolean = size != null && cap != null && cap > 0 && size > cap

/** Control (C0, DEL, C1), line and paragraph separator and bidi characters: never shown in a file name. */
private val NOT_IN_A_NAME =
    Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u2028\\u2029\\u202a-\\u202e\\u2066-\\u2069\\u200e\\u200f]")

/** The name to show for the provider's [raw] display name: without control and bidi characters; null when empty. */
internal fun shownFileName(raw: String?): String? = raw?.replace(NOT_IN_A_NAME, "")?.trim()?.ifEmpty { null }

/** The unit of a size written with 1024 steps: bytes, kB, MB, GB. */
internal enum class SizeUnit { BYTES, KB, MB, GB }

/**
 * [bytes] in 1024 steps for the server's cap (operator 2026-11-22: 524288000 bytes reads `500 MB`, where the platform's
 * decimal `formatShortFileSize` writes `524 MB`): the number in [locale] (no decimal from 100 on, else at most one, a
 * trailing zero dropped) and its unit; the view words the unit from a string resource.
 */
internal fun binarySize(
    bytes: Long,
    locale: Locale,
): Pair<String, SizeUnit> {
    var value = bytes.toDouble()
    var unit = SizeUnit.BYTES
    while (value >= STEP && unit != SizeUnit.GB) {
        value /= STEP
        unit = SizeUnit.entries[unit.ordinal + 1]
    }
    val digits = NumberFormat.getNumberInstance(locale)
    digits.maximumFractionDigits = if (value >= WHOLE_FROM || unit == SizeUnit.BYTES) 0 else 1
    digits.isGroupingUsed = false
    return digits.format(value) to unit
}

private const val STEP = 1024.0
private const val WHOLE_FROM = 100.0

/**
 * His file card (attachments UX step 8 and section 5): the shown [name], its [size] when known and the [type] word,
 * [done], the bytes its running upload has sent (null: no upload of this file runs now, no bar), [source], the uri he
 * picked while this screen still knows it (null: no three dots, the phone can no longer read it) and [note], the line
 * a failed Save or an Open no app took left in the caption's place.
 */
internal data class AssistantFileCard(
    val name: String,
    val size: Long?,
    val type: String?,
    val done: Long? = null,
    val source: String? = null,
    val note: HisNote? = null,
) {
    /** The bar's share in 0..1 while its upload runs and the size is known; null: no bar (waiting, done, unknown). */
    val share: Float?
        get() {
            val sent = done
            val total = size
            return if (sent == null || total == null || total <= 0) null else (sent.toFloat() / total).coerceIn(0f, 1f)
        }
}

/** The cards of his message's [files]; [running] is the upload running now (null: none), its file gets the bar. */
internal fun fileCards(
    files: List<ChatFile>,
    running: UploadShare?,
): List<AssistantFileCard> =
    files.mapIndexed { index, file ->
        val done = running?.takeIf { it.index == index }?.done
        AssistantFileCard(shownFileName(file.name) ?: file.name, file.size, typeWord(file.name), done)
    }

/** The file's ending in capitals (`PDF`, `ZIP`, `JPG`) when it is 1 to 5 letters or digits (UX 5); else null. */
internal fun typeWord(name: String): String? =
    name
        .substringAfterLast('.', "")
        .takeIf { name.contains('.') && it.length in 1..TYPE_MAX && it.all(Char::isLetterOrDigit) }
        ?.uppercase(Locale.ROOT)

private const val TYPE_MAX = 5

/** What a Save or an Open left on his own card (UX steps 13a, 15): the caption shows its line until the next try. */
internal enum class HisNote { SAVE_FAILED, NO_APP }

/** What runs on the agent's file (UX steps 13a, 14-17): nothing, its download, a failed one, no app, a failed save. */
internal enum class AgentFileState { IDLE, DOWNLOADING, FAILED, NO_APP, SAVE_FAILED }

/** The [state] of the agent's file this run of the app, with [done], the bytes its running download has stored. */
internal data class AgentFileRun(
    val state: AgentFileState,
    val done: Long? = null,
)

/** The card's one caption line: `<size> · <type>`, `<done> of <total>`, expired, failed, no app, save failed. */
internal enum class AgentFileLine { META, PROGRESS, EXPIRED, FAILED, NO_APP, SAVE_FAILED }

/**
 * The agent's file card (attachments UX step 12, sheet 2 M5-M11): the [card] his files use (name, size, type word, the
 * running download's bytes), the server's [fileId], [mime] and [kind], whether the server said it [expired], whether
 * it is [onPhone] (in the received cache now) and the [run] on it.
 */
internal data class AgentFileCard(
    val card: AssistantFileCard,
    val fileId: String,
    val mime: String?,
    val kind: String?,
    val expired: Boolean,
    val onPhone: Boolean,
    val run: AgentFileRun? = null,
) {
    val state: AgentFileState get() = run?.state ?: AgentFileState.IDLE

    /** The line under the name: the download's share while it runs, then expired, failed, no app, else the meta. */
    val line: AgentFileLine
        get() =
            when {
                state == AgentFileState.DOWNLOADING -> AgentFileLine.PROGRESS
                expired -> AgentFileLine.EXPIRED
                state == AgentFileState.FAILED -> AgentFileLine.FAILED
                state == AgentFileState.NO_APP -> AgentFileLine.NO_APP
                state == AgentFileState.SAVE_FAILED -> AgentFileLine.SAVE_FAILED
                else -> AgentFileLine.META
            }

    /** The tap and the three dots are dead (38 %): while it downloads, or not on the phone and expired or [offline]. */
    fun dead(offline: Boolean): Boolean = state == AgentFileState.DOWNLOADING || (!onPhone && (expired || offline))
}

/** The agent's card of [file] (null: his own file, it has no server id) with its [run] and whether it is [onPhone]. */
internal fun agentFileCard(
    file: ChatFile,
    run: AgentFileRun?,
    onPhone: Boolean,
): AgentFileCard? {
    val fileId = file.fileId ?: return null
    val done = run?.takeIf { it.state == AgentFileState.DOWNLOADING }?.done
    val card = AssistantFileCard(shownFileName(file.name) ?: file.name, file.size, typeWord(file.name), done)
    return AgentFileCard(card, fileId, file.mime, file.kind, file.expired, onPhone, run)
}
