// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.conversation.NativeAiPhase
import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.state.GlassesMirrorInput.AiPhase
import app.hudcompanion.state.GlassesMirrorInput.AiText
import app.hudcompanion.state.GlassesMirrorInput.ArmReport
import app.hudcompanion.state.GlassesMirrorInput.Battery
import app.hudcompanion.state.GlassesMirrorInput.DashboardOpen
import app.hudcompanion.state.GlassesMirrorInput.DashboardToggle
import app.hudcompanion.state.GlassesMirrorInput.DisplayOn
import app.hudcompanion.state.GlassesMirrorInput.Firmware
import app.hudcompanion.state.GlassesMirrorInput.Foreground
import app.hudcompanion.state.GlassesMirrorInput.Forgot
import app.hudcompanion.state.GlassesMirrorInput.Gesture
import app.hudcompanion.state.GlassesMirrorInput.InCase
import app.hudcompanion.state.GlassesMirrorInput.Link
import app.hudcompanion.state.GlassesMirrorInput.PageShut
import app.hudcompanion.state.GlassesMirrorInput.Revoked
import app.hudcompanion.state.GlassesMirrorInput.ScreenReleased
import app.hudcompanion.state.GlassesMirrorInput.ScreenTaken
import app.hudcompanion.state.GlassesMirrorInput.Silent
import app.hudcompanion.state.GlassesMirrorInput.Unread
import app.hudcompanion.state.GlassesMirrorInput.WidgetsSent
import app.hudcompanion.state.GlassesMirrorInput.Worn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private typealias Reducer = (GlassesMirror, GlassesMirrorInput) -> GlassesMirror

/**
 * GS-2: the derived fields ([GlassesMirror.displayActive], [GlassesMirror.displaySource]), the holder, the
 * redaction, and the rules every input keeps (no guess, revoke and link loss drop pages), each with a planted
 * negative the same oracle must reject.
 */
class GlassesMirrorDerivedTest {
    private val page = GlassesPicture.textWall("secret answer text")
    private val up = GlassesMirror(link = GlassesState.G5_CONNECTED)

    /** One sample of every input class (the coverage test below checks none is missing). */
    private val samples: List<GlassesMirrorInput> =
        listOf(
            Link(GlassesState.G5_CONNECTED, null, 1),
            ArmReport(ArmSide.LEFT, ArmLink(up = true), 1),
            Battery(50, false, 1),
            Silent(true, 1),
            Firmware(ArmSide.RIGHT, "1.0", 1),
            InCase(true, 1),
            Unread(3, 1),
            Worn(true, 1),
            DisplayOn(true, 1),
            ScreenTaken(page, 1),
            ScreenReleased(1),
            PageShut(1),
            Foreground(ForegroundType.ENTER, 1),
            DashboardToggle(1),
            DashboardOpen(true, 1),
            Gesture(MirrorGesture.DOUBLE_TAP, Arm.RING, 1),
            WidgetsSent(listOf("Wayfinch widget OK"), 1),
            AiPhase(MirrorAiPhase.LISTENING, 1),
            AiText(AiPart.ANSWER, "secret answer text", 1),
            Revoked(1),
            Forgot(1),
        )

    private fun reading(m: GlassesMirror) = m.displayActive to m.displaySource

    @Test
    fun `displayActive by its rule rows`() {
        val rows =
            listOf(
                up.copy(displayOn = false, screen = ScreenOwner.OURS) to (false to DisplaySource.DISPLAY_FRAME),
                GlassesMirror(displayOn = true) to (true to DisplaySource.DISPLAY_FRAME),
                GlassesMirror(screen = ScreenOwner.OURS) to (null to null),
                up.copy(link = GlassesState.G6_AWAY, ai = AiMirror(MirrorAiPhase.ANSWERING)) to (null to null),
                up.copy(worn = false, ai = AiMirror(MirrorAiPhase.ANSWERING)) to (false to DisplaySource.NOT_WORN),
                up.copy(ai = AiMirror(MirrorAiPhase.LISTENING)) to (true to DisplaySource.AI_WINDOW),
                up.copy(screen = ScreenOwner.OURS) to (true to DisplaySource.OUR_PAGE),
                up.copy(foreground = ForegroundMirror(ForegroundType.ENTER, 1)) to
                    (true to DisplaySource.FOREGROUND_ENTER),
                up.copy(dashboardOpen = true) to (true to DisplaySource.DASHBOARD_OPEN),
            )
        rows.forEach { (mirror, expected) -> assertEquals(expected, reading(mirror), "$mirror") }
        val sources = rows.mapNotNull { it.second.second }.toSet()
        assertEquals(DisplaySource.entries.toSet(), sources, "every source has a row")
    }

    @Test
    fun `displayActive stays unknown when no fact proves the display`() {
        val unknown =
            listOf(
                up,
                up.copy(screen = ScreenOwner.FIRMWARE),
                up.copy(foreground = ForegroundMirror(ForegroundType.EXIT, 1)),
                up.copy(foreground = ForegroundMirror(ForegroundType.ENTER, 1), screen = ScreenOwner.FIRMWARE),
                up.copy(dashboardOpen = false),
                up.copy(dashboardToggles = 3),
                up.copy(worn = true, inCase = false),
            )
        unknown.forEach { assertEquals(null to null, reading(it), "$it") }
    }

    @Test
    fun `displayActive through the reducer follows our page and the AI window`() {
        val steps =
            listOf(
                Link(GlassesState.G5_CONNECTED, null, 1) to null,
                ScreenTaken(page, 2) to DisplaySource.OUR_PAGE,
                ScreenReleased(3) to null,
                AiPhase(MirrorAiPhase.LISTENING, 4) to DisplaySource.AI_WINDOW,
                AiPhase(MirrorAiPhase.IDLE, 5) to null,
                ScreenTaken(page, 6) to DisplaySource.OUR_PAGE,
                Link(GlassesState.G6_AWAY, null, 7) to null,
            )
        steps.fold(GlassesMirror()) { mirror, (input, source) ->
            reduceMirror(mirror, input).also {
                assertEquals(source, it.displaySource, "$input")
                assertEquals(source?.let { true }, it.displayActive, "$input")
            }
        }
    }

    @Test
    fun `every input class has a sample`() {
        val root = GlassesMirrorInput::class.java
        val classes = root.declaredClasses.filter { !it.isInterface && root.isAssignableFrom(it) }.toSet()
        assertEquals(classes, samples.map { it.javaClass }.toSet())
    }

    @Test
    fun `the AI phases are the conversation session's phases by name`() {
        assertEquals(NativeAiPhase.entries.map { it.name }, MirrorAiPhase.entries.map { it.name })
    }

    @Test
    fun `the holder is one state flow and applies inputs atomically`() {
        val holder = GlassesMirrorHolder()
        assertEquals(GlassesMirror(), holder.mirror.value)
        holder.apply(Battery(33, null, 4))
        assertEquals(33, holder.mirror.value.battery)
        val threads = (1..THREADS).map { Thread { repeat(PER_THREAD) { holder.apply(DashboardToggle(5)) } } }
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        assertEquals(THREADS * PER_THREAD, holder.mirror.value.dashboardToggles)
    }

    @Test
    fun `no agent text in toString`() {
        val m = reduceMirror(up.copy(ai = AiMirror(MirrorAiPhase.ANSWERING)), AiText(AiPart.ANSWER, SECRET, 2))
        val withPage = reduceMirror(m, ScreenTaken(page, 3))
        assertTrue(leaksNoText(withPage.toString()))
        assertTrue(leaksNoText(AiText(AiPart.ASKED, SECRET, 1).toString()))
        assertTrue(withPage.toString().contains("answer=${SECRET.length}"))
    }

    // Oracles: each returns true when the rule holds; the real code must pass, the planted negatives must fail.

    private fun guessFree(reduce: Reducer): Boolean {
        val plain = samples.filterNot { it is InCase || it is Worn || it is DisplayOn || it is DashboardOpen }
        return plain.all { input ->
            val m = reduce(up, input)
            m.inCase == null && m.worn == null && m.displayOn == null && m.dashboardOpen == null
        }
    }

    private fun revokeDropsText(reduce: Reducer): Boolean {
        val turn =
            listOf(ScreenTaken(page, 1), AiPhase(MirrorAiPhase.ANSWERING, 2), AiText(AiPart.ANSWER, SECRET, 3))
        val m = reduce(turn.fold(up, reduce), Revoked(4))
        return m.ourPage == null && m.lastPage == null && m.ai.asked == null && m.ai.answer == null
    }

    private fun linkLossClearsLens(reduce: Reducer): Boolean {
        val shown = listOf(ScreenTaken(page, 1), Foreground(ForegroundType.ENTER, 2)).fold(up, reduce)
        val m = reduce(shown, Link(GlassesState.G6_AWAY, null, 3))
        return m.ourPage == null && m.screen == null && m.foreground == null && m.lastPage == page
    }

    private fun toggleProvesNothing(derive: (GlassesMirror) -> Boolean?): Boolean =
        (0..4).all { derive(up.copy(dashboardToggles = it)) == null }

    private fun leaksNoText(text: String): Boolean = !text.contains(SECRET) && !text.contains("secret answer")

    @Test
    fun `the oracles pass for the real reducer and the real derivation`() {
        assertTrue(guessFree(::reduceMirror))
        assertTrue(revokeDropsText(::reduceMirror))
        assertTrue(linkLossClearsLens(::reduceMirror))
        assertTrue(toggleProvesNothing { it.displayActive })
    }

    @Test
    fun `planted negatives a guessed display, a revoke that keeps text, a link loss that keeps the page`() {
        val guesses: Reducer = { m, i ->
            reduceMirror(m, i).let { if (i is ScreenTaken) it.copy(displayOn = true) else it }
        }
        val keepsText: Reducer = { m, i -> if (i is Revoked) m else reduceMirror(m, i) }
        val keepsPage: Reducer = { m, i -> if (i is Link) m.copy(link = i.state) else reduceMirror(m, i) }
        assertFalse(guessFree(guesses))
        assertFalse(revokeDropsText(keepsText))
        assertFalse(linkLossClearsLens(keepsPage))
    }

    @Test
    fun `planted negatives a toggle parity read as open, and a default toString`() {
        val parity: (GlassesMirror) -> Boolean? = { if (it.dashboardToggles % 2 == 1) true else it.displayActive }
        assertFalse(toggleProvesNothing(parity))

        data class DefaultAi(
            val answer: String,
        )
        assertFalse(leaksNoText(DefaultAi(SECRET).toString()))
    }

    private companion object {
        const val SECRET = "the agent said 42"
        const val THREADS = 8
        const val PER_THREAD = 500
    }
}
