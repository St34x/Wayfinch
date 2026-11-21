// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.link.state.LinkState
import okhttp3.CertificatePinner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * QA T1.371 on api36, row G of the wire revocation (rig: `RevokeOnTheWireRig`): every drop, refusal or close that
 * is NOT the server's revocation (other close codes, abrupt drops, timeouts, other HTTP refusals, a pin mismatch,
 * the server down or going away) must leave the identity alone, and a drop is followed by a reconnect.
 */
@RunWith(AndroidJUnit4::class)
class RevokeOnTheWireNotRevokedInstrumentedTest : RevokeOnTheWireRig() {
    // ---- G: nothing that is not a revocation may wipe -----------------------------------------------------

    @Test
    fun g1_everyCloseCodeButFourFourOhThreeLeavesTheIdentityAlone() {
        val codes =
            listOf(
                1000,
                1001,
                1002,
                1008,
                1011,
                1012,
                1013,
                4000,
                4001,
                4400,
                4401,
                4402,
                4404,
                4409,
                4410,
                4430,
                4499,
                4900,
                4999,
            )
        val failures = codes.mapNotNull { code -> case("close $code", upgrade { it.close(code, "r") }) }
        assertEquals("a close code other than 4403 wiped or revoked", emptyList<String>(), failures)
    }

    @Test
    fun g2_abruptDropServerRestartAndTimeoutsLeaveTheIdentityAlone() {
        val failures =
            listOfNotNull(
                case("reset at start", MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)),
                case("drop after the request", MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)),
                case("no welcome (timeout)", upgrade(welcome = false), welcomeSeconds = 1),
                case(
                    "no response at all",
                    MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE),
                    welcomeSeconds = 1,
                ),
            )
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun g3_httpRefusalsThatAreNotTheMarkedForbiddenLeaveTheIdentityAlone() {
        fun status(code: Int) = MockResponse().setResponseCode(code)

        fun forbidden(
            type: String?,
            body: String,
        ) = MockResponse()
            .setResponseCode(HTTP_FORBIDDEN)
            .also { if (type != null) it.setHeader("Content-Type", type) }
            .setBody(body)
        val failures =
            listOfNotNull(
                case("401", status(401)),
                case("404", status(404)),
                case("429", status(429)),
                case("500", status(500)),
                case("502", status(502)),
                case("503", status(503)),
                case("403 plain", status(HTTP_FORBIDDEN)),
                case("403 json, other error", forbidden("application/json", "{\"error\":\"forbidden\"}")),
                case("403 marker in text/plain", forbidden("text/plain", "{\"error\":\"device_revoked\"}")),
                case("403 marker-like", forbidden("application/json", "{\"error\":\"device_revoked_x\"}")),
                case(
                    "403 marker in a nested key",
                    forbidden("application/json", "{\"a\":{\"error\":\"device_revoked\"}}"),
                ),
            )
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun g4_aTlsPinMismatchLeavesTheIdentityAlone() {
        val wrongPin = CertificatePinner.pin(fx.unrelatedRoot.certificate)
        val failure = case("pin mismatch", idleUpgrade(), pins = listOf(wrongPin))
        assertEquals(null, failure)
        assertEquals("a pin mismatch must not connect", 0, seen.size)
    }

    @Test
    fun g7_theServerGoingAwayMidSessionIsNot4403_nothingIsWiped() {
        script(idleUpgrade())
        val link = newLink()
        link.start()
        within("linked", WAIT_MS) { link.state.value.connected }
        fx.server.shutdown() // every open connection is cut: the phone sees an abnormal close (1006)
        within("the drop is noticed", WAIT_MS) { !link.state.value.connected }
        Thread.sleep(SETTLE_MS * 5)
        assertEquals(emptyList<String>(), intact())
        assertNotEquals(LinkState.REVOKED, link.state.value.state)
    }

    @Test
    fun g5_serverDownConnectionRefusedLeavesTheIdentityAlone() {
        fx.server.shutdown()
        val link = newLink()
        link.start()
        Thread.sleep(SETTLE_MS * 5)
        assertEquals(emptyList<String>(), intact())
        assertNotEquals(LinkState.REVOKED, link.state.value.state)
    }

    @Test
    fun g6_aDropIsFollowedByAReconnectWithTheSameIdentity() {
        for ((name, first) in listOf(
            "1011" to upgrade { it.close(CLOSE_INTERNAL, "boom") },
            "4410" to upgrade { it.close(CLOSE_SUPERSEDED, "cert") },
        )) {
            seen.clear()
            script(first)
            val link = newLink()
            link.start()
            within("$name: the second connection", RECONNECT_MS) { seen.size >= 2 && link.state.value.connected }
            assertEquals("$name: ${intact()}", emptyList<String>(), intact())
            link.stop()
        }
    }
}
