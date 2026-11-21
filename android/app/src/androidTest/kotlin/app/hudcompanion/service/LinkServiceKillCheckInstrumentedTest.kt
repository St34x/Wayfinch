// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T1.343, set-up of the manual background-kill check (B1): with the instrumentation argument `killCheck=1` and
 * `am instrument --no-restart`, it leaves `LinkService` running in the foreground with the link wanted and a session
 * that stays open, then ends; the check kills the process from outside and reads the system's sticky restart. Under
 * the suite (no argument) it does nothing: an instrumented process is never killed by the system, and the end of an
 * instrumentation force-stops the app, so the real restart cannot be watched from inside a test.
 */
class LinkServiceKillCheckInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun leaveTheWantedLinkRunningForAKillFromOutside() {
        if (InstrumentationRegistry.getArguments().getString("killCheck") != "1") return
        LinkWish(target).wanted = false
        LinkSessions.testSession = OpenSession()
        LinkService.startLink(target)
        val end = SystemClock.uptimeMillis() + WAIT_MS
        while (running()?.foreground != true && SystemClock.uptimeMillis() < end) Thread.sleep(POLL_MS)
        assertTrue("no foreground LinkService", running()?.foreground == true)
        assertTrue("the start did not record the wish", LinkWish(target).wanted)
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun running(): ActivityManager.RunningServiceInfo? =
        target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .firstOrNull { it.service.className == LinkService::class.java.name }

    /** A session that stays open until the process dies (the stand-in for a link that is up). */
    private class OpenSession : LinkSession {
        override fun open(ended: () -> Unit) = Unit

        override fun close() = Unit
    }

    private companion object {
        const val WAIT_MS = 20_000L
        const val POLL_MS = 100L
        const val MAX_SERVICES = 50
    }
}
