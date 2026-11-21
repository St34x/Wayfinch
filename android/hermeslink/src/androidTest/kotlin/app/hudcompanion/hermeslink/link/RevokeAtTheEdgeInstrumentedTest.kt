// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.link.state.LinkHop
import app.hudcompanion.hermeslink.link.state.LinkState
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The wire revocation against the answers the REAL edge gives (rig: `RevokeOnTheWireRig`, [EdgeAnswers]), not the ones
 * a plugin would: the earlier rows serve `4403` or a marked `403` straight from the server and stayed green while a
 * revoked phone met a silent `444`. The TLS handshake completes in every row (`ssl_verify_client optional`); the edge
 * then closes with no HTTP answer (`444`, the phone's `Lost`) or serves the fixed marked `403`. The revoked phone is
 * recognised by the certificate it presents, as the edge does.
 */
@RunWith(AndroidJUnit4::class)
class RevokeAtTheEdgeInstrumentedTest : RevokeOnTheWireRig() {
    // ---- 444: the silent drop is Lost, never a revocation ---------------------------------------------------

    @Test
    fun edgeDrop444KeepsIdentity_everyAttemptIsLost_nothingWiped_backoffGoesOn() {
        edgeRevoking(device.leaf) { EdgeAnswers.drop444() }
        val link = newLink(jitter = { 0.0 })
        link.start()
        within("a fourth attempt after three backoff steps", ATTEMPTS_MS) { attemptStarts().size >= 4 }
        val starts = attemptStarts()

        assertEquals("the identity must be untouched", emptyList<String>(), intact())
        assertTrue("every attempt presented the revoked certificate", seen.all { presented(it) == device.leaf })
        val lost = LinkStatus(started = true, hop = LinkHop.UNREACHABLE) // T1.393: the class only labels the row
        assertEquals("Lost: no connection, no error state", lost, link.state.value)
        starts.zipWithNext { a, b -> b - a }.zip(listOf(1_000L, 2_000L, 4_000L)).forEach { (gap, wait) ->
            assertTrue("gap $gap ms is not the ${wait}ms step; starts=$starts", gap in wait - 100..wait + LATE_MS)
        }
        link.stop()
        assertEquals("a stopped link keeps the identity", emptyList<String>(), intact())
    }

    @Test
    fun edgeDrop444ForANonRevokedFailure_keepsEverything_andTheLinkComesBackWhenTheEdgeDoes() {
        edgeDownFor(EDGE_DOWN_MS) { EdgeAnswers.drop444() } // any cause but a revoked certificate
        val link = newLink(jitter = { 0.0 })
        link.start()
        within("the edge lets the phone through") { link.state.value.connected }
        assertTrue("dropped at least twice first: ${attemptStarts().size}", attemptStarts().size >= 3)

        assertEquals(emptyList<String>(), intact())
        assertNotEquals(LinkState.REVOKED, link.state.value.state)
        val last = seen.last()
        assertEquals("same certificate", device.leaf, presented(last))
        assertTrue("same token", (last.getHeader("Authorization") ?: "").contains("token-old"))
    }

    // ---- the marked 403: exactly these bytes revoke ----------------------------------------------------------

    @Test
    fun edgeMarked403ExactBytesRevokes_wipe_noReconnect_nextLaunchReadsNotEnrolled() {
        edgeRevoking(device.leaf) { EdgeAnswers.forbidden403() }
        val link = newLink(jitter = { 0.0 })
        link.start()
        within("REVOKED state") { link.state.value.state == LinkState.REVOKED }
        assertWiped()
        // the enrolment screen opens on REVOKED + not enrolled (ReEnrolRoute); the owner hands out no link
        assertFalse(entry.enrolled())
        val owner = LinkEntry(context, entry, LinkEntry.Seams(entry.log, LinkTiming(), debuggable = false))
        assertNull("the owner hands out a link to a revoked phone", owner.link())
        Thread.sleep(QUIET_MS) // longer than the first backoff step: a reconnect would show here
        assertEquals("reconnect after the marked 403", 1, attemptStarts().size)
        assertEquals(LinkState.REVOKED, link.state.value.state)
    }

    @Test
    fun theMarked403IsTheBytesRootSent() {
        val answer = EdgeAnswers.forbidden403()
        assertEquals("HTTP/1.1 403 Forbidden", answer.status)
        assertEquals("application/json", answer.headers["Content-Type"])
        assertEquals("close", answer.headers["Connection"])
        assertEquals(1, answer.headers.values("Content-Type").size)
        val body = checkNotNull(answer.getBody())
        assertEquals("26 bytes, no newline", 26L, body.size)
        assertEquals("{\"error\":\"device_revoked\"}", body.readUtf8())
    }

    // ---- a 403 that is not exactly the marked one is only "access denied" -------------------------------------

    @Test
    fun edge403WithAnotherTypeOrBody_isAccessDenied_noWipe_backoffGoesOn() {
        val cases =
            mapOf(
                "text/html, marker body" to EdgeAnswers.forbidden403("text/html"),
                "text/html, nginx page" to EdgeAnswers.forbidden403("text/html", "<h1>403 Forbidden</h1>"),
                "json, one byte short" to EdgeAnswers.forbidden403(body = "{\"error\":\"device_revoke\"}"),
                "json, one byte more" to EdgeAnswers.forbidden403(body = "{\"error\":\"device_revoked1\"}"),
                "json, one byte changed" to EdgeAnswers.forbidden403(body = "{\"error\":\"device_revokeD\"}"),
                "json, other key" to EdgeAnswers.forbidden403(body = "{\"err\":\"device_revoked\"}"),
            )
        val failures =
            cases.mapNotNull { (name, response) ->
                seen.clear()
                stamps.clear()
                edgeRevoking(device.leaf) { response }
                val link = newLink(jitter = { 0.0 })
                link.start()
                within("$name: ACCESS_DENIED") { link.state.value.state == LinkState.ACCESS_DENIED }
                within("$name: a second attempt", 6_000) { attemptStarts().size >= 2 }
                val revoked = link.state.value.state == LinkState.REVOKED
                val problems = intact() + listOfNotNull("state REVOKED".takeIf { revoked })
                link.stop()
                problems.takeIf { it.isNotEmpty() }?.let { "$name -> $it" }
            }
        assertEquals(emptyList<String>(), failures)
    }

    private fun presented(request: RecordedRequest) = request.handshake?.peerCertificates?.firstOrNull()

    private companion object {
        const val ATTEMPTS_MS = 20_000L
        const val LATE_MS = 2_500L
        const val EDGE_DOWN_MS = 4_000L
    }
}
