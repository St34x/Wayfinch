// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.core.revoke.RevocationHook
import app.hudcompanion.hermeslink.link.files.DownloadFailure
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.hermeslink.link.files.ReceivedFiles
import app.hudcompanion.protocol.generated.MsgOutFile
import java.time.Instant

/**
 * What the conversation uses of the link's `/files/<fileId>` downloader: exactly `FileDownloader.download` (into the
 * received dir, the part file deleted on any failure). Blocking: called off the main thread. A port so that the tests
 * drive it without a TLS server.
 */
internal fun interface FileDownload {
    fun download(
        fileId: String,
        progress: (Long) -> Unit,
    ): DownloadResult
}

/** The card value of the agent's `msg.out.file`: the server's fields as written (the name is display text only). */
internal fun chatFileOf(file: MsgOutFile): ChatFile =
    ChatFile(
        name = file.name,
        size = file.size,
        mime = file.mime,
        fileId = file.fileId,
        kind = file.kind.name.lowercase(),
        expiresAt = runCatching { Instant.parse(file.expiresAt).toEpochMilli() }.getOrNull(),
    )

/**
 * The agent's files on the phone for the chat [log]: [fetch] gives the file already in [files] at once, else downloads
 * it through the [link]'s downloader of now (null: no connectable plan, the card's offline state) and marks the card
 * expired on a `410`. Nothing is downloaded before a call (no request when the card shows).
 */
internal class ChatDownloads(
    private val log: ChatLog,
    private val files: ReceivedFiles,
    private val link: () -> FileDownload?,
) {
    /** The file of [fileId] on the phone, downloading it first when it is not; [progress] gets the bytes so far. */
    fun fetch(
        fileId: String,
        progress: (Long) -> Unit,
    ): DownloadResult {
        val kept = files.fileOf(fileId) ?: return downloaded(fileId, progress)
        return DownloadResult.Saved(kept)
    }

    private fun downloaded(
        fileId: String,
        progress: (Long) -> Unit,
    ): DownloadResult {
        val result = link()?.download(fileId, progress) ?: DownloadResult.Failed(DownloadFailure.NO_CONNECTION)
        if (result == DownloadResult.Failed(DownloadFailure.EXPIRED)) log.fileExpired(fileId)
        return result
    }
}

/** A download of the agent's file [fileId] answered `410`: every card holding it marks it expired (it stays). */
internal fun ChatBook.fileExpired(fileId: String): ChatBook =
    copy(
        messages =
            messages.map { m ->
                if (m.files.none { it.fileId == fileId }) {
                    m
                } else {
                    m.copy(files = m.files.map { if (it.fileId == fileId) it.copy(expired = true) else it })
                }
            },
    )

/** The revocation's step-5 hook for the received files: every file and part file goes with the chat. */
internal fun receivedWipe(files: ReceivedFiles): RevocationHook =
    RevocationHook { check(files.wipe()) { "not wiped: received files" } }
