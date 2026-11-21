// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1.345 (design 8.3) on a fake clock: no post for an unchanged text, battery changes at most once a minute. */
class NotificationLimiterTest {
    private val timer = ManualTimer()
    private val posts = mutableListOf<String>()
    private val limiter = NotificationLimiter({ timer.now }, timer) { posts += it }

    @Test
    fun `an unchanged text is never posted again`() {
        limiter.shown("G2: 50%", true)
        repeat(5) { limiter.offer("G2: 50%", true) }
        timer.advance(10 * MINUTE)
        assertEquals(emptyList<String>(), posts)
    }

    @Test
    fun `a battery change inside the minute is held and posted at its end, the latest value winning`() {
        limiter.shown("G2: 50%", true)
        timer.advance(10_000)
        limiter.offer("G2: 49%", true)
        timer.advance(10_000)
        limiter.offer("G2: 48%", true)
        assertEquals(emptyList<String>(), posts, "nothing inside the minute")
        timer.advance(MINUTE - 20_001)
        assertEquals(emptyList<String>(), posts, "one millisecond early")
        timer.advance(1)
        assertEquals(listOf("G2: 48%"), posts)
        assertEquals(0, timer.armed, "no timer left")
    }

    @Test
    fun `a change after the minute is posted at once`() {
        limiter.shown("G2: 50%", true)
        timer.advance(MINUTE)
        limiter.offer("G2: 49%", true)
        assertEquals(listOf("G2: 49%"), posts)
    }

    @Test
    fun `a connected or not connected change is posted at once, inside the minute`() {
        limiter.shown("G2: 50%", true)
        timer.advance(1_000)
        limiter.offer("G2: —", false)
        assertEquals(listOf("G2: —"), posts)
        timer.advance(1_000)
        limiter.offer("G2: 50%", true)
        assertEquals(listOf("G2: —", "G2: 50%"), posts)
    }

    @Test
    fun `a connected change drops a held battery value`() {
        limiter.shown("G2: 50%", true)
        limiter.offer("G2: 49%", true)
        limiter.offer("G2: —", false)
        timer.advance(10 * MINUTE)
        assertEquals(listOf("G2: —"), posts, "the held 49% must not follow the not connected post")
    }

    @Test
    fun `a value that returns to the posted one cancels the held post`() {
        limiter.shown("G2: 50%", true)
        limiter.offer("G2: 49%", true)
        limiter.offer("G2: 50%", true)
        assertEquals(0, timer.armed)
        timer.advance(10 * MINUTE)
        assertEquals(emptyList<String>(), posts)
    }

    @Test
    fun `the first offer posts and cancel leaves no timer`() {
        limiter.offer("G2: —", false)
        assertEquals(listOf("G2: —"), posts)
        limiter.offer("G2: 40%", false)
        assertTrue(timer.armed == 1)
        limiter.cancel()
        timer.advance(10 * MINUTE)
        assertEquals(listOf("G2: —"), posts)
    }

    @Test
    fun `spec B-22 a link-state change inside the minute is posted at once, its battery change is not`() {
        val up = "up" to null
        val retry = "down" to 6
        limiter.shown("Connected · G2: 50%", up)
        timer.advance(10_000)
        limiter.offer("Reconnecting in 6 s", retry)
        assertEquals(listOf("Reconnecting in 6 s"), posts, "a state change goes out at once")
        timer.advance(1_000)
        limiter.offer("Reconnecting in 10 s", "down" to 10)
        assertEquals(2, posts.size, "a new wait is a new state")
        limiter.offer("Reconnecting in 10 s", "down" to 10)
        assertEquals(2, posts.size, "planted repeat: an unchanged state and text is not posted")
        limiter.offer("Connected · G2: 50%", up)
        limiter.offer("Connected · G2: 49%", up)
        assertEquals(3, posts.size, "back up at once, the battery change is held for the minute")
        timer.advance(MINUTE)
        assertEquals("Connected · G2: 49%", posts.last())
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
