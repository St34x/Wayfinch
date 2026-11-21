// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.enroll.EnrolEntry
import app.hudcompanion.hermeslink.enroll.LinkLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Every line the owner and the stores wrote, recorded. */
private class RecordingLog : LinkLog {
    val lines = CopyOnWriteArrayList<String>()

    override fun code(code: String) {
        lines += "code:$code"
    }

    override fun line(text: String) {
        lines += text
    }
}

/**
 * T1.339 on the emulator, over the real stores of this app (nothing enrolled, no server): the owner of the process
 * hands out no link before enrolment (A3), refuses the main thread before it reads anything (A9), refuses a
 * debuggable build (R4), is one instance per process (A5) and writes only its fixed tokens (A11, R6). The paths that
 * need an enrolled identity (A4 revoked flag over the real link, A6 client-auth leaf, A10 marker on disk) are not here.
 */
@RunWith(AndroidJUnit4::class)
class LinkEntryInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val tokens =
        Regex(
            "^link owner: (built|none reason=(not_enrolled|revoked|unreadable|debuggable)" +
                "|dropped reason=revoked)$",
        )

    private fun entry(
        log: LinkLog,
        debuggable: Boolean,
    ) = LinkEntry(context, EnrolEntry.get(context), LinkEntry.Seams(log, LinkTiming(), debuggable))

    @Test
    fun nothingEnrolledGivesNoLinkAndBuildsNone() {
        assertFalse("precondition: this app holds no enrolment", EnrolEntry.get(context).enrolled())
        val log = RecordingLog()
        val before = LinkEntry.builds.get()
        val owner = entry(log, debuggable = false)
        assertNull(owner.link())
        assertNull("a null is not cached, asked again", owner.link())
        assertEquals(before, LinkEntry.builds.get())
        assertTrue(log.lines.toString(), log.lines.contains("link owner: none reason=not_enrolled"))
    }

    @Test
    fun theMainThreadIsRefusedBeforeAnythingIsRead() {
        val log = RecordingLog()
        val owner = entry(log, debuggable = false)
        var thrown: Throwable? = null
        instrumentation.runOnMainSync { thrown = runCatching { owner.link() }.exceptionOrNull() }
        assertTrue(thrown.toString(), thrown is IllegalStateException)
        assertTrue("no owner line before the refusal: ${log.lines}", log.lines.none { it.startsWith("link owner") })
    }

    @Test
    fun aDebuggableBuildGivesNoLink() {
        val log = RecordingLog()
        val before = LinkEntry.builds.get()
        assertNull(entry(log, debuggable = true).link())
        assertEquals(before, LinkEntry.builds.get())
        assertTrue(log.lines.toString(), log.lines.contains("link owner: none reason=debuggable"))
    }

    @Test
    fun ownerLinesAreFixedTokensOnly() {
        val log = RecordingLog()
        entry(log, debuggable = false).link()
        entry(log, debuggable = true).link()
        val owned = log.lines.filter { it.startsWith("link owner") }
        assertTrue(owned.isNotEmpty())
        owned.forEach { assertTrue(it, tokens.matches(it)) }
    }

    @Test
    fun eightThreadsGetOneOwnerForTheProcess() {
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            val got = pool.invokeAll(List(THREADS) { Callable { LinkEntry.get(context) } }, TIMEOUT_S, TimeUnit.SECONDS)
            val owners = got.map { it.get() }
            owners.forEach { assertSame(owners.first(), it) }
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object {
        const val THREADS = 8
        const val TIMEOUT_S = 30L
    }
}
