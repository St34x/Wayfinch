// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.SoftwareSealer
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.link.revoke.FakePrefs
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolFailure
import app.hudcompanion.protocol.revoke.RevocationMarker
import app.hudcompanion.protocol.revoke.RevocationSignal
import okhttp3.mockwebserver.MockResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * SEC-SPEC-09 (S3 I-05, E02n, T1.389): "Given a re-enrolment in AS-41, When `/enroll` answers the exact marked `403`,
 * Then the enrol result is `failed`, the current identity and history are untouched." The marked bytes are the link's
 * revocation signal (premise below), sent by the TLS server to the real client; the shipped [settle] maps the outcome.
 * The current identity is a stored token and a [RevokeWiring] whose content step (history) is spied. The client and
 * [settle] get no handle on the wiring; the result handling holds one (`EnrolStores.revoke`), so the source row pins
 * that nothing under `enroll/` reads the revocation marker or runs the revocation sequence: a marked `403` routed to
 * the revoke path (planted negative) turns one of the two rows red.
 */
class EnrolEndpointMarked403IsFailedNotRevokedTest {
    @TempDir
    lateinit var dir: File

    private val wire = EnrolWire()
    private val revocationLines = mutableListOf<String>()
    private val history = mutableListOf("message-1", "message-2")

    @AfterEach
    fun stop() = wire.stop()

    @Test
    fun `SEC-SPEC-09 the exact marked 403 on enroll is Failed and the identity and history stay`() {
        assertEquals(
            RevocationSignal.Revoked,
            RevocationMarker.classifyUpgrade(FORBIDDEN, JSON, MARKED.byteInputStream()),
            "premise: these bytes are the revocation signal on the link",
        )
        val tokens = TokenStore(SealedFile(File(dir, "token.bin"), SoftwareSealer(), IdentityLog { }, "token"))
        assertTrue(tokens.save(Token(OLD_TOKEN)))
        val wiring = RevokeWiring(FakePrefs().prefs, tokens, RevocationLog { revocationLines += it })
        wiring.sequence.register(RevocationStep.WIPE_CONTENT) { history.clear() }
        wiring.armCanary()
        wire.fx.serve()
        wire.server.enqueue(MockResponse().setResponseCode(FORBIDDEN).setHeader("Content-Type", JSON).setBody(MARKED))
        val outcome = wire.send()
        assertEquals(EnrolOutcome.Answered(EnrolAnswer.Failed(EnrolFailure.UNEXPECTED_STATUS)), outcome)
        assertEquals(EnrolResult.Failed, wire.settled(outcome))
        assertEquals(1, wire.abandoned, "only the pending key is abandoned")
        assertEquals(0, wire.stored)
        assertEquals(OLD_TOKEN, (tokens.load() as TokenLoad.Present).token.value, "the current token stays")
        assertFalse(wiring.flag.isSet(), "no revoked flag")
        assertEquals(listOf("message-1", "message-2"), history, "history stays")
        assertEquals(emptyList<String>(), revocationLines, "the revocation sequence never ran")
        assertTrue(wire.lines.none { "device_revoked" in it }, wire.lines.toString())
    }

    @Test
    fun `SEC-SPEC-09 no enroll source reads the revocation marker or runs the revocation sequence`() {
        val sources = File(SOURCES).walk().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size >= MIN_SOURCES, "scan found ${sources.size} files")
        val hits =
            sources.flatMap { file ->
                file
                    .readLines()
                    .filterNot { COMMENT.matches(it) }
                    .filter { REVOKE_PATH.containsMatchIn(it) }
                    .map { "${file.name}: ${it.trim()}" }
            }
        assertEquals(emptyList<String>(), hits)
    }

    private companion object {
        const val FORBIDDEN = 403
        const val JSON = "application/json"
        const val MARKED = """{"error":"device_revoked"}"""
        const val OLD_TOKEN = "old-token-sec09"
        const val SOURCES = "src/main/kotlin/app/hudcompanion/hermeslink/enroll"
        const val MIN_SOURCES = 12
        val COMMENT = Regex("""\s*(/\*\*?|\*|//).*""")
        val REVOKE_PATH =
            Regex("""\b(RevocationMarker|RevocationSignal|classifyUpgrade|device_revoked)\b|\bsequence\s*\.\s*run\b""")
    }
}
