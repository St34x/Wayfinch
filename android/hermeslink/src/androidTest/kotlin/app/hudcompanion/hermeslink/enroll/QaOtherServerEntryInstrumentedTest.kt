// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * QA T1.376a, SEC-SPEC-05 compare half / SEC-SPEC-06 on the REAL [EnrolEntry] (the screen's starter delegates to it):
 * the stored trust record of the process against a link, same host with other pins, other host, same everything.
 */
@RunWith(AndroidJUnit4::class)
class QaOtherServerEntryInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EnrolEntry.get(context)
    private val origin = "https://good.qa.invalid"
    private val pin = "sha256/" + "A".repeat(43) + "="
    private val otherPin = "sha256/" + "Q".repeat(43) + "="

    @Before
    fun setUp() {
        entry.identity.serverTrust.wipe()
        assertTrue(entry.identity.serverTrust.save(TrustLoad.Trusted(origin, listOf(pin))))
    }

    @After
    fun tearDown() {
        entry.identity.serverTrust.wipe()
    }

    private fun link(
        at: String = origin,
        pins: List<String> = listOf(pin),
    ) = EnrolmentPayload.Parsed(at, at.removePrefix("https://").substringBefore(':'), "AAAAAAAAAAAAAAAAAAAAAA", pins)

    @Test
    fun secSpec05_theRealEntryCallsSameHostWithOtherPinsAnotherServer() {
        assertFalse(entry.otherServer(link()))
        assertTrue(entry.otherServer(link(pins = listOf(otherPin))))
        assertTrue(entry.otherServer(link(pins = listOf(pin, otherPin))))
        assertTrue(entry.otherServer(link(at = "https://evil.qa.invalid")))
    }

    @Test
    fun secSpec06_theRealEntryRefusesWhenNothingReadableIsStored() {
        entry.identity.serverTrust.wipe()
        assertTrue(entry.otherServer(link()))
    }
}
