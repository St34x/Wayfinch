// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.log

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Who may reach [AppLog]: its call sites are not collected by the line pin when they use the object by name
 * (`AppLog.line(x)`), so no main source of any module may name it in code except `EnrolEntry.kt` (the one place that
 * wires it, as a bare port argument), and `AppLog.kt` itself writes `Log.i` only, from a `String`, never a throwable.
 */
class AppLogCallerSourceTest {
    private val androidRoot = File("..")
    private val wiring = "hermeslink/src/main/kotlin/app/hudcompanion/hermeslink/enroll/EnrolEntry.kt"
    private val sink = "hermeslink/src/main/kotlin/app/hudcompanion/hermeslink/log/AppLog.kt"
    private val other = "core/src/main/kotlin/app/hudcompanion/core/revoke/RevocationSequence.kt"

    private val named = Regex("""\bAppLog\b""")
    private val usedAsReceiver = Regex("""\bAppLog\s*(\.|::|\?\.|!!)""")
    private val logCall = Regex("""\bLog\.\w+\(.*\)""")
    private val throwables =
        Regex("""\b(Throwable|Exception|Error|StackTraceElement)\b|stackTrace|printStackTrace|getStackTraceString""")
    private val port = Regex("""override fun (code|line)\((\w+): String\): Unit = write\(\2\)""")

    private fun mainSources(): Map<String, String> =
        androidRoot
            .walk()
            .onEnter { (it.name != "build" || !File(it.parentFile, "src").isDirectory) && it.name != ".gradle" }
            .filter { it.isFile && it.extension in setOf("kt", "java") }
            .filter { "/src/main/" in it.relativeTo(androidRoot).invariantSeparatorsPath }
            .associate { it.relativeTo(androidRoot).invariantSeparatorsPath to it.readText() }

    private fun code(text: String): List<String> =
        text.lines().map { it.trim() }.filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }

    /** Files (other than the sink) that name `AppLog` in code, outside comments and KDoc. */
    private fun namingFiles(files: Map<String, String>): List<String> =
        files.filter { (path, text) -> path != sink && code(text).any { named.containsMatchIn(it) } }.keys.sorted()

    @Test
    fun `only EnrolEntry names AppLog in code across every main source set`() {
        val files = mainSources()
        assertTrue(files.size > 50 && sink in files && wiring in files, "main sources not scanned: ${files.size}")
        assertEquals(listOf(wiring), namingFiles(files))
    }

    @Test
    fun `a direct AppLog call in any other main file is named`() {
        val files = mainSources()
        val direct = "\nfun leak(message: String) {\n    AppLog.line(message)\n}\n"
        assertEquals(listOf(other, wiring), namingFiles(files + (other to direct)))
        val java = "class Leak { void go(String m) { AppLog.INSTANCE.code(m); } }"
        assertEquals(listOf("app/src/main/Leak.java", wiring), namingFiles(files + ("app/src/main/Leak.java" to java)))
        val aliased = "import app.hudcompanion.hermeslink.log.AppLog as Sink\n"
        assertEquals(listOf("app/src/main/X.kt", wiring), namingFiles(files + ("app/src/main/X.kt" to aliased)))
    }

    @Test
    fun `EnrolEntry hands AppLog over as a bare argument and never calls it`() {
        val lines = code(mainSources().getValue(wiring)).filter { named.containsMatchIn(it) }
        assertEquals(2, lines.size, "import and constructor line expected: $lines")
        assertEquals(emptyList<String>(), lines.filter { usedAsReceiver.containsMatchIn(it) })
        assertTrue(usedAsReceiver.containsMatchIn("this(app, null, AppLog.line(x), EnrolClient(AppLog))"))
        assertTrue(usedAsReceiver.containsMatchIn("val f = AppLog::line"))
    }

    @Test
    fun `AppLog writes with Log i once and takes no throwable`() {
        val body = code(mainSources().getValue(sink)).filterNot { it.startsWith("import ") }
        val calls = body.flatMap { l -> logCall.findAll(l).map { it.value }.toList() }
        assertEquals(listOf("Log.i(TAG, render(text))"), calls)
        assertEquals(emptyList<String>(), body.filter { throwables.containsMatchIn(it) })
        assertEquals(2, body.count { port.containsMatchIn(it) }, "code and line must take one String and call write")
        val extraArgument = "Log.i(TAG, render(text), throwable)"
        assertTrue(logCall.find(extraArgument)?.value != "Log.i(TAG, render(text))", "planted extra argument passed")
        assertTrue(throwables.containsMatchIn("Log.i(TAG, render(text), Throwable())"), "planted throwable passed")
        assertTrue(throwables.containsMatchIn("fun line(text: String, error: Throwable) = write(text)"))
    }
}
