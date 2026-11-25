// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.port.Arm
import app.hudcompanion.glasses.port.GlassesSettings
import app.hudcompanion.glasses.text.link.LinkHint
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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** GS-2: one test per input of [reduceMirror]; each checks the value it sets and the stamp it writes. */
class GlassesMirrorReduceTest {
    private val page = GlassesPicture.textWall("our answer")

    private fun after(vararg inputs: GlassesMirrorInput): GlassesMirror =
        inputs.fold(GlassesMirror()) { mirror, input -> reduceMirror(mirror, input) }

    private val connected = Link(GlassesState.G5_CONNECTED, null, 1)

    @Test
    fun `a new mirror knows nothing`() {
        val m = GlassesMirror()
        listOf(m.link, m.battery, m.charging, m.silent, m.inCase, m.worn, m.displayOn, m.screen, m.ourPage)
            .forEach { assertNull(it) }
        listOf(m.lastPage, m.foreground, m.dashboardOpen, m.lastGesture, m.displayActive, m.displaySource)
            .forEach { assertNull(it) }
        assertEquals(0, m.dashboardToggles)
        assertEquals(emptyList<String>(), m.widgets)
        assertEquals(emptyMap<MirrorField, Long>(), m.updatedAt)
        assertEquals(MirrorAiPhase.IDLE, m.ai.phase)
    }

    @Test
    fun `Link sets the state and the hint`() {
        val m = after(Link(GlassesState.G4_CONNECTING, LinkHint.CLOSE_VENDOR_APP, 7))
        assertEquals(GlassesState.G4_CONNECTING, m.link)
        assertEquals(LinkHint.CLOSE_VENDOR_APP, m.hint)
        assertEquals(7L, m.updatedAt(MirrorField.LINK))
    }

    @Test
    fun `Link that is not connected makes the lens-now fields unknown and keeps the last page and the status`() {
        val up =
            after(
                connected,
                Battery(80, false, 2),
                ScreenTaken(page, 3),
                Foreground(ForegroundType.ENTER, 4),
                DisplayOn(true, 5),
                DashboardOpen(true, 6),
            )
        val down = reduceMirror(up, Link(GlassesState.G6_AWAY, null, 9))
        val lensNow = listOf(down.screen, down.ourPage, down.foreground, down.displayOn, down.dashboardOpen)
        lensNow.forEach { assertNull(it) }
        assertEquals(page, down.lastPage)
        assertEquals(80, down.battery)
        assertEquals(2L, down.updatedAt(MirrorField.BATTERY))
        assertEquals(9L, down.updatedAt(MirrorField.SCREEN))
        assertEquals(9L, down.updatedAt(MirrorField.DISPLAY_ON))
    }

    @Test
    fun `Link that stays connected keeps what the lens shows`() {
        val m = after(connected, ScreenTaken(page, 3), Link(GlassesState.G5L_LOW_BATTERY, null, 4))
        assertEquals(ScreenOwner.OURS, m.screen)
        assertEquals(page, m.ourPage)
    }

    @Test
    fun `ArmReport sets one arm as a whole`() {
        val left = ArmLink(up = true, lastRxWallMs = 100, rssi = -60)
        val m = after(ArmReport(ArmSide.LEFT, left, 5), ArmReport(ArmSide.RIGHT, ArmLink(up = false), 6))
        assertEquals(left, m.arms.left)
        assertEquals(ArmLink(up = false), m.arms.right)
        assertEquals(5L, m.updatedAt(MirrorField.ARM_LEFT))
        assertEquals(6L, m.updatedAt(MirrorField.ARM_RIGHT))
    }

    @Test
    fun `Battery sets level and charging`() {
        val m = after(Battery(42, true, 8))
        assertEquals(42, m.battery)
        assertEquals(true, m.charging)
        assertEquals(8L, m.updatedAt(MirrorField.BATTERY))
        assertEquals(8L, m.updatedAt(MirrorField.CHARGING))
    }

    @Test
    fun `Battery out of range or not reported keeps the last value and its stamp`() {
        val m = after(Battery(42, false, 8), Battery(101, null, 9), Battery(-1, null, 10), Battery(null, null, 11))
        assertEquals(42, m.battery)
        assertEquals(false, m.charging)
        assertEquals(8L, m.updatedAt(MirrorField.BATTERY))
        assertEquals(8L, m.updatedAt(MirrorField.CHARGING))
        assertEquals(0, after(Battery(0, null, 1)).battery)
        assertEquals(100, after(Battery(100, null, 1)).battery)
    }

    @Test
    fun `Silent sets silent mode`() {
        val m = after(Silent(true, 3))
        assertEquals(true, m.silent)
        assertEquals(3L, m.updatedAt(MirrorField.SILENT))
    }

    @Test
    fun `Unread sets the glasses' count with its stamp, a null count makes it unknown again`() {
        val m = after(Unread(4, 5))
        assertEquals(4, m.unread)
        assertEquals(5L, m.updatedAt(MirrorField.UNREAD))
        assertEquals(0, after(Unread(4, 5), Unread(0, 6)).unread)
        val gone = after(Unread(4, 5), Unread(null, 7))
        assertNull(gone.unread)
        assertEquals(7L, gone.updatedAt(MirrorField.UNREAD))
    }

    @Test
    fun `the glasses' settings reports feed the process mirror's count, the link drop's UNKNOWN clears it`() {
        GlassesMirrorProcess.holder.apply(Forgot(0))
        try {
            GlassesControls.publish(GlassesSettings(unread = 3))
            assertEquals(3, GlassesMirrorProcess.holder.mirror.value.unread)
            GlassesControls.publish(GlassesSettings(silent = true, unread = 3)) // the same count again
            assertEquals(3, GlassesMirrorProcess.holder.mirror.value.unread)
            GlassesControls.publish(GlassesSettings.UNKNOWN) // the port's report after a link drop
            assertNull(GlassesMirrorProcess.holder.mirror.value.unread)
        } finally {
            GlassesControls.publish(GlassesSettings.UNKNOWN)
            GlassesMirrorProcess.holder.apply(Forgot(0))
        }
    }

    @Test
    fun `Firmware sets one arm's version`() {
        val m = after(Firmware(ArmSide.LEFT, "2.1.0", 3), Firmware(ArmSide.RIGHT, "2.1.1", 4))
        assertEquals(FirmwareMirror("2.1.0", "2.1.1"), m.firmware)
        assertEquals(3L, m.updatedAt(MirrorField.FIRMWARE_LEFT))
        assertEquals(4L, m.updatedAt(MirrorField.FIRMWARE_RIGHT))
    }

    @Test
    fun `InCase Worn and DisplayOn set only their own field`() {
        val m = after(InCase(true, 3), Worn(false, 4), DisplayOn(true, 5))
        assertEquals(true, m.inCase)
        assertEquals(false, m.worn)
        assertEquals(true, m.displayOn)
        assertEquals(3L, m.updatedAt(MirrorField.IN_CASE))
        assertEquals(4L, m.updatedAt(MirrorField.WORN))
        assertEquals(5L, m.updatedAt(MirrorField.DISPLAY_ON))
    }

    @Test
    fun `ScreenTaken puts our page in front`() {
        val second = GlassesPicture.textWall("second")
        val m = after(connected, ScreenTaken(page, 3), ScreenTaken(second, 4))
        assertEquals(ScreenOwner.OURS, m.screen)
        assertEquals(second, m.ourPage)
        assertEquals(second, m.lastPage)
        assertEquals(4L, m.updatedAt(MirrorField.OUR_PAGE))
    }

    @Test
    fun `ScreenReleased gives the screen to the firmware and drops our page but not the last page`() {
        val m = after(connected, ScreenTaken(page, 3), ScreenReleased(4))
        assertEquals(ScreenOwner.FIRMWARE, m.screen)
        assertNull(m.ourPage)
        assertEquals(page, m.lastPage)
        assertEquals(4L, m.updatedAt(MirrorField.SCREEN))
    }

    @Test
    fun `PageShut by the glasses drops our page`() {
        val m = after(connected, ScreenTaken(page, 3), PageShut(5))
        assertEquals(ScreenOwner.FIRMWARE, m.screen)
        assertNull(m.ourPage)
        assertEquals(page, m.lastPage)
        assertEquals(5L, m.updatedAt(MirrorField.OUR_PAGE))
    }

    @Test
    fun `Foreground keeps the last event with its time`() {
        val m = after(Foreground(ForegroundType.ENTER, 3), Foreground(ForegroundType.ABNORMAL_EXIT, 4))
        assertEquals(ForegroundMirror(ForegroundType.ABNORMAL_EXIT, 4), m.foreground)
        assertEquals(4L, m.updatedAt(MirrorField.FOREGROUND))
    }

    @Test
    fun `DashboardToggle counts and says nothing about open or closed`() {
        val m = after(DashboardToggle(3), DashboardToggle(4), DashboardToggle(5))
        assertEquals(3, m.dashboardToggles)
        assertNull(m.dashboardOpen)
        assertEquals(5L, m.updatedAt(MirrorField.DASHBOARD_TOGGLES))
    }

    @Test
    fun `DashboardOpen sets open or closed`() {
        val m = after(DashboardOpen(true, 3), DashboardOpen(false, 4))
        assertEquals(false, m.dashboardOpen)
        assertEquals(4L, m.updatedAt(MirrorField.DASHBOARD_OPEN))
    }

    @Test
    fun `Gesture keeps the last touch with its arm`() {
        val m = after(Gesture(MirrorGesture.TAP, Arm.TEMPLE_1, 3), Gesture(MirrorGesture.LONG_PRESS, null, 4))
        assertEquals(GestureMirror(MirrorGesture.LONG_PRESS, null, 4), m.lastGesture)
        assertEquals(4L, m.updatedAt(MirrorField.GESTURE))
    }

    @Test
    fun `WidgetsSent replaces the list of widget texts we sent`() {
        val texts = mutableListOf("Wayfinch widget OK")
        val m = after(WidgetsSent(listOf("old", "older"), 2), WidgetsSent(texts, 3))
        texts.add("added later by the caller")
        assertEquals(listOf("Wayfinch widget OK"), m.widgets)
        assertEquals(3L, m.updatedAt(MirrorField.WIDGETS))
        assertEquals(emptyList<String>(), after(WidgetsSent(listOf("a"), 2), WidgetsSent(emptyList(), 3)).widgets)
    }

    @Test
    fun `AiPhase moves the phase and keeps the texts inside a turn`() {
        val m =
            after(
                AiPhase(MirrorAiPhase.LISTENING, 2),
                AiText(AiPart.ASKED, "what time is it", 3),
                AiPhase(MirrorAiPhase.THINKING, 4),
                AiText(AiPart.ANSWER, "noon", 5),
                AiPhase(MirrorAiPhase.ANSWERING, 6),
                AiPhase(MirrorAiPhase.HOLDING, 7),
            )
        assertEquals(AiMirror(MirrorAiPhase.HOLDING, "what time is it", "noon"), m.ai)
        assertEquals(7L, m.updatedAt(MirrorField.AI_PHASE))
        assertEquals(5L, m.updatedAt(MirrorField.AI_TEXT))
    }

    @Test
    fun `AiPhase IDLE and a new LISTENING drop the texts of the turn before`() {
        val turn =
            after(AiPhase(MirrorAiPhase.THINKING, 2), AiText(AiPart.ASKED, "q", 3), AiText(AiPart.ANSWER, "a", 4))
        assertEquals(AiMirror(), reduceMirror(turn, AiPhase(MirrorAiPhase.IDLE, 5)).ai)
        assertEquals(AiMirror(MirrorAiPhase.LISTENING), reduceMirror(turn, AiPhase(MirrorAiPhase.LISTENING, 5)).ai)
        assertEquals(5L, reduceMirror(turn, AiPhase(MirrorAiPhase.IDLE, 5)).updatedAt(MirrorField.AI_TEXT))
    }

    @Test
    fun `AiText sets the question or the answer and is not kept while IDLE`() {
        val m = after(AiPhase(MirrorAiPhase.LISTENING, 2), AiText(AiPart.ASKED, "q", 3), AiText(AiPart.ANSWER, "a", 4))
        assertEquals("q", m.ai.asked)
        assertEquals("a", m.ai.answer)
        val idle = after(AiText(AiPart.ANSWER, "stray", 3))
        assertNull(idle.ai.answer)
        assertNull(idle.updatedAt(MirrorField.AI_TEXT))
    }

    @Test
    fun `Revoked drops every page and the agent text, as dropPages`() {
        val m =
            after(
                connected,
                ScreenTaken(page, 2),
                AiPhase(MirrorAiPhase.ANSWERING, 3),
                AiText(AiPart.ASKED, "q", 4),
                AiText(AiPart.ANSWER, "a", 5),
                Battery(50, false, 6),
                Revoked(9),
            )
        assertNull(m.ourPage)
        assertNull(m.lastPage)
        assertNull(m.ai.asked)
        assertNull(m.ai.answer)
        assertEquals(MirrorAiPhase.ANSWERING, m.ai.phase)
        assertEquals(50, m.battery)
        assertEquals(9L, m.updatedAt(MirrorField.OUR_PAGE))
    }

    @Test
    fun `Forgot keeps nothing of the glasses`() {
        val m =
            after(
                connected,
                Battery(50, true, 2),
                Firmware(ArmSide.LEFT, "1", 3),
                ScreenTaken(page, 4),
                WidgetsSent(listOf("Wayfinch widget OK"), 5),
                DashboardToggle(6),
                Forgot(9),
            )
        assertEquals(GlassesMirror(), m)
    }
}
