// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver.sgcs

import app.hudcompanion.g2driver.G2Structure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Source checks of the notification session re-arm (hunks N1 and N2; `G2` cannot run on the JVM): a send into a
 * dead session (job not active, queue closed or null) restarts the session first, and a session that ended by itself
 * keeps its queue and reports the items still waiting as `session_dead`.
 */
class NotificationSessionRearmSourceTest {
    private val g2 = G2Structure.source

    private fun body(
        start: String,
        end: String,
    ): String = g2.substring(g2.indexOf(start), g2.indexOf(end, g2.indexOf(start)))

    private val send = body("override fun sendPhoneNotification(", "private fun reportNotification(")
    private val session =
        body("private fun restartNotificationSession()", "private suspend fun sendNotificationControls(")

    @Test
    fun `a send into a session whose job is not active restarts the session before it queues the item`() {
        val rearm =
            "(notificationQueue?.takeIf { notificationJob?.isActive == true } ?: run { restartNotificationSession(); " +
                "notificationQueue })?.trySend(notification)?.isSuccess != true"
        assertTrue(rearm in send, send)
        assertEquals(1, Regex("""trySend\(""").findAll(send).count())
        assertTrue("notificationQueue?.trySend(notification)" !in send, "the old send into a closed queue is back")
    }

    @Test
    fun `the queue is closed only when a newer session replaced it, else waiting items are session_dead`() {
        val finally = session.substringAfter("} finally {")
        assertTrue("val dead = epoch == notificationEpoch; if (!dead) queue.close()" in finally, finally)
        assertEquals(1, Regex("""queue\.close\(\)""").findAll(finally).count())
        val report =
            "reportNotification(value, if (dead) \"failed\" else \"cancelled\", " +
                "if (dead) \"session_dead\" else \"session_changed\")"
        assertTrue(report in finally, finally)
    }

    @Test
    fun `a stop still closes and forgets the queue`() {
        val stop = body("private fun stopNotificationSession(", "private fun restartNotificationSession()")
        assertTrue("queue.close()" in stop && "notificationQueue = null" in stop, stop)
    }
}
