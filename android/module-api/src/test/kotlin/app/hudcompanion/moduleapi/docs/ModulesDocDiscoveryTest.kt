// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.docs

import app.hudcompanion.moduleapi.Module
import app.hudcompanion.moduleapi.ModuleContext
import app.hudcompanion.moduleapi.ModuleManifest
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.VALID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import kotlin.reflect.KClass

/** A module that registers itself as a service; the manifests differ in id only. */
open class StubModule(
    id: String,
) : Module {
    override val manifest: ModuleManifest = VALID.copy(id = id, regions = listOf(Region.MAIN))

    override fun start(ctx: ModuleContext) = Unit

    override fun stop() = Unit
}

class StubAlpha : StubModule("alpha")

class StubZulu : StubModule("zulu")

class StubAlphaAgain : StubModule("alpha")

/**
 * The generator finds modules through `ServiceLoader`; the real modules of a full build (T1.427) come first. Here a
 * class loader with a `META-INF/services` file stands in for the classpath of a further module.
 */
class ModulesDocDiscoveryTest {
    private val messages = mutableListOf<String>()

    private fun <T> registered(
        dir: File,
        vararg services: KClass<out Module>,
        block: () -> T,
    ): T {
        val file = File(dir, "META-INF/services/" + Module::class.java.name)
        file.parentFile.mkdirs()
        file.writeText(services.joinToString("\n") { it.java.name } + "\n")
        val thread = Thread.currentThread()
        val before = thread.contextClassLoader
        thread.contextClassLoader = URLClassLoader(arrayOf(dir.toURI().toURL()), before)
        try {
            return block()
        } finally {
            thread.contextClassLoader = before
        }
    }

    private fun run(vararg args: String): Int = runModulesDoc(args.toList()) { messages += it }

    @Test
    fun `a registered module is found, written to the page in id order and the page then checks fresh`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        val real = installedManifests()
        val ids = (real.map { it.id } + listOf("alpha", "zulu")).joinToString(",")
        registered(dir, StubZulu::class, StubAlpha::class) {
            assertEquals(real.map { it.id } + listOf("zulu", "alpha"), installedManifests().map { it.id })
            assertEquals(0, run("--write", page.path, "--modules", ids), messages.toString())
            assertEquals(0, run("--check", page.path, "--modules", ids), messages.toString())
        }
        val text = page.readText()
        assertTrue(text.indexOf("| `alpha` |") in 0 until text.indexOf("| `zulu` |"), text)
        assertFalse("No module is installed" in text)
        assertEquals(renderModulesDoc(real + listOf(StubAlpha().manifest, StubZulu().manifest)), text)
    }

    @Test
    fun `the page written with no module registered is stale once a module registers`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        assertEquals(0, run("--write", page.path))
        registered(dir, StubAlpha::class) {
            assertEquals(1, run("--check", page.path))
        }
        assertTrue(messages.single().contains("stale"), messages.toString())
    }

    @Test
    fun `two services with one id stop the generator and no page is written`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        registered(dir, StubAlpha::class, StubAlphaAgain::class) {
            assertEquals(2, run("--write", page.path))
            assertEquals(2, run("--check", page.path))
        }
        assertTrue(messages.all { it.contains("registered twice: alpha") }, messages.toString())
        assertFalse(page.exists())
    }

    @Test
    fun `every folder that registered nothing is named, also when others did register`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        registered(dir, StubAlpha::class) {
            assertEquals(2, run("--write", page.path, "--modules", "alpha,ghost,phantom"))
        }
        assertTrue(messages.single().contains("ghost") && messages.single().contains("phantom"), messages.toString())
        assertFalse(messages.single().contains("alpha"), messages.toString())
        assertFalse(page.exists())
    }

    @Test
    fun `a folder that registered nothing leaves an existing page untouched and fails check mode too`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        assertEquals(0, run("--write", page.path))
        val before = page.readBytes()
        assertEquals(2, run("--write", page.path, "--modules", "ghost"))
        assertEquals(2, run("--check", page.path, "--modules", "ghost"))
        assertTrue(before.contentEquals(page.readBytes()))
    }

    @Test
    fun `an empty or comma only module list expects nothing`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        assertEquals(0, run("--write", page.path, "--modules", ""))
        assertEquals(0, run("--check", page.path, "--modules", ",,"))
    }

    @Test
    fun `a page that differs only in its line ends or its final newline is stale`(
        @TempDir dir: File,
    ) {
        val page = File(dir, "modules.md")
        assertEquals(0, run("--write", page.path))
        val text = page.readText()
        page.writeText(text.replace("\n", "\r\n"))
        assertEquals(1, run("--check", page.path))
        page.writeText(text + "\n")
        assertEquals(1, run("--check", page.path))
        page.writeText(text.trimEnd())
        assertEquals(1, run("--check", page.path))
        page.writeText(text)
        assertEquals(0, run("--check", page.path))
    }
}
