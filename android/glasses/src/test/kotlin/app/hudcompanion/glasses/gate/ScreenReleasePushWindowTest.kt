// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The widget push window of the screen latch (spec widget-v1 section 6): with the latch released the page heartbeat
 * `0xE0:12` passes only while the window is open; page create, image, text and rebuild stay held throughout; the
 * latch's watcher hears every take and release.
 */
class ScreenReleasePushWindowTest {
    private val guard = FrameGuard()

    private fun passes(
        screen: ScreenRelease,
        command: Int,
    ): Boolean {
        val payload = byteArrayOf(0x08, command.toByte(), 0x10, 0x00)
        return screen.narrow(guard.decide(HUB, payload), HUB, payload).allowed
    }

    @Test
    fun `released with no push window, every page heartbeat is held`() {
        val screen = ScreenRelease()
        repeat(3) { assertFalse(passes(screen, HEARTBEAT)) }
        assertFalse(screen.isPushWindowOpen)
        assertEquals(3, screen.heldFrames)
    }

    @Test
    fun `during the push window the heartbeat passes, page frames stay held, after it the heartbeat is held again`() {
        val screen = ScreenRelease()
        screen.openPushWindow()
        assertTrue(screen.isReleased && screen.isPushWindowOpen)
        assertTrue(passes(screen, HEARTBEAT), "0xE0:12 in the push window")
        for (command in listOf(0, 3, 5, 7)) assertFalse(passes(screen, command), "0xE0:$command in the push window")
        assertTrue(passes(screen, SHUTDOWN), "the shutdown frame always passes")
        screen.closePushWindow()
        assertFalse(passes(screen, HEARTBEAT), "0xE0:12 after the push window")
        for (command in listOf(0, 3, 5, 7)) assertFalse(passes(screen, command), "0xE0:$command after the push window")
    }

    @Test
    fun `the push window never admits a row the guard denies`() {
        val screen = ScreenRelease()
        screen.openPushWindow()
        val imu = byteArrayOf(0x08, 0x13, 0x10, 0x00)
        assertFalse(screen.narrow(guard.decide(HUB, imu), HUB, imu).allowed, "IMU control")
        val heartbeatOnTheWrongService = byteArrayOf(0x08, HEARTBEAT.toByte(), 0x10, 0x00)
        assertFalse(guard.decide(0x0D, heartbeatOnTheWrongService).allowed)
    }

    @Test
    fun `the watcher hears every take and release`() {
        val heard = mutableListOf<Boolean>()
        val screen = ScreenRelease { heard += it }
        screen.take()
        screen.take()
        screen.release()
        screen.release()
        assertEquals(listOf(false, false, true, true), heard)
    }

    private companion object {
        const val HUB = 0xE0
        const val HEARTBEAT = 12
        const val SHUTDOWN = 9
    }
}
