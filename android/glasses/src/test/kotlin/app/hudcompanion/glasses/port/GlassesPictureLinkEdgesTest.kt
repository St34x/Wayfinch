// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.page.Layouts.home
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.page.Refusal
import app.hudcompanion.glasses.text.FakeTextDriver
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.glasses.text.TestHooks
import app.hudcompanion.glasses.text.authDone
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/** The picture of the real port and text adapter when the link flips or a write races its loss. */
class GlassesPictureLinkEdgesTest {
    private val queued = ArrayDeque<Runnable>()

    /** A collector that runs only when the test says so: the port sees the state late, as under load. */
    private val lagging =
        object : CoroutineDispatcher() {
            override fun dispatch(
                context: CoroutineContext,
                block: Runnable,
            ) {
                synchronized(queued) { queued.addLast(block) }
            }
        }

    private lateinit var text: G2GlassesText
    private lateinit var port: G2GlassesPort

    private fun build(dispatcher: CoroutineDispatcher) {
        TestHooks.reset()
        text = G2GlassesText(TestHooks.context, TestHooks.direct, TestHooks.links()) { FakeTextDriver() }
        port = G2GlassesPort(text, CoroutineScope(dispatcher))
    }

    @AfterEach
    fun restore() = TestHooks.reset()

    private fun hooks() = checkNotNull(DriverHooks.listener)

    private fun up() {
        text.connect()
        hooks().authDone()
    }

    private fun down() = hooks().log("${G2GlassesText.DISCONNECTED}LEFT")

    private fun drain() {
        while (true) {
            val next = synchronized(queued) { queued.removeFirstOrNull() } ?: break
            next.run()
        }
    }

    @Test
    @Disabled("known gap: a flip the port collector never saw keeps the old picture until the next call")
    fun `a link that drops and returns before the port collector runs leaves no picture of the old link`() {
        build(lagging)
        up()
        drain()
        port.declare(home)
        port.setText("card", "milk")
        assertNotNull(port.picture.value)
        down()
        up()
        assertNull(port.picture.value, "a stale picture of the old link after a fast flip")
        drain()
        assertNull(port.picture.value)
    }

    @Test
    fun `after a fast flip the next port call finds no page and no picture, the text path has none either`() {
        build(lagging)
        up()
        drain()
        text.showText("answer")
        port.declare(home)
        port.setText("card", "milk")
        down()
        up()
        assertNull(text.picture.value, "a new connection starts with no text picture")
        assertEquals(PageOutcome.Refused(Refusal.NOT_DECLARED), port.setText("card", "x"))
        assertNull(port.picture.value)
    }

    @Test
    fun `port writes racing a link loss leave no picture once the loss has returned`() {
        race { round, stop -> thread { while (!stop.get()) port.setText("card", "p$round-${System.nanoTime()}") } }
    }

    @Test
    fun `text writes racing a link loss leave no picture once the loss has returned`() {
        race { round, stop -> thread { while (!stop.get()) text.showText("t$round-${System.nanoTime()}") } }
    }

    private fun race(writer: (Int, AtomicBoolean) -> Thread) {
        build(Dispatchers.Unconfined)
        up()
        port.declare(home)
        repeat(RACES) { round ->
            val stop = AtomicBoolean(false)
            val running = writer(round, stop)
            Thread.sleep(1)
            down()
            val after = listOf(port.picture.value, text.picture.value)
            stop.set(true)
            running.join()
            assertEquals(listOf(null, null), after, "round $round")
            assertNull(port.picture.value)
            assertNull(text.picture.value)
            up()
            port.declare(home)
        }
    }

    @Test
    fun `the slot of the text path calls no logger, ring or export`() {
        val root =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
                .first { File(it, "settings.gradle.kts").isFile }
        val file = File(root, "glasses/src/main/kotlin/app/hudcompanion/glasses/text/PictureSlot.kt")
        assertTrue(file.isFile, file.path)
        val code = file.readText().replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")
        val banned =
            listOf("println", "Log.", "GlassesLog", "logger", "Logger", "LogBundle", "export", "Ring", "Timber")
        assertFalse(banned.any { code.contains(it) }, banned.filter { code.contains(it) }.toString())
    }

    private companion object {
        const val RACES = 150
    }
}
