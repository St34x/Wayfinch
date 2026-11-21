// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.validate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

private fun parseXml(text: String): Element {
    val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    return builder.parse(text.byteInputStream()).documentElement
}

private fun Element.kids(): List<Element> = List(childNodes.length) { childNodes.item(it) }.filterIsInstance<Element>()

/** One finding per section that backs anything up: any `include`, or no `exclude` of the files domain at `.`. */
private fun backupViolations(xml: String): List<String> {
    val root = parseXml(xml)
    val sections = if (root.tagName == "full-backup-content") listOf(root) else root.kids()
    return sections.flatMap { section ->
        val includes = section.kids().filter { it.tagName == "include" }.map { "${section.tagName}: include" }
        val excluded =
            section.kids().any {
                it.tagName == "exclude" && it.getAttribute("domain") == "file" && it.getAttribute("path") == "."
            }
        includes + listOfNotNull("${section.tagName}: files not excluded".takeIf { !excluded })
    }
}

/** SAT-DT-264-02 (backup part) and SAT-DT-264-04 (empty hosts, empty permissions, nothing else reaches out). */
class BackupAndManifestRulesTest {
    private val appMain = File(requireNotNull(System.getProperty("todo.appMain")) { "todo.appMain is not set" })
    private val sources = File(requireNotNull(System.getProperty("todo.mainSources")) { "todo.mainSources not set" })
    private val moduleDir = sources.parentFile.parentFile.parentFile
    private val xml = File(appMain, "res/xml")

    private fun real(name: String): String = File(xml, name).readText()

    @Test
    fun `the app backs nothing up - allowBackup false, every rule section excludes the files domain`() {
        assertEquals(emptyList<String>(), backupViolations(real("backup_rules.xml")))
        assertEquals(emptyList<String>(), backupViolations(real("data_extraction_rules.xml")))
        assertEquals(setOf("cloud-backup", "device-transfer"), sectionNames(real("data_extraction_rules.xml")))
        assertTrue(File(appMain, "AndroidManifest.xml").readText().contains("android:allowBackup=\"false\""))
        val android = appMain.parentFile.parentFile.parentFile
        val manifests = android.walkTopDown().filter { it.name == "AndroidManifest.xml" && "/src/main/" in it.path }
        manifests.forEach { assertFalse(it.readText().contains("allowBackup=\"true\""), it.path) }
    }

    private fun sectionNames(text: String): Set<String> = parseXml(text).kids().map { it.tagName }.toSet()

    @Test
    fun `a planted include of the store in any section, or a missing exclude, is a violation`() {
        val rules = real("data_extraction_rules.xml")
        listOf("<cloud-backup>", "<device-transfer>").forEach { open ->
            val planted = rules.replace(open, "$open<include domain=\"file\" path=\"todo/items.bin\" />")
            assertEquals(1, backupViolations(planted).size, open)
        }
        val old = real("backup_rules.xml")
        val head = "<full-backup-content>"
        val one = old.replace(head, "$head<include domain=\"file\" path=\"todo/\" />")
        assertEquals(listOf("full-backup-content: include"), backupViolations(one))
        val open = old.replace("<exclude domain=\"file\" path=\".\" />", "<exclude domain=\"file\" path=\"cache\" />")
        assertEquals(listOf("full-backup-content: files not excluded"), backupViolations(open))
        val tail = "</data-extraction-rules>"
        val section = "<cross-platform-transfer><include domain=\"file\" path=\".\"/></cross-platform-transfer>"
        val extra = rules.replace(tail, section + tail)
        assertEquals(2, backupViolations(extra).size, "a section the app adds later must be held to the same rule")
    }

    @Test
    fun `the manifest has no host, permission, input or server counterpart, one region, the clock read only`() {
        val m = TODO_MANIFEST
        assertEquals(emptyList<String>(), m.networkHosts)
        assertEquals(emptyList<String>(), m.permissions)
        assertEquals(emptyList<String>(), m.input)
        assertEquals(emptyList<String>(), m.skills)
        assertEquals(emptyList<String>(), m.requires)
        assertEquals(null, m.serverCounterpart)
        assertEquals(listOf(Region.MAIN), m.regions)
        assertEquals(listOf("clock"), m.reads)
        assertEquals(emptyList<Any>(), validate(m))
    }

    @Test
    fun `the module folder has no manifest or resources of its own and depends on module-api only (REV R5)`() {
        assertFalse(File(moduleDir, "src/main/AndroidManifest.xml").exists())
        assertFalse(File(moduleDir, "AndroidManifest.xml").exists())
        val gradle = File(moduleDir, "build.gradle.kts").readText()
        val projects = Regex("""project\("(:[\w:-]+)"\)""").findAll(gradle).map { it.groupValues[1] }.toSet()
        assertEquals(setOf(":module-api"), projects)
        assertFalse(gradle.contains("com.android"), "the module is pure Kotlin")
        assertFalse(gradle.contains("android.library"))
    }
}
