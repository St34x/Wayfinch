// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.modules.todo

import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.validate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import java.util.ServiceLoader
import javax.xml.parsers.DocumentBuilderFactory

private val banned =
    listOf(
        "app.hudcompanion.glasses",
        "app.hudcompanion.hermeslink",
        "okhttp3",
        "java.net",
        "android.bluetooth",
        "Thread",
        "java.util.concurrent",
        "kotlin.concurrent",
        "kotlinx.coroutines",
    ).map { Regex("""(^|[^\w.])${Regex.escape(it)}\b""") }

/** The banned API names [text] mentions (in an import or written out in full). */
private fun boundaryFindings(text: String): List<String> = banned.filter { it.containsMatchIn(text) }.map { it.pattern }

private fun manifestFindings(m: ModuleManifest): List<String> =
    listOfNotNull(
        "networkHosts".takeIf { m.networkHosts.isNotEmpty() },
        "permissions".takeIf { m.permissions.isNotEmpty() },
    )

private fun Element.rows(): List<Element> = List(childNodes.length) { childNodes.item(it) }.filterIsInstance<Element>()

private fun Element.excludesFiles(): Boolean =
    rows().any { it.tagName == "exclude" && it.getAttribute("domain") == "file" && it.getAttribute("path") == "." }

/** Each rule section must exclude the `file` domain at `.` and include nothing of `file` or `root`. */
private fun backupFindings(xml: String): List<String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
    val sections =
        listOf("full-backup-content", "cloud-backup", "device-transfer").flatMap { name ->
            doc.getElementsByTagName(name).let { list -> List(list.length) { list.item(it) as Element } }
        }
    return sections.flatMap { section ->
        val includes = section.rows().filter { it.tagName == "include" && it.getAttribute("domain") in INCLUDED }
        includes.map { "include ${it.getAttribute("domain")}:${it.getAttribute("path")}" } +
            listOfNotNull("file not excluded".takeIf { !section.excludesFiles() })
    }
}

private val INCLUDED = setOf("file", "root")

/** SAT-DT-264-04 (manifest and module boundary) and SAT-DT-264-02 (backup rules), each with its planted negative. */
class TodoManifestTest {
    private val appMain = File(requireNotNull(System.getProperty("todo.appMain")) { "todo.appMain is not set" })
    private val sources = File(requireNotNull(System.getProperty("todo.mainSources")) { "todo.mainSources not set" })

    @Test
    fun `SAT-DT-264-04 no host, no permission, a valid manifest with the two glances and the widget surface`() {
        assertEquals(emptyList<Any>(), manifestFindings(TODO_MANIFEST))
        assertEquals(emptyList<Any>(), validate(TODO_MANIFEST))
        assertEquals(listOf(KIND_ALARM, KIND_OPEN), TODO_MANIFEST.glances.map { it.kind })
        assertEquals(listOf("clock"), TODO_MANIFEST.reads)
        assertTrue(TODO_MANIFEST.widget != null)
        val planted = TODO_MANIFEST.copy(networkHosts = listOf("api.example.org"), permissions = listOf("x.CAMERA"))
        assertEquals(listOf("networkHosts", "permissions"), manifestFindings(planted))
    }

    @Test
    fun `the module registers itself for the modules page`() {
        val found = ServiceLoader.load(Module::class.java).map { it.manifest.id }
        assertEquals(listOf("todo"), found)
    }

    @Test
    fun `SAT-DT-264-04 the main sources reach no link, glasses, network, Bluetooth or thread API`() {
        val files = sources.walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(files.size >= 5, files.toString())
        val found = files.flatMap { f -> boundaryFindings(f.readText()).map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), found)
        listOf("import okhttp3.OkHttpClient", "val u = java.net.URL(x)", "Thread { }.start()").forEach {
            assertEquals(1, boundaryFindings(it).size, it)
        }
    }

    @Test
    fun `SAT-DT-264-02 backups are off and every rule excludes the files domain the store lives in`() {
        val rules = listOf("backup_rules.xml", "data_extraction_rules.xml").map { File(appMain, "res/xml/$it") }
        assertEquals(emptyList<String>(), rules.flatMap { backupFindings(it.readText()) })
        val manifest = File(appMain, "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:allowBackup=\"false\""), "allowBackup is not false")
        val text = rules[0].readText()
        val open = "<full-backup-content>"
        val include = text.replace(open, "$open<include domain=\"file\" path=\"todo/\" />")
        assertEquals(listOf("include file:todo/"), backupFindings(include))
        val gone = text.replace("<exclude domain=\"file\" path=\".\" />", "")
        assertEquals(listOf("file not excluded"), backupFindings(gone))
    }
}
