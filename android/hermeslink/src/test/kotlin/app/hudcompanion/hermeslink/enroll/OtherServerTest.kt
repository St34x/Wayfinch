// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SEC-SPEC-05 (T1.376a, B3, compare half): another server = the origin OR the pin set differs from the stored trust
 * record. Planted negative: a host-only compare passes the same-host-other-pins row -> red.
 */
class OtherServerTest {
    private val pin = "sha256/" + "A".repeat(43) + "="
    private val otherPin = "sha256/" + "Q".repeat(43) + "="
    private val origin = "https://good.example"
    private val stored = TrustLoad.Trusted(origin, listOf(pin))

    private fun link(
        at: String = origin,
        pins: List<String> = listOf(pin),
    ) = EnrolmentPayload.Parsed(at, at.removePrefix("https://").substringBefore(':'), "AAAAAAAAAAAAAAAAAAAAAA", pins)

    @Test
    fun `the same origin and the same pins is the same server`() {
        assertFalse(isOtherServer(stored, link()))
    }

    @Test
    fun `the same host with different pins is another server`() {
        assertTrue(isOtherServer(stored, link(pins = listOf(otherPin))))
        assertTrue(isOtherServer(stored, link(pins = listOf(pin, otherPin))), "an added pin")
    }

    @Test
    fun `another host or port with the same pins is another server`() {
        assertTrue(isOtherServer(stored, link(at = "https://evil.example")))
        assertTrue(isOtherServer(stored, link(at = "$origin:8443")))
    }

    @Test
    fun `no readable trust record counts as another server`() {
        assertTrue(isOtherServer(TrustLoad.Missing, link()))
        assertTrue(isOtherServer(TrustLoad.Unreadable, link()))
        assertTrue(isOtherServer(null, link()), "a read that threw")
    }
}
