// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** SPEECH-RESILIENCE G1: the ping clock of one stream. */
class StreamPulseTest {
    @Test
    fun `a ping is due one interval after the stream opened, numbered from 1, one at a time`() {
        val pulse = StreamPulse(5_000, openedAt = 1_000)
        assertNull(pulse.nextPing(5_999))
        assertEquals(1, pulse.nextPing(6_000))
        assertNull(pulse.nextPing(11_000), "the next waits for the answer to the last")
        pulse.heard()
        assertNull(pulse.nextPing(10_999))
        assertEquals(2, pulse.nextPing(11_000))
    }

    @Test
    fun `a ping nobody answered is late when the next one is due, any frame answers it`() {
        val pulse = StreamPulse(5_000, openedAt = 0)
        assertFalse(pulse.late(5_000), "no ping sent yet")
        assertEquals(1, pulse.nextPing(5_000))
        assertFalse(pulse.late(9_999))
        assertTrue(pulse.late(10_000))
        pulse.heard()
        assertFalse(pulse.late(10_000), "a frame, a pong or tokens, shows the socket alive")
    }

    @Test
    fun `the interval 0 is off, never a ping and never late`() {
        val pulse = StreamPulse(0, openedAt = 0)
        assertNull(pulse.nextPing(1_000_000))
        assertFalse(pulse.late(1_000_000))
    }
}
