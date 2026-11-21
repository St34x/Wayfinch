// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File

/**
 * T1.382a (SEC, exported launcher): the launch router and its two screens are in the merged RELEASE manifest (release
 * opened nothing before, H-25), unexported with no intent filter, and the launcher stays the one MAIN/LAUNCHER entry
 * (`shell.MainActivity`). The enrolled target named by `router_home_screen` is a declared, unexported activity of the
 * main source set. Planted negatives (on the parsed manifest): a missing router, an exported one, a filter on it.
 */
class RouterManifestRulesTest {
    private val router = "app.hudcompanion.ui.RouterActivity"
    private val screens = listOf(router, "app.hudcompanion.ui.StorageErrorActivity", home())

    private fun home(): String {
        val main = File(androidRoot, "app/src/main/res/values/strings_router.xml").readText()
        return checkNotNull(Regex("""router_home_screen"[^>]*>([\w.]+)<""").find(main)).groupValues[1]
    }

    private fun merged(): Document = parseXml(mergedManifest())

    private fun activity(
        doc: Document,
        name: String,
    ): Element? = doc.all("activity").firstOrNull { it.android("name") == name }

    private fun problems(doc: Document): List<String> =
        buildList {
            for (name in screens) {
                val element = activity(doc, name)
                when {
                    element == null -> add("$name is not in the manifest")
                    element.android("exported") != "false" -> add("$name is not exported=false")
                    element.children("intent-filter").isNotEmpty() -> add("$name has an intent filter")
                }
            }
            val launchers =
                doc.all("category").filter {
                    it.android("name") == "android.intent.category.LAUNCHER" &&
                        (it.parentNode as Element).tagName == "intent-filter"
                }
            val owner = launchers.map { (it.parentNode.parentNode as Element).android("name") }
            if (owner != listOf("app.hudcompanion.shell.MainActivity")) add("launcher entries: $owner")
        }

    @Test
    fun `the release manifest declares the router and its screens unexported and filterless`() {
        assertEquals(emptyList<String>(), problems(merged()))
    }

    @Test
    fun `the enrolled target is a main-source-set activity not a debug screen`() {
        assertTrue(home().startsWith("app.hudcompanion.ui."), "release Home target: ${home()}")
    }

    @Test
    fun `planted negative - a missing router fails the rule`() {
        val doc = merged()
        val element = checkNotNull(activity(doc, router))
        element.parentNode.removeChild(element)
        assertTrue(problems(doc).isNotEmpty(), "a missing router passed")
    }

    @Test
    fun `planted negative - an exported router fails the rule`() {
        val doc = merged()
        checkNotNull(activity(doc, router)).setAttributeNS(ANDROID_NS, "android:exported", "true")
        assertTrue(problems(doc).isNotEmpty(), "an exported router passed")
    }

    @Test
    fun `planted negative - a filter on the router fails the rule`() {
        val doc = merged()
        checkNotNull(activity(doc, router)).appendChild(doc.createElement("intent-filter"))
        assertTrue(problems(doc).isNotEmpty(), "a filter on the router passed")
    }
}
