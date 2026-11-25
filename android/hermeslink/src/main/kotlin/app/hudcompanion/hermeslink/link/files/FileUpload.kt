// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.files

import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.session.OutgoingFrames
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.time.Duration

/** The fixed upload path on the enrolled server (`protocol/README.md`, "HTTP `/files/`"). */
public const val FILES_PATH: String = "/files/"

/** Why an upload ended without a `201`: one value per reason word of the attachments UX (section 2, step 10). */
public enum class UploadFailure {
    /** The network failed before an answer (no route, reset, timeout). */
    NO_CONNECTION,

    /** `413`: the file passes the server's `attachments.max_upload_bytes` (or the edge's body cap). */
    TOO_LARGE,

    /** `507`: the server would fall below its free-space floor. */
    SERVER_FULL,

    /** Any other answer: `400`, `401`, `403`, `404`, `5xx`, or a `201` without a readable `fileId`. */
    UPLOAD_FAILED,

    /** The picked file cannot be opened or read any more (the picker's grant is gone, the file was removed). */
    FILE_GONE,
}

/**
 * One file to upload: the [name] and [mime] the picker gave (display only on the server), its [size] when known
 * (`Content-Length`; null = chunked), and [open], which gives a fresh stream of its bytes for each attempt and throws
 * when the file cannot be read. The link module never sees a URI: the app passes its `ContentResolver` read here.
 */
public class UploadSource(
    public val name: String,
    public val mime: String?,
    public val size: Long?,
    public val open: () -> InputStream,
)

/** The end of one upload: [Stored] with the server's `fileId`, or [Failed] with its reason. */
public sealed interface UploadResult {
    public data class Stored(
        public val fileId: String,
    ) : UploadResult

    public data class Failed(
        public val failure: UploadFailure,
    ) : UploadResult
}

/**
 * Settings of the upload (R16). [busyWait] is the least wait after a `503` (the edge's per-certificate rate of 30
 * requests a minute gives one request every 2 s once its burst of 10 is spent; a `Retry-After` that asks for longer
 * wins). [busyRetries] caps the `503` repeats of one file; null (the default) = no cap of ours (R10).
 */
public class UploadSettings(
    public val busyWait: Duration = Duration.ofSeconds(DEFAULT_BUSY_WAIT_S),
    public val busyRetries: Int? = null,
) {
    private companion object {
        private const val DEFAULT_BUSY_WAIT_S = 2L
    }
}

/** Progress of [FileUploader.uploadAll]: the file at [index] of the list has sent [done] bytes so far. */
public fun interface UploadProgress {
    public fun moved(
        index: Int,
        done: Long,
    )
}

/**
 * A file between the pick and the `msg.in`: its [source], the [uploadId] made once per pick (the same id on every
 * Retry, so a repeat after a success stores nothing new), and the server's [fileId] once its upload answered `201`.
 */
public class OutgoingFile(
    public val source: UploadSource,
    public val uploadId: String = UPLOAD_IDS.newId(),
) {
    public var fileId: String? = null
        private set

    /** Its upload answered `201` with [id] (the uploader's call; public for the app's own test fakes). */
    public fun stored(id: String) {
        fileId = id
    }

    private companion object {
        /** The link's one ULID maker (the frames' ids), reused for the upload ids. */
        private val UPLOAD_IDS = OutgoingFrames()
    }
}

/**
 * Uploads over the link's own mTLS client: [client] and [link] are the client and the `/ws` request of a
 * [LinkPlan.Connect] (device certificate, pins, TLS 1.3, no redirects, the one `Authorization` header). Only the path
 * changes: `/files/` on the same origin, so no host from a frame is ever used. Blocking: call it off the main thread.
 */
public class FileUploader internal constructor(
    private val client: OkHttpClient,
    private val link: Request,
    private val settings: UploadSettings,
    private val sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
) {
    private val target = requireNotNull(link.url.resolve(FILES_PATH)) { "the link URL has no /files/ sibling" }

    /**
     * Uploads [source] as one `POST /files/` with [uploadId], [progress] getting the bytes sent so far. A `503`
     * waits ([UploadSettings.busyWait], or `Retry-After` when longer) and sends again, the stream opened afresh.
     */
    public fun upload(
        source: UploadSource,
        uploadId: String,
        progress: (Long) -> Unit,
    ): UploadResult {
        var busy = 0
        var step = once(source, uploadId, progress)
        while (step is Step.Busy && settings.busyRetries.let { it == null || busy < it }) {
            busy++
            sleep(maxOf(settings.busyWait, step.retryAfter))
            step = once(source, uploadId, progress)
        }
        return when (step) {
            is Step.Done -> step.result
            is Step.Busy -> UploadResult.Failed(UploadFailure.UPLOAD_FAILED)
        }
    }

    /**
     * Uploads [files] one after the other (never two at once: the edge's rate is per certificate), skipping those
     * already stored, so a Retry sends only what is missing. Null when every file has its `fileId`, else the reason
     * of the first that failed; the files after it are not tried.
     */
    public fun uploadAll(
        files: List<OutgoingFile>,
        progress: UploadProgress,
    ): UploadFailure? {
        for ((index, file) in files.withIndex().filter { it.value.fileId == null }) {
            when (val result = upload(file.source, file.uploadId) { progress.moved(index, it) }) {
                is UploadResult.Stored -> file.stored(result.fileId)
                is UploadResult.Failed -> return result.failure
            }
        }
        return null
    }

    private fun once(
        source: UploadSource,
        uploadId: String,
        progress: (Long) -> Unit,
    ): Step {
        val request =
            Request
                .Builder()
                .url(target)
                .header(AUTHORIZATION, link.header(AUTHORIZATION).orEmpty())
                .header(NAME_HEADER, percentEncoded(source.name))
                .header(UPLOAD_HEADER, uploadId)
                .post(SourceBody(source, progress))
                .build()
        return try {
            client.newCall(request).execute().use { response ->
                answer(response.code, response.header(RETRY_AFTER)) { response.body?.string() }
            }
        } catch (ignoredGone: SourceUnreadable) {
            Step.Done(UploadResult.Failed(UploadFailure.FILE_GONE)) // the reason word is all the card shows
        } catch (ignoredNetwork: IOException) {
            Step.Done(UploadResult.Failed(UploadFailure.NO_CONNECTION)) // as above: no exception text in a log
        }
    }

    private sealed interface Step {
        /** How long a `503` asks to wait (`Retry-After`); zero for every other answer. */
        val retryAfter: Duration

        class Done(
            val result: UploadResult,
        ) : Step {
            override val retryAfter: Duration get() = Duration.ZERO
        }

        class Busy(
            override val retryAfter: Duration,
        ) : Step
    }

    private companion object {
        private const val AUTHORIZATION = "Authorization"
        private const val NAME_HEADER = "X-File-Name"
        private const val UPLOAD_HEADER = "X-Upload-Id"
        private const val RETRY_AFTER = "Retry-After"
        private const val CREATED = 201
        private const val BUSY = 503
        private const val TOO_LARGE = 413
        private const val FULL = 507
        private val FILE_ID = Regex("\"fileId\"\\s*:\\s*\"([0-9A-HJKMNP-TV-Z]{26})\"")

        private fun answer(
            code: Int,
            retryAfter: String?,
            text: () -> String?,
        ): Step =
            when (code) {
                CREATED -> stored(text())
                BUSY -> Step.Busy(retryAfter?.trim()?.toLongOrNull()?.let(Duration::ofSeconds) ?: Duration.ZERO)
                TOO_LARGE -> failed(UploadFailure.TOO_LARGE)
                FULL -> failed(UploadFailure.SERVER_FULL)
                else -> failed(UploadFailure.UPLOAD_FAILED)
            }

        private fun stored(text: String?): Step =
            text
                ?.let { FILE_ID.find(it)?.groupValues?.get(1) }
                ?.let { Step.Done(UploadResult.Stored(it)) }
                ?: failed(UploadFailure.UPLOAD_FAILED)

        private fun failed(failure: UploadFailure): Step = Step.Done(UploadResult.Failed(failure))
    }
}

/**
 * The uploader of the link [source] plans now, or null when the stores give no connectable plan (no trust, no token,
 * no identity, an expired certificate, a wiped device after a revocation). It reads the sealed stores: off the main
 * thread.
 */
public fun filesUploader(
    source: LinkSource,
    settings: UploadSettings = UploadSettings(),
): FileUploader? {
    val plan = runCatching { source.planner.plan(source.inputs()) }.getOrNull() as? LinkPlan.Connect
    return plan?.let { FileUploader(it.client, it.request, settings) }
}

/** `X-File-Name`: the UTF-8 bytes, every byte outside the URI unreserved set as `%XX` (the server unquotes it). */
internal fun percentEncoded(name: String): String =
    buildString {
        for (byte in name.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and BYTE_MASK
            if (c.toChar() in UNRESERVED) {
                append(c.toChar())
            } else {
                append('%').append(HEX[c shr NIBBLE]).append(HEX[c and LOW])
            }
        }
    }

private const val BYTE_MASK = 0xFF
private const val NIBBLE = 4
private const val LOW = 0x0F
private const val HEX = "0123456789ABCDEF"
private val UNRESERVED = ('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf('-', '.', '_', '~')

/** A read of the picked file failed: the source's fault, not the network's ([UploadFailure.FILE_GONE]). */
private class SourceUnreadable(
    cause: Throwable,
) : IOException(cause) {
    private companion object {
        private const val serialVersionUID: Long = 1
    }
}

/** The file's bytes streamed slice by slice, never all in memory; one shot (OkHttp must not resend a used stream). */
private class SourceBody(
    private val source: UploadSource,
    private val progress: (Long) -> Unit,
) : RequestBody() {
    override fun contentType(): MediaType = source.mime?.toMediaTypeOrNull() ?: OCTET_STREAM

    override fun contentLength(): Long = source.size ?: UNKNOWN_LENGTH

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        val input = runCatching(source.open).getOrElse { throw SourceUnreadable(it) }
        val body: BufferedSink = sink // the request body, named apart from the log ring's sink (the log pin)
        input.use {
            val slice = ByteArray(SLICE_BYTES)
            var done = 0L
            var read = readSlice(it, slice)
            while (read >= 0) {
                body.write(slice, 0, read)
                done += read
                progress(done)
                read = readSlice(it, slice)
            }
        }
    }

    private fun readSlice(
        input: InputStream,
        slice: ByteArray,
    ): Int =
        try {
            input.read(slice)
        } catch (unreadable: IOException) {
            throw SourceUnreadable(unreadable)
        }

    private companion object {
        /** The read slice: an I/O buffer size, not a limit on the file. */
        private const val SLICE_BYTES = 64 * 1024
        private const val UNKNOWN_LENGTH = -1L
        private val OCTET_STREAM: MediaType = "application/octet-stream".toMediaType()
    }
}
