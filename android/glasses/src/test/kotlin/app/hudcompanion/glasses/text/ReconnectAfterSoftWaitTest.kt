// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.g2driver.DriverHooks
import app.hudcompanion.glasses.text.link.LinkStep
import app.hudcompanion.glasses.text.link.LinkTimer
import app.hudcompanion.glasses.text.log.GlassesLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The adapter replays the driver lines of the operator's APK 5158 log ([CaseDockLog]): a link made through the 6 s
 * auth soft wait, the right arm's drop at docking, a failed reconnect and the reconnect whose auth answers came before
 * the READY line. That reconnect must go CONNECTED (in APK 5158 it stayed CONNECTING for 48 min), every state change
 * is one log line, and the "Close the Even app" hint of the soft wait goes at the next connect start.
 */
class ReconnectAfterSoftWaitTest {
    private val timer = ManualTimer()

    init {
        TestHooks.reset() // the process-wide hooks of a fresh JVM for every test (each test gets a new instance)
    }

    private fun adapter(): G2GlassesText {
        val links =
            Links(
                MemoryPins(),
                GlassesLog { TestHooks.logLines += it },
                timer = timer,
                clock = { timer.now },
                widgetTimer = LinkTimer { _, _ -> {} },
            )
        return G2GlassesText(TestHooks.context, TestHooks.direct, links) { FakeTextDriver() }
    }

    private fun listener() = checkNotNull(DriverHooks.listener)

    /**
     * Each line as the real driver gives it: its `connectById` line comes from the adapter's connect, a `Disconnected`
     * line is followed by the typed arm drop (status from the `gatt-state` line before it), and the "Both sides
     * authenticated" line by the typed auth event, after which [atAuth] runs.
     */
    private fun play(
        glasses: G2GlassesText,
        lines: List<String>,
        atAuth: () -> Unit = {},
    ) {
        var status = 0
        for (line in lines) {
            if (line == CONNECT) glasses.connect()
            listener().log(line)
            GATT_DOWN.find(line)?.let { status = it.groupValues[1].toInt() }
            DROP.find(line)?.let { listener().armDropped(it.groupValues[1], status) }
            if (line.startsWith(BOTH_AUTHENTICATED)) {
                listener().linkAuthenticated()
                atAuth()
            }
        }
    }

    /** The first link of the replay, made CONNECTED by the soft wait as at 12:18 in the log. */
    private fun softWaitLink(glasses: G2GlassesText) {
        play(glasses, CaseDockLog.softWaitLink)
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value, "no auth answer of both arms yet")
        timer.advance(LinkStep.AUTH.limitMs)
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value, "the 6 s soft wait goes on as ready")
        assertTrue(AdapterLines.AUTH_UNACKED in TestHooks.logLines)
    }

    @Test
    fun `the logged reconnect after a soft-wait link and an arm drop ends CONNECTED with a new link counted`() {
        val glasses = adapter()
        softWaitLink(glasses)
        assertEquals(1, glasses.linkNumber.get())
        play(glasses, CaseDockLog.rightArmDrop)
        assertEquals(GlassesTextState.DISCONNECTED, glasses.state.value, "the failed reconnect (status 133)")
        var atAuth: GlassesTextState? = null
        play(glasses, CaseDockLog.reconnect) { atAuth = glasses.state.value }
        assertEquals(GlassesTextState.CONNECTED, atAuth, "CONNECTED when both arms answered auth, not at READY")
        assertEquals(2, glasses.linkNumber.get(), "the reconnect is a new link: its pages start again")
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value, "and still CONNECTED after the READY line")
        timer.advance(48 * 60_000L)
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value)
    }

    @Test
    fun `a READY line after both arms' auth answers ends a CONNECTING whose link was counted already`() {
        val glasses = adapter()
        play(glasses, CaseDockLog.reconnect.takeWhile { !it.startsWith(BOTH_AUTHENTICATED) })
        stateOf(glasses).countLink() // a count left set by an older path: the auth event alone cannot go CONNECTED
        listener().log(BOTH_AUTHENTICATED)
        listener().linkAuthenticated()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value, "the planted stale count holds the auth back")
        play(glasses, CaseDockLog.reconnect.dropWhile { !it.startsWith(BOTH_AUTHENTICATED) }.drop(1))
        assertEquals(GlassesTextState.CONNECTED, glasses.state.value, "authenticated + READY + CONNECTING: CONNECTED")
        assertEquals(1, glasses.linkNumber.get())
    }

    @Test
    fun `the soft wait link shows no close-the-Even-app hint, before or after the next connect starts`() {
        val glasses = adapter()
        softWaitLink(glasses)
        assertEquals(null, glasses.hint.value, "the soft wait sets no hint (only a refusal does)")
        play(glasses, CaseDockLog.rightArmDrop.take(2))
        assertEquals(null, glasses.hint.value, "a drop alone sets none")
        glasses.connect()
        assertEquals(GlassesTextState.CONNECTING, glasses.state.value)
        assertEquals(null, glasses.hint.value, "and the new attempt starts with none")
    }

    @Test
    fun `every state change of the replay is one log line with the two state names and nothing else`() {
        val glasses = adapter()
        softWaitLink(glasses)
        play(glasses, CaseDockLog.rightArmDrop)
        play(glasses, CaseDockLog.reconnect)
        val states = TestHooks.logLines.filter { it.startsWith(STATE_LINE) }
        val expected =
            listOf(
                "DISCONNECTED -> CONNECTING",
                "CONNECTING -> CONNECTED",
                "CONNECTED -> DISCONNECTED",
                "DISCONNECTED -> CONNECTING",
                "CONNECTING -> DISCONNECTED",
                "DISCONNECTED -> CONNECTING",
                "CONNECTING -> CONNECTED",
            ).map { STATE_LINE + it }
        assertEquals(expected, states)
    }

    private fun stateOf(glasses: G2GlassesText): AdapterState =
        G2GlassesText::class.java
            .getDeclaredField("mutableState")
            .apply { isAccessible = true }
            .get(glasses) as AdapterState

    private companion object {
        private const val CONNECT = "G2: connectById(bonded)"
        private const val BOTH_AUTHENTICATED = "G2: Both sides authenticated"
        private const val STATE_LINE = "glasses: state "
        private val GATT_DOWN = Regex("""^G2: gatt-state (?:LEFT|RIGHT) status=(\d+) newState=0$""")
        private val DROP = Regex("""^G2: Disconnected (LEFT|RIGHT)$""")
    }
}
