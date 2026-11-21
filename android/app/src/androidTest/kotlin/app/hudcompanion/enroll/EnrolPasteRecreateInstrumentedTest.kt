// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import androidx.test.core.app.ActivityScenario
import app.hudcompanion.enroll.ScreenKit.WAIT_S
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.enrolAt
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.NotificationPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * SAT-PL-48 with a recreated screen (B-1 of T1.23n: the pasted text is held by the attempt, not by the screen): the
 * screen that took the paste is gone when the result arrives, and the new screen of the same attempt clears the clip.
 */
class EnrolPasteRecreateInstrumentedTest {
    @get:Rule
    val notifications = NotificationPermissionRule()

    private val starter = HeldStarter()
    private val link = fragment(json("https://paste-recreate.example"))

    @Before
    fun setUp() {
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        starter.release.countDown()
        EnrolStarter.testStarter = null
    }

    @Test
    fun satPl48_aRecreatedScreenOfTheAttemptClearsTheClipAfterTheResult() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            awaitReady(screen)
            screen.onActivity { clips(it).setPrimaryClip(ClipData.newPlainText("enrol", link)) }
            touch(screen) // "Paste"
            eventually("Enrol at the pasted host") { enrolAt("paste-recreate.example") in shown(screen) }
            awaitReady(screen)
            touch(screen)
            eventually("the attempt started") { starter.started.get() == 1 }
            screen.recreate() // the screen that took the paste is destroyed while the attempt waits
            starter.release.countDown()
            eventually("the result on the new screen") { shown(screen).any { DEVICE_ID in it } }
            // a read without window focus gives null too, so the row reads only with focus
            eventually("the clip cleared by the new screen") {
                onScreen(screen) { it.hasWindowFocus() && primary(it) == null }
            }
        }
        assertEquals("one attempt", 1, starter.started.get())
    }

    private fun clips(activity: Activity): ClipboardManager = activity.getSystemService(ClipboardManager::class.java)

    private fun primary(activity: Activity): String? =
        clips(activity)
            .primaryClip
            ?.getItemAt(0)
            ?.coerceToText(activity)
            ?.toString()
            ?.takeIf { it.isNotEmpty() }

    /** An attempt that ends with `Stored` once [release] opens; never touches the network or the Keystore. */
    private class HeldStarter : EnrolStarter {
        val release = CountDownLatch(1)

        val started = AtomicInteger()

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult {
            started.incrementAndGet()
            keyShown("5CD2 52FB 0CE8 9324")
            release.await(WAIT_S, TimeUnit.SECONDS)
            return EnrolResult.Stored(DEVICE_ID)
        }
    }

    private companion object {
        const val DEVICE_ID = "dev-t123n-recreate"
    }
}
