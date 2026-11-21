// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.441 / T1.451: the screen latch over the real [FrameGuard]. */
class ScreenReleaseTest {
    private val guard = FrameGuard()

    private fun decide(
        screen: ScreenRelease,
        service: Int,
        command: Int,
    ): GuardDecision {
        val payload = byteArrayOf(FIELD_ONE, command.toByte(), 0x10, 0x01)
        return screen.narrow(guard.decide(service, payload), service, payload)
    }

    @Test
    fun `a new latch is released - no page create and no page heartbeat before our first page`() {
        val screen = ScreenRelease()
        assertTrue(screen.isReleased)
        listOf(0, 3, 5, 7, 12).forEach { assertFalse(decide(screen, HUB, it).allowed, "cmd $it at connect") }
        assertEquals(5, screen.heldFrames)
        assertTrue(decide(screen, AUTH, 14).allowed, "the base heartbeat keeps the link")
    }

    @Test
    fun `a taken screen passes every hub row the guard allows`() {
        val screen = ScreenRelease()
        screen.take()
        listOf(0, 7, 9, 12).forEach { assertTrue(decide(screen, HUB, it).allowed, "cmd $it") }
        assertFalse(screen.isReleased)
    }

    @Test
    fun `a released screen holds the heartbeat and every page frame, the shutdown passes`() {
        val screen = ScreenRelease()
        screen.take()
        screen.release()
        listOf(0, 3, 5, 7, 12).forEach { cmd ->
            val d = decide(screen, HUB, cmd)
            assertFalse(d.allowed, "cmd $cmd")
            assertEquals("DENY svc=0xE0 cmd=$cmd bytes=4 reason=released", d.line)
        }
        assertTrue(decide(screen, HUB, 9).allowed, "the shutdown frame always passes")
        assertTrue(decide(screen, AUTH, 14).allowed, "the base heartbeat keeps the link")
        assertEquals(5, screen.heldFrames)
    }

    @Test
    fun `vendor settings writes stay denied whether the screen is taken or released`() {
        val vendor = listOf(DASHBOARD to 1, DASHBOARD to 2, NATIVE_AI to 1, UI_QUERY to 2, ONBOARDING to 1, HUB to 19)
        val screen = ScreenRelease()
        repeat(2) {
            vendor.forEach { (svc, cmd) -> assertFalse(decide(screen, svc, cmd).allowed, "svc $svc cmd $cmd") }
            screen.take()
        }
    }

    private companion object {
        const val FIELD_ONE: Byte = 0x08
        const val HUB = 0xE0
        const val AUTH = 0x80
        const val DASHBOARD = 0x01 // dashboard settings
        const val NATIVE_AI = 0x07 // "Hey Even" off
        const val UI_QUERY = 0x0C // the driver's 0x0C init frame
        const val ONBOARDING = 0x10
    }
}
