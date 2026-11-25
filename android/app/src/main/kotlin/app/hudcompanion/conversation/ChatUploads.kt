// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.link.files.OutgoingFile
import app.hudcompanion.hermeslink.link.files.UploadFailure
import app.hudcompanion.hermeslink.link.files.UploadProgress

/**
 * What the conversation uses of the link's `/files/` uploader: exactly `FileUploader.uploadAll` (one file after the
 * other, the stored ones skipped, the first failure's reason or null). Blocking: the controller calls it off the
 * main thread. A port so that the tests drive the send without a TLS server.
 */
internal fun interface FileUpload {
    fun uploadAll(
        files: List<OutgoingFile>,
        progress: UploadProgress,
    ): UploadFailure?
}

/** His message's upload now: the file at [index] of its list has sent [done] bytes (the ones before it are in). */
internal data class UploadShare(
    val index: Int,
    val done: Long,
)

/** His message's files between Send and its `msg.in`: the [text], the [lane] and the [files] with their upload ids. */
internal class OutgoingMessage(
    val text: String,
    val lane: String?,
    val files: List<OutgoingFile>,
)

/** The reason word of an upload [failure] (attachments UX section 2 step 10), as the chat stores it. */
internal fun notSentOf(failure: UploadFailure): NotSentReason =
    when (failure) {
        UploadFailure.NO_CONNECTION -> NotSentReason.NO_CONNECTION
        UploadFailure.TOO_LARGE -> NotSentReason.FILE_TOO_LARGE
        UploadFailure.SERVER_FULL -> NotSentReason.SERVER_FULL
        UploadFailure.UPLOAD_FAILED -> NotSentReason.UPLOAD_FAILED
        UploadFailure.FILE_GONE -> NotSentReason.FILE_GONE
    }

/** Percent steps of a file of known size; a file of unknown size moves the card every [UNKNOWN_STEP_BYTES]. */
private const val PERCENT = 100L
private const val UNKNOWN_STEP_BYTES = 256L * 1024L
private const val INDEX_SHIFT = 32

/**
 * The progress of [files] as [UploadShare]s to [moved], at most once per percent of a file (or per 256 KiB of a file
 * of unknown size): the list redraws on each, so not on every slice of bytes.
 */
internal fun sharedProgress(
    files: List<OutgoingFile>,
    moved: (UploadShare) -> Unit,
): UploadProgress {
    var last = -1L
    return UploadProgress { index, done ->
        val size = files.getOrNull(index)?.source?.size
        val step = if (size != null && size > 0) done * PERCENT / size else done / UNKNOWN_STEP_BYTES
        val mark = (index.toLong() shl INDEX_SHIFT) or step
        if (mark != last) {
            last = mark
            moved(UploadShare(index, done))
        }
    }
}
