// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.cancellation.CancellationException

/** A run in a process whose start-up check is done: the guard's own marker read follows the contract of `run`. */
@RunWith(AndroidJUnit4::class)
class EnrolKeptMarkerCancelInstrumentedTest {
    private val fx = EdgeFixture()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun aRunCancelledAtTheGuardsMarkerReadAbandonsItsPendingKeyAndSendsNothing() {
        val prefs = FailingReadPrefs(fx.prefs)
        val attempt = fx.attempt(markerPrefs = prefs)
        assertNull("no marker, the check of the process is done", attempt.startupCheck())
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val cancelled = CancellationException("qa cancelled")
        prefs.failOnRead(1, cancelled)
        val thrown = runCatching { attempt.run(fx.payload, key) }.exceptionOrNull()
        assertTrue("the cancellation reaches the caller", thrown is CancellationException)
        assertEquals("nothing sent", 0, fx.port.sends)
        assertFalse("the pending alias of the cancelled run", key.alias in fx.ours())
    }
}
