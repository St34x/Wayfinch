// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

private const val ANY_TYPE = "application/octet-stream"

/** The system 'save as' (UX step 13a): `ACTION_CREATE_DOCUMENT`, openable, the file's MIME, [name] suggested. */
internal fun saveIntent(
    name: String,
    mime: String?,
): Intent =
    Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(mime?.takeIf { it.contains('/') } ?: ANY_TYPE)
        .putExtra(Intent.EXTRA_TITLE, name)

/**
 * One Save waiting for the dialog's answer: the shown [name] and [mime] of the file, [source] reads its bytes afresh,
 * [failed] runs on the main thread when the write to his chosen place broke.
 */
internal class SaveJob(
    val name: String,
    val mime: String?,
    val source: () -> InputStream,
    val failed: () -> Unit,
)

/**
 * Copies [from] to the place [to] opens (null: the place cannot be opened) and closes both; false when the file cannot
 * be read, the place cannot be opened or the write breaks (full, gone).
 */
internal fun copyBytes(
    from: () -> InputStream,
    to: () -> OutputStream?,
): Boolean =
    runCatching {
        from().use { input ->
            val out = to() ?: error("no place to write")
            out.use { input.copyTo(it) }
        }
    }.isSuccess

/**
 * The Save flow of a file card (attachments UX step 13a): [ask] sends the system 'save as' to the owner ([onSave]) and
 * keeps the one job; [saved] is the dialog's answer: a place = the bytes are written off the main thread to that place
 * and to nothing else, no place (he cancelled) = nothing happens, and a write that fails runs the job's `failed`.
 */
internal class SaveFlow(
    private val context: Context,
) {
    /** Starts the system 'save as' for the owner (the shell's `startActivityForResult`). */
    var onSave: (Intent) -> Unit = {}
    private var waiting: SaveJob? = null
    private val main = Handler(Looper.getMainLooper())

    fun ask(job: SaveJob) {
        waiting = job
        onSave(saveIntent(job.name, job.mime))
    }

    /** The dialog came back with [uri] (null: cancelled); no job waiting = nothing is written. */
    fun saved(uri: Uri?) {
        val job = waiting ?: return
        waiting = null
        if (uri == null) return
        thread(name = "file-save") {
            if (!copyBytes(job.source) { context.contentResolver.openOutputStream(uri) }) main.post { job.failed() }
        }
    }
}
