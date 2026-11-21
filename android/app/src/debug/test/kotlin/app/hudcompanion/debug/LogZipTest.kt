// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Spec B-76: the export zip holds the log bundle and the whole glasses event log, byte for byte. */
class LogZipTest {
    @TempDir
    lateinit var dir: File

    private fun entries(bytes: ByteArray): Map<String, String> {
        val found = linkedMapOf<String, String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.forEach { found[it.name] = zip.readBytes().toString(Charsets.UTF_8) }
        }
        return found
    }

    @Test
    fun `the zip has the bundle and the glasses log, every line of it`() {
        val log = File(dir, "glasses-log.jsonl")
        val lines = (1..5_000).joinToString("") { "{\"ts\":$it,\"up\":$it,\"ev\":\"glasses\",\"msg\":\"line $it\"}\n" }
        log.writeText(lines)
        val out = ByteArrayOutputStream()
        writeLogZip(out, "bundle=1\n", log)
        val zip = entries(out.toByteArray())
        assertEquals(listOf(BUNDLE_ENTRY, GLASSES_LOG_ENTRY), zip.keys.toList())
        assertEquals("bundle=1\n", zip[BUNDLE_ENTRY])
        assertEquals(lines, zip[GLASSES_LOG_ENTRY], "spec B-77: no size bound, nothing cut")
    }

    @Test
    fun `a missing glasses log is an empty entry, the bundle is still there`() {
        val out = ByteArrayOutputStream()
        writeLogZip(out, "bundle=1\n", File(dir, "absent.jsonl"))
        assertEquals(mapOf(BUNDLE_ENTRY to "bundle=1\n", GLASSES_LOG_ENTRY to ""), entries(out.toByteArray()))
    }
}
