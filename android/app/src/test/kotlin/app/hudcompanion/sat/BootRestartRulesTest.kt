// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import app.hudcompanion.service.boot.BootRestart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File

/**
 * T1.346 (SAT-PL-80, -83; SEC-SPEC-17 manifest and source part): the merged release manifest has one receiver, the
 * boot / update receiver: `exported="false"`, no own process, one filter of exactly the two system actions the code
 * acts on ([BootRestart.ACTIONS]), no category, data, priority or permission; and the boot sources read nothing of the
 * intent but its action. Each rule runs on planted negatives (an extra action among them).
 */
class BootRestartRulesTest {
    private val receiver = "app.hudcompanion.service.boot.BootRestartReceiver"

    private fun Element.values(tag: String): List<String> = children(tag).map { it.android("name").orEmpty() }

    private fun problemsOf(r: Element): List<String> {
        val name = r.android("name")
        val filter = r.children("intent-filter").singleOrNull()
        val actions = filter?.values("action").orEmpty()
        val twoActions = actions.size == 2 && actions.toSet() == BootRestart.ACTIONS
        val actionsOnly = filter?.children()?.all { it.tagName == "action" } ?: true
        return listOfNotNull(
            "other receiver $name".takeIf { name != receiver },
            "receiver $name is not exported=\"false\"".takeIf { r.android("exported") != "false" },
            "own process for $name".takeIf { r.android("process") != null },
            "permission on $name".takeIf { r.android("permission") != null },
            "not one intent filter on $name".takeIf { filter == null },
            "actions of $name are $actions".takeUnless { twoActions },
            "category or data on $name".takeUnless { actionsOnly },
            "priority on $name".takeIf { filter?.android("priority") != null },
        )
    }

    private fun receiverProblems(doc: Document): List<String> {
        val all = doc.all("receiver")
        val once = listOfNotNull("$receiver not declared exactly once".takeUnless { all.size == 1 })
        return all.flatMap(::problemsOf) + once
    }

    private fun planted(change: (Element) -> Unit): Document =
        parseXml(mergedManifest()).also { doc -> change(doc.all("receiver").single()) }

    private fun Element.addChild(
        tag: String,
        name: String,
    ) {
        val child = ownerDocument.createElement(tag)
        child.setAttributeNS(ANDROID_NS, "android:name", name)
        appendChild(child)
    }

    private fun Element.filter(): Element = children("intent-filter").single()

    @Test
    fun `the release manifest has the one boot receiver, unexported, with the two system actions only`() {
        assertEquals(emptyList<String>(), receiverProblems(parseXml(mergedManifest())))
    }

    @Test
    fun `a planted extra action, exported receiver, category, data or second receiver fails the rule`() {
        val plants =
            listOf<(Element) -> Unit>(
                { it.filter().addChild("action", "app.hudcompanion.BOOT") },
                { it.filter().addChild("action", "android.intent.action.LOCKED_BOOT_COMPLETED") },
                { it.setAttributeNS(ANDROID_NS, "android:exported", "true") },
                { it.removeAttributeNS(ANDROID_NS, "exported") },
                { it.filter().addChild("category", "android.intent.category.DEFAULT") },
                { it.filter().addChild("data", "x") },
                { it.setAttributeNS(ANDROID_NS, "android:process", ":boot") },
                { it.filter().setAttributeNS(ANDROID_NS, "android:priority", "999") },
                { it.parentNode.appendChild(it.cloneNode(true)) },
            )
        plants.forEachIndexed { i, plant ->
            assertTrue(receiverProblems(planted(plant)).isNotEmpty(), "plant $i passed")
        }
    }

    /** A member read of anything of the intent beyond its action (extras, data, clip data, the whole bundle). */
    private val intentContent =
        Regex(
            """\.\s*(extras|getExtras|get\w*Extra|hasExtra|getData|data|dataString|getDataString|""" +
                """clipData|getClipData)\b""",
        )

    private fun bootSources(): Map<String, String> =
        File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/boot")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .associate { it.name to it.readText() }

    private fun sourceProblems(files: Map<String, String>): List<String> =
        files.flatMap { (name, text) -> intentContent.findAll(text).map { "$name: ${it.value}" }.toList() }

    @Test
    fun `the boot sources read only the action of the intent`() {
        val files = bootSources()
        assertTrue("intent.action" in files.getValue("BootRestartReceiver.kt"), "the receiver moved: vacuous rule")
        assertEquals(emptyList<String>(), sourceProblems(files))
    }

    @Test
    fun `a planted extra or data read fails the source rule`() {
        val files = bootSources()
        val text = files.getValue("BootRestartReceiver.kt")
        listOf("intent.getStringExtra(\"x\")", "intent.extras", "intent.data", "intent.getBooleanExtra(\"x\", true)")
            .forEach { read ->
                val planted = files + ("BootRestartReceiver.kt" to text.plant("intent.action", "$read; intent.action"))
                assertTrue(sourceProblems(planted).isNotEmpty(), "a planted '$read' passed")
            }
    }
}
