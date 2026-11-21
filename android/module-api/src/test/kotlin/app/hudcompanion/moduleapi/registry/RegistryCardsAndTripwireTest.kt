// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.registry

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** SAT-DT-155c-02 (cards the dashboard may focus), SAT-DT-155c-03 (no link or skill path drives the registry). */
class RegistryCardsAndTripwireTest {
    @Test
    fun `SAT-DT-155c-02 unknown, off and non-widget ids are skipped with one line each, in order, no crash`() {
        val rig = RegistryRig()
        rig.add(plain("todo"))
        rig.add(plain("clock"))
        rig.add(plain("date"))
        rig.registry.enable("todo")
        rig.registry.enable("clock")
        val lines = mutableListOf<String>()
        val cards = listOf("ghost", "todo", "date", "clock", "todo", "")
        val shown = rig.registry.cardsToShow(cards, { it.id == "todo" }) { id, why -> lines += "$id: $why" }
        assertEquals(listOf("todo"), shown)
        assertEquals(listOf("ghost: unknown", "date: off", "clock: not a widget", "todo: repeated", ": unknown"), lines)
    }

    @Test
    fun `SAT-DT-155c-02 planted - the id of a module without the widget surface is never shown`() {
        val rig = RegistryRig()
        rig.add(plain("clock"))
        rig.registry.enable("clock")
        val lines = mutableListOf<String>()
        assertEquals(emptyList<String>(), rig.registry.cardsToShow(listOf("clock"), { false }) { id, _ -> lines += id })
        assertEquals(listOf("clock"), lines)
    }

    @Test
    fun `SAT-DT-155c-03 no class of the link or of the phone skills reaches the registry or writes its keys`() {
        val roots = listOf(File("../hermeslink"), File("../skills"))
        roots.forEach { assertTrue(File(it, "build.gradle.kts").isFile, "missing module ${it.path}") }
        val files = roots.flatMap { root -> root.resolve("src/main").walkTopDown().filter { it.extension == "kt" } }
        assertTrue(files.size >= MIN_LINK_SOURCES, "found only ${files.size} link and skill sources")
        val scanned = files + roots.map { File(it, "build.gradle.kts") }
        val hits = scanned.flatMap { f -> tripwireHits(f.readText()).map { "${f.path}:$it" } }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `SAT-DT-155c-03 planted - a frame handler that enables a module, or writes a module key, is caught`() {
        val handler =
            listOf(
                "import app.hudcompanion.moduleapi.registry.ModuleRegistry",
                "class FrameHandler(private val r: ModuleRegistry) {",
                "    fun onFrame(id: String) = r.enable(id)",
                "}",
            ).joinToString("\n")
        assertEquals(listOf(1, 2), tripwireHits(handler))
        val writes =
            listOf(
                "settings.set(\"modules.weather.on\", \"true\")",
                "settings.set(\"dashboard.cards\", id)",
                "store.put(\"face.slots.left\", v)",
                "fun consent(t: Token) = registry.grantConsent(id, t)",
                "implementation(project(\":module-api\"))",
            )
        assertEquals(listOf(1, 2, 3, 4, 5), tripwireHits(writes.joinToString("\n")))
        assertEquals(emptyList<Int>(), tripwireHits("val dashboardCards = 1 // the face of it, modules in general"))
    }

    private fun tripwireHits(text: String): List<Int> =
        text
            .lines()
            .withIndex()
            .filter { TRIPWIRE.containsMatchIn(it.value) }
            .map { it.index + 1 }

    private companion object {
        const val MIN_LINK_SOURCES = 10
        val TRIPWIRE =
            Regex(
                listOf(
                    """app\.hudcompanion\.moduleapi""",
                    """\bModuleRegistry\b""",
                    """\bgrantConsent\b""",
                    "\"(dashboard|face|modules)\\.",
                    """:module-api""",
                ).joinToString("|"),
            )
    }
}
