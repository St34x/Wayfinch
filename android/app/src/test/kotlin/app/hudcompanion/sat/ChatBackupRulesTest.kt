// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File

/**
 * The chat store (`files/chat/`, the backup domain `file`) leaves the phone by no cloud backup, device transfer or
 * full backup; `allowBackup` stays false; the debug log export shares `cache/logs/` only. Parsed, never grepped.
 */
class ChatBackupRulesTest {
    private val extraction = appXml("data_extraction_rules.xml")
    private val fullBackup = appXml("backup_rules.xml")

    /** What lets the chat dir out of [sections]: a missing whole-domain exclude of `file`, or any include. */
    private fun chatLeaks(sections: List<Element>): List<String> =
        sections.flatMap { section ->
            val whole = section.children("exclude").filter { it.getAttribute("path") == "." }
            val excluded = whole.any { it.getAttribute("domain") == "file" }
            val includes = section.children("include").map { "${section.tagName} includes ${it.getAttribute("path")}" }
            includes + listOfNotNull("${section.tagName} keeps the file domain".takeUnless { excluded })
        }

    private fun leaks(
        extractionXml: String,
        fullXml: String,
    ): List<String> {
        val ext = parseXml(extractionXml).documentElement
        return chatLeaks(ext.children("cloud-backup") + ext.children("device-transfer")) +
            chatLeaks(listOf(parseXml(fullXml).documentElement))
    }

    @Test
    fun `no backup or transfer section lets the chat dir out`() {
        assertEquals(emptyList<String>(), leaks(extraction, fullBackup))
        val manifest = parseXml(mergedManifest()).documentElement.children("application").single()
        assertEquals("false", manifest.android("allowBackup"))
    }

    @Test
    fun `planted negative - an include of the chat dir is caught`() {
        val include = "<include domain=\"file\" path=\"chat/\" />"
        val planted = extraction.plant("<device-transfer>", "<device-transfer>$include")
        assertTrue(leaks(planted, fullBackup).isNotEmpty())
        val dropped = fullBackup.plant("<exclude domain=\"file\" path=\".\" />", "")
        assertTrue(leaks(extraction, dropped).isNotEmpty())
    }

    @Test
    fun `the debug log export shares cache logs only`() {
        val paths = File(androidRoot, "app/src/debug/res/xml/log_export_paths.xml").readText()
        val shared = parseXml(paths).documentElement.children().map { it.tagName to it.getAttribute("path") }
        assertEquals(listOf("cache-path" to "logs/"), shared)
    }
}
