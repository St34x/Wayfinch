// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * The one provider of the release APK (SAT-ATT-19): the agent's received files under
 * `<cacheDir>/received/` (`res/xml/received_files.xml`, one `cache-path`), not exported; another app reads a file
 * only through the per-URI read grant of a Share or Open intent. A subclass, so that it never merges with the debug
 * build's log-export `FileProvider` entry.
 */
internal class ReceivedFileProvider : FileProvider()

/** The authority of [ReceivedFileProvider] after the package name (`${applicationId}.received` in the manifest). */
internal const val RECEIVED_AUTHORITY: String = ".received"

/**
 * The `content://` URI of the received [file] (it must lie in the received dir; anything else throws) that names it
 * [name], the file name of the chat card: the provider answers `OpenableColumns.DISPLAY_NAME` with it, so the app
 * that takes a Share or Open shows the name the agent sent, not the stored file id.
 */
internal fun receivedUri(
    context: Context,
    file: File,
    name: String,
): Uri = FileProvider.getUriForFile(context, context.packageName + RECEIVED_AUTHORITY, file, name)

/** The type an intent carries: the card's MIME as the server sent it, else the generic one. */
private fun typeOf(mime: String?): String = mime?.takeIf { it.contains('/') } ?: "application/octet-stream"

/**
 * `Open in another app` (ATT-AC-29): `ACTION_VIEW` of [uri] with the card's [mime] and the read grant; started as it
 * is, so the platform's own resolver offers every app that takes it and no app shows as `ActivityNotFoundException`
 * (a chooser always resolves, and the app may query no other package).
 */
internal fun grantedView(
    uri: Uri,
    mime: String?,
): Intent =
    Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, typeOf(mime))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

/** `Share` (ATT-AC-29): the system share sheet for `ACTION_SEND` with [uri] as `EXTRA_STREAM` and the read grant. */
internal fun grantedShare(
    uri: Uri,
    mime: String?,
): Intent {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType(typeOf(mime))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri("", uri) // the chooser passes the grant on through the clip
    return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
