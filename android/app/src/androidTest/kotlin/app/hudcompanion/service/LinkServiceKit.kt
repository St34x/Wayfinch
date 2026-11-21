// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry

/** Instrumented tests that open a screen which starts the link stop the service after, so the next test has none. */
internal object LinkServiceKit {
    fun stop() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        runCatching { LinkService.stop(target) }
        val end = SystemClock.uptimeMillis() + WAIT_MS
        while (running() && SystemClock.uptimeMillis() < end) Thread.sleep(POLL_MS)
    }

    @Suppress("DEPRECATION") // reason: getRunningServices still lists the caller's own services
    private fun running(): Boolean {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        return target
            .getSystemService(ActivityManager::class.java)
            .getRunningServices(MAX_SERVICES)
            .any { it.service.className == LinkService::class.java.name }
    }

    private const val WAIT_MS = 10_000L
    private const val POLL_MS = 100L
    private const val MAX_SERVICES = 50
}
