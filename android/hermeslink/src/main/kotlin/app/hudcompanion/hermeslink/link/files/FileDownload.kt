// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.files

import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** The received files' directory name under the app-private cache (attachments UX section 2, steps 14 and 18a). */
public const val RECEIVED_DIR: String = "received"

/** Why a download ended without the file: one value per card state of the attachments UX (steps 16, 17). */
public enum class DownloadFailure {
    /** The network failed before or during the body (no route, reset, timeout): the part file is deleted. */
    NO_CONNECTION,

    /** `410`: the file has expired on the server. */
    EXPIRED,

    /** Any other answer (`404` for another lane's or an unknown id, `401`, `5xx`), or the file could not be stored. */
    DOWNLOAD_FAILED,

    /** The `fileId` is not a ULID: refused before any request (no path or host is ever built from a frame). */
    BAD_ID,
}

/** The end of one download: [Saved] with the complete file, or [Failed] with its reason. */
public sealed interface DownloadResult {
    public data class Saved(
        public val file: File,
    ) : DownloadResult

    public data class Failed(
        public val failure: DownloadFailure,
    ) : DownloadResult
}

/**
 * The received files in [dir] (app-private): each complete file is named by its `fileId` only, a download in progress
 * by `<fileId>.part`; the server-written name is display text and never part of a path.
 */
public class ReceivedFiles(
    public val dir: File,
) {
    /** The complete file of [fileId], or null when it is not on the phone (or the id is not a ULID). */
    public fun fileOf(fileId: String): File? = target(fileId)?.takeIf { it.isFile }

    /** The part file a download of [fileId] streams into, or null for an id that is not a ULID. */
    public fun partOf(fileId: String): File? = target(fileId)?.let { File(dir, it.name + PART) }

    /**
     * Deletes every entry directly in [dir] (complete and part files; a link is unlinked, never followed) and the
     * directory itself; true when nothing is left. The revocation's wipe and nothing else.
     */
    public fun wipe(): Boolean {
        dir.listFiles()?.forEach { Files.deleteIfExists(it.toPath()) }
        Files.deleteIfExists(dir.toPath())
        return !Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    private fun target(fileId: String): File? = File(dir, fileId).takeIf { ULID.matches(fileId) }

    private companion object {
        private const val PART = ".part"
        private val ULID = Regex("[0-9A-HJKMNP-TV-Z]{26}")
    }
}

/**
 * Downloads over the link's own mTLS client, as [FileUploader] uploads: [client] and [link] are the client and the
 * `/ws` request of a [LinkPlan.Connect]; only the path changes, `/files/<fileId>` on the same origin, so no URL or host
 * from a frame is ever used. The body streams into the part file, which is renamed to the file at the end; a failure
 * deletes it. Blocking: call it off the main thread.
 */
public class FileDownloader internal constructor(
    private val client: OkHttpClient,
    private val link: Request,
    private val received: ReceivedFiles,
) {
    /** Downloads [fileId] into [ReceivedFiles], [progress] getting the bytes stored so far. */
    public fun download(
        fileId: String,
        progress: (Long) -> Unit,
    ): DownloadResult {
        val part = received.partOf(fileId)
        val url = part?.let { link.url.resolve(FILES_PATH + fileId) }
        if (part == null || url == null) return DownloadResult.Failed(DownloadFailure.BAD_ID)
        val file = File(received.dir, fileId) // the id passed the ULID check of partOf
        val request =
            Request
                .Builder()
                .url(url)
                .header(AUTHORIZATION, link.header(AUTHORIZATION).orEmpty())
                .get()
                .build()
        val result =
            try {
                client.newCall(request).execute().use { stored(it, part, file, progress) }
            } catch (ignoredNetwork: IOException) {
                DownloadResult.Failed(DownloadFailure.NO_CONNECTION) // the reason word is all the card shows
            }
        Files.deleteIfExists(part.toPath()) // after a rename nothing is left; after a failure the partial bytes go
        return result
    }

    private fun stored(
        response: Response,
        part: File,
        file: File,
        progress: (Long) -> Unit,
    ): DownloadResult {
        val body = response.body
        val ready = response.code == OK && body != null && (received.dir.isDirectory || received.dir.mkdirs())
        if (!ready || body == null) {
            return DownloadResult.Failed(if (response.code == GONE) DownloadFailure.EXPIRED else DOWNLOAD_FAILED)
        }
        body.byteStream().use { input -> part.outputStream().use { copy(input, it, progress) } }
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return DownloadResult.Saved(file)
    }

    private fun copy(
        input: InputStream,
        output: OutputStream,
        progress: (Long) -> Unit,
    ) {
        val slice = ByteArray(SLICE_BYTES)
        var done = 0L
        var read = input.read(slice)
        while (read >= 0) {
            output.write(slice, 0, read)
            done += read
            progress(done)
            read = input.read(slice)
        }
    }

    private companion object {
        private const val AUTHORIZATION = "Authorization"
        private const val OK = 200
        private const val GONE = 410
        private val DOWNLOAD_FAILED = DownloadFailure.DOWNLOAD_FAILED

        /** The read slice: an I/O buffer size, not a limit on the file. */
        private const val SLICE_BYTES = 64 * 1024
    }
}

/**
 * The downloader of the link [source] plans now into [received], or null when the stores give no connectable plan
 * (as [filesUploader]: no trust, no token, an expired certificate, a wiped device). Off the main thread.
 */
public fun filesDownloader(
    source: LinkSource,
    received: ReceivedFiles,
): FileDownloader? {
    val plan = runCatching { source.planner.plan(source.inputs()) }.getOrNull() as? LinkPlan.Connect
    return plan?.let { FileDownloader(it.client, it.request, received) }
}
