// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * One call path to the driver's image and scene methods: outside the vendored driver, only our page package
 * (`app.hudcompanion.glasses.page`) may name them. The image row of [FrameGuard] is open, so a second caller would
 * put images anywhere and build containers and page rebuilds outside our page model. Source rule over every
 * non-test source set under `android/`, comments and strings included (a reflective call by name is caught too).
 * The bytecode form over the compiled classes of every module is `page.PageCallBytecodeTest` (SAT-DT-89-03).
 */
class SceneCallSourceTest {
    private val androidRoot: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
    private val names =
        listOf(
            "displayBitmap",
            "drawLayoutBitmap",
            "drawLayoutText",
            "applySceneFrame",
            "removeLayoutElement",
            "clearSceneElements",
            "onSceneReplay",
        )
    private val call = Regex("""(?<![A-Za-z0-9_])(?:${names.joinToString("|")})(?![A-Za-z0-9_])""")
    private val driverMain = "third_party/g2-driver/src/main/"
    private val pagePackage = "glasses/src/main/kotlin/app/hudcompanion/glasses/page/"
    private val testSets = listOf("/src/test/", "/src/androidTest/", "/src/testFixtures/")

    /** Every Kotlin and Java file under `android/` outside build output and test source sets, by relative path. */
    private fun sources(): Map<String, String> =
        androidRoot
            .walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .map { it.relativeTo(androidRoot).invariantSeparatorsPath to it }
            .filter { (path, _) -> testSets.none { "/$path".contains(it) } }
            .associate { (path, file) -> path to file.readText() }

    /** The files outside the driver and the page package that name one of the methods. */
    private fun offenders(sources: Map<String, String>): List<String> =
        sources
            .filter { (path, _) -> !path.startsWith(driverMain) && !path.startsWith(pagePackage) }
            .filter { (_, text) -> call.containsMatchIn(text) }
            .keys
            .sorted()

    @Test
    fun `no main code outside the driver and the page package names an image or scene method of the driver`() {
        val sources = sources()
        val modules = sources.keys.map { it.substringBefore("/src/", "") }.toSet()
        val wanted = listOf("app", "glasses", "core", "protocol", "third_party/g2-driver")
        assertTrue(wanted.all { it in modules }, "$modules")
        assertTrue(sources.keys.none { path -> testSets.any { it in "/$path" } })
        assertEquals(emptyList<String>(), offenders(sources))
    }

    @Test
    fun `every listed name is a method the driver declares, so the rule watches real entry points`() {
        val shim = sources().getValue("${driverMain}kotlin/app/hudcompanion/g2driver/sgcs/SGCManager.kt")
        for (name in names) assertTrue(Regex("""open fun $name\(""").containsMatchIn(shim), name)
    }

    @Test
    fun `the rule flags a call, a method reference and a reflective name outside the page package`() {
        val planted =
            mapOf(
                "hud/src/main/kotlin/app/hudcompanion/hud/Tile.kt" to "fun f(g: G2) = g.displayBitmap(s, 0, 0, 1, 1)",
                "app/src/main/kotlin/app/hudcompanion/Ref.kt" to "val r = G2::applySceneFrame",
                "glasses/src/main/kotlin/app/hudcompanion/glasses/text/X.kt" to "m(\"drawLayoutBitmap\")",
                "modules/clock/src/debug/kotlin/C.kt" to "x.clearSceneElements(ids)",
                "${pagePackage}G2Page.kt" to "driver.drawLayoutBitmap(a, 0, 0, 1, 1, \"i\", null)",
                "${driverMain}kotlin/app/hudcompanion/g2driver/sgcs/G2.kt" to "override fun displayBitmap(",
                "hud/src/main/kotlin/app/hudcompanion/hud/Ok.kt" to "fun displayBitmapSize() = myDrawLayoutText",
            )
        val expected =
            listOf(
                "app/src/main/kotlin/app/hudcompanion/Ref.kt",
                "glasses/src/main/kotlin/app/hudcompanion/glasses/text/X.kt",
                "hud/src/main/kotlin/app/hudcompanion/hud/Tile.kt",
                "modules/clock/src/debug/kotlin/C.kt",
            )
        assertEquals(expected, offenders(planted))
    }
}
