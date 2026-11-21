// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Spec B-76: the entry of the export zip that holds the typed log bundle ([buildBundle]). */
internal const val BUNDLE_ENTRY = "bundle.txt"

/** Spec B-76: the entry that holds the glasses event log (`files/glasses-log.jsonl`, spec B-73). */
internal const val GLASSES_LOG_ENTRY = "glasses-log.jsonl"

/**
 * Spec B-76 (debug and prototype builds): the export as one zip on [out], closed at the end: [bundle] as
 * [BUNDLE_ENTRY] and [glassesLog] copied whole as [GLASSES_LOG_ENTRY] (masked when it was written, spec B-75; no size
 * bound, spec B-77). A missing log file gives an empty entry, so the zip always holds both entries.
 */
internal fun writeLogZip(
    out: OutputStream,
    bundle: String,
    glassesLog: File,
) {
    ZipOutputStream(out).use { zip ->
        zip.putNextEntry(ZipEntry(BUNDLE_ENTRY))
        zip.write(bundle.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.putNextEntry(ZipEntry(GLASSES_LOG_ENTRY))
        if (glassesLog.isFile) glassesLog.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
}
