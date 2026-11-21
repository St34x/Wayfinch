// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

import app.hudcompanion.glasses.plant.PlantedSceneCaller
import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaAccess
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * SAT-DT-89-03, the bytecode rule: in the compiled main classes of every module, only our page package (compiled from
 * `:glasses`) and the vendored driver itself call or reference the driver's scene and image methods. A class is let
 * through by its package AND by the class directory it was compiled into, so another module cannot borrow the page
 * package name. The source rule `SceneCallSourceTest` adds what bytecode cannot see (a reflective call by name).
 */
class PageCallBytecodeTest {
    private val dirs: Map<String, File> =
        checkNotNull(System.getProperty("sat.mainClassDirs")) { "run through Gradle: sat.mainClassDirs is not set" }
            .split("|")
            .associate { it.substringBefore("=") to File(it.substringAfter("=")).canonicalFile }

    private fun origin(cls: JavaClass): String =
        cls.source
            .map { it.uri }
            .filter { it.scheme == "file" }
            .map { File(it).canonicalPath }
            .orElse("")

    private fun inPackage(
        cls: JavaClass,
        name: String,
    ) = cls.packageName == name || cls.packageName.startsWith("$name.")

    private fun from(
        cls: JavaClass,
        module: String,
    ) = origin(cls).startsWith(dirs.getValue(module).path + File.separator)

    private fun allowed(cls: JavaClass): Boolean {
        val page = inPackage(cls, PAGE) && from(cls, ":glasses")
        return page || (inPackage(cls, DRIVER) && from(cls, ":third_party:g2-driver"))
    }

    private val outside =
        describe("are outside the page package of :glasses and the driver") { c: JavaClass -> !allowed(c) }

    private val rule =
        noClasses()
            .that(outside)
            .should()
            .accessTargetWhere(
                describe("is a scene, image or container method of the driver") { access: JavaAccess<*> ->
                    guarded(access)
                },
            )

    /** The text path's driver adapter may still write and clear its text wall; nothing else outside may. */
    private fun guarded(access: JavaAccess<*>): Boolean {
        val name = access.target.name
        if (!access.target.owner.isAssignableTo(SCENE_OWNER)) return false
        val textPath = access.originOwner.name == TEXT_DRIVER && from(access.originOwner, ":glasses")
        return name in NAMES || (name in TEXT_PATH_NAMES && !textPath)
    }

    private fun mainClasses(): JavaClasses = ClassFileImporter().importPaths(dirs.values.map { it.toPath() })

    private fun violations(classes: JavaClasses): List<String> = rule.evaluate(classes).failureReport.details

    @Test
    fun `every module's main classes are read`() {
        val wanted = listOf(":app", ":glasses", ":core", ":protocol", ":shell", ":hermeslink")
        assertTrue(dirs.keys.containsAll(wanted + ":third_party:g2-driver"), "${dirs.keys}")
        val root = generateSequence(dirs.getValue(":glasses")) { it.parentFile }.first { File(it, SETTINGS).isFile }
        // Every module with Kotlin or Java main sources (`:audio` has a manifest only).
        val modules =
            root
                .walkTopDown()
                .onEnter { it.name != "build" && it.name != ".gradle" && it.name != "src" }
                .filter { File(it, "build.gradle.kts").isFile && File(it, "src/main").hasCode() }
                .map { ":" + it.relativeTo(root).invariantSeparatorsPath.replace('/', ':') }
                .toSet()
        assertTrue(modules.containsAll(wanted), "$modules")
        assertTrue(dirs.keys.containsAll(modules), "modules without their classes in the rule: ${modules - dirs.keys}")
        for (module in modules) {
            val dir = dirs.getValue(module)
            assertTrue(dir.walkTopDown().any { it.extension == "class" }, "no class file for $module in $dir")
        }
    }

    private fun File.hasCode(): Boolean = walkTopDown().any { it.extension == "kt" || it.extension == "java" }

    @Test
    fun `no main class outside the page package and the driver calls a scene or image method of the driver`() {
        val classes = mainClasses()
        assertEquals(emptyList<String>(), violations(classes))
        val pageDriver = classes.get(G2PageDriver::class.java)
        assertTrue(pageDriver.methodCallsFromSelf.any { it.target.name == "applySceneFrame" }, "control: no page call")
        assertTrue(allowed(pageDriver))
    }

    @Test
    fun `the rule flags a call, a method reference and a page-named class from another class directory`() {
        val importer = ClassFileImporter()
        val outsideCalls = violations(importer.importPackages(PLANT))
        val pageNamed = violations(importer.importClasses(PlantedPageNamedCaller::class.java))
        val found = (outsideCalls + pageNamed).joinToString("\n")
        assertTrue("PlantedSceneCaller.call(" in found && "displayBitmap" in found, found)
        assertTrue("applySceneFrame" in found, "the method reference passed: $found")
        assertTrue("PlantedPageNamedCaller" in found && "drawLayoutBitmap" in found, found)
    }

    @Test
    fun `the rule flags the text and clear methods that build or clear containers outside the text path`() {
        val found = violations(ClassFileImporter().importClasses(PlantedSceneCaller::class.java)).joinToString("\n")
        for (name in NAMES_ADDED + TEXT_PATH_NAMES) {
            assertTrue("PlantedSceneCaller.containers(" in found && "$name(" in found, "$name passed: $found")
        }
        val textDriver = mainClasses().get(TEXT_DRIVER)
        assertTrue(textDriver.methodCallsFromSelf.any { it.target.name == "clearDisplay" }, "control: no text call")
    }

    private companion object {
        const val PAGE = "app.hudcompanion.glasses.page"
        const val PLANT = "app.hudcompanion.glasses.plant"
        const val DRIVER = "app.hudcompanion.g2driver"
        const val SCENE_OWNER = "app.hudcompanion.g2driver.sgcs.SGCManager"
        const val TEXT_DRIVER = "app.hudcompanion.glasses.text.G2TextDriver"
        const val SETTINGS = "settings.gradle.kts"

        /** Driver methods that build or clear text containers outside the page model. */
        val NAMES_ADDED = setOf("sendPositionedText", "sendText", "sendDoubleTextWall")

        /** Also container methods, but the text path's adapter [TEXT_DRIVER] calls them (`GlassesText`). */
        val TEXT_PATH_NAMES = setOf("sendTextWall", "clearDisplay")
        val NAMES =
            setOf(
                "displayBitmap",
                "drawLayoutBitmap",
                "drawLayoutText",
                "applySceneFrame",
                "removeLayoutElement",
                "clearSceneElements",
                "onSceneReplay",
            ) + NAMES_ADDED
    }
}
