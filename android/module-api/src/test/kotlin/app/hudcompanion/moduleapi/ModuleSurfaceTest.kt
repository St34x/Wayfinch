// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** What the contract hands to a module, and what the module may import: both pinned from the outside. */
class ModuleSurfaceTest {
    private fun names(type: Class<*>): Set<String> = type.methods.map { it.name }.toSet()

    private fun declaredNames(type: Class<*>): Set<String> = type.declaredMethods.map { it.name }.toSet()

    @Test
    fun `a module reaches the nine ports and nothing else`() {
        val getters =
            listOf("Regions", "Input", "Data", "Http", "Server", "Settings", "Scheduler", "Strings", "Glances")
        assertEquals(getters.map { "get$it" }.toSet(), names(ModuleContext::class.java))
        assertEquals(setOf("getManifest", "start", "stop"), names(Module::class.java))
    }

    @Test
    fun `the http port of a module can ask but cannot cut egress`() {
        assertEquals(HttpPort::class.java, ModuleContext::class.java.getMethod("getHttp").returnType)
        assertEquals(setOf("get"), names(HttpPort::class.java))
    }

    @Test
    fun `refuseAll is on the core's own port, which is an http port`() {
        assertTrue(HttpPort::class.java.isAssignableFrom(RevocableHttpPort::class.java))
        assertEquals(setOf("refuseAll"), declaredNames(RevocableHttpPort::class.java))
        assertEquals(setOf("get", "refuseAll"), names(RevocableHttpPort::class.java))
    }

    @Test
    fun `a refused host carries its name, in the message too`() {
        val refused = HostRefusedException("other.example.org")
        assertEquals("other.example.org", refused.host)
        assertEquals("host refused: other.example.org", refused.message)
        assertInstanceOf(RuntimeException::class.java, refused)
    }

    @Test
    fun `the main sources use no network, file, clock, thread, Android or coroutine type`() {
        val files = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(files.size >= 7, "found only ${files.size} main sources")
        val hits =
            files.flatMap { f ->
                f
                    .readLines()
                    .withIndex()
                    .filter { BANNED.containsMatchIn(it.value) }
                    .map { "${f.name}:${it.index + 1}" }
            }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun `the banned pattern catches each kind of use the README names`() {
        val used =
            listOf(
                "import java.net.URI",
                "import java.io.File",
                "val t = java.time.Instant.now()",
                "val ms = System.currentTimeMillis()",
                "val ns = System.nanoTime()",
                "Thread(Runnable { }).start()",
                "kotlin.concurrent.thread { }",
                "val r = kotlin.random.Random.Default",
                "val now = kotlin.time.TimeSource.Monotonic.markNow()",
                "kotlin.io.println(1)",
                "println(\"x\")",
                "val line = readLine()",
                "Runtime.getRuntime()",
                "import android.util.Log",
                "import kotlinx.coroutines.delay",
            )
        val notUsed = listOf("val s = Region.SYSTEM", "// a system of rules", "val threadsafe = 1", "fun sprint() = 1")
        assertEquals(emptyList<String>(), used.filterNot { BANNED.containsMatchIn(it) })
        assertEquals(emptyList<String>(), notUsed.filter { BANNED.containsMatchIn(it) })
    }

    private companion object {
        val BANNED =
            listOf(
                """java\.(net|io|nio|sql|time|util\.concurrent)""",
                """javax\.""",
                """androidx?\.""",
                """kotlinx\.""",
                """kotlin\.(io|concurrent|random|time)\b""",
                """Thread\b""",
                """System\.""",
                """Runtime\.""",
                """(println|print|readLine|readln)\(""",
            ).joinToString("|", prefix = """\b(""", postfix = ")").let { Regex(it) }
    }
}
