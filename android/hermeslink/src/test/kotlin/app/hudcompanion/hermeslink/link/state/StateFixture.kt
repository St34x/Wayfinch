// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.state

import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.core.revoke.RevocationSequence
import app.hudcompanion.core.revoke.RevocationStep
import app.hudcompanion.core.revoke.RevokedFlag
import java.io.ByteArrayInputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/** A [LinkStates] over the real [RevocationSequence] with a fake clock, an in-memory flag and a counting hook. */
class StateFixture {
    var clock: Instant = Instant.parse("2026-10-26T10:00:00Z")
    val hookRuns = AtomicInteger()
    val flag = MemoryFlag()
    val sequence =
        RevocationSequence(flag, RevocationLog { }).apply {
            register(RevocationStep.PERSIST_FLAG) { flag.set(REVOKED_ID) }
            register(RevocationStep.WIPE_SECRETS) { hookRuns.incrementAndGet() }
        }
    val states = LinkStates(sequence) { clock }

    fun advance(seconds: Long) {
        clock = clock.plusSeconds(seconds)
    }

    /** Neither the sequence nor any hook ran and the flag is unset. */
    fun nothingRan(): Boolean = sequence.runCount == 0 && hookRuns.get() == 0 && !flag.isSet()
}

class MemoryFlag : RevokedFlag {
    private var revoked: String? = null

    override fun isSet(): Boolean = revoked != null

    override fun set(revokedIdentity: String) {
        revoked = revokedIdentity
    }

    override fun clearAfterNewEnrolment(newIdentity: String): Boolean = false
}

const val MARKED = """{"error":"device_revoked"}"""
private const val JSON = "application/json"
private val REVOKED_ID = "a".repeat(64)

/** A refused upgrade as OkHttp would report it, the body read by the real classifier. */
fun upgrade(
    status: Int,
    body: String = "",
    contentType: String? = JSON,
    retryAfter: String? = null,
): LinkEvent = LinkEvents.upgrade(status, contentType, retryAfter, ByteArrayInputStream(body.toByteArray()))

/** The unmarked `403` variants of SAT-PL-70, by name. */
fun unmarked403(): List<Pair<String, LinkEvent>> =
    listOf(
        "text/plain" to upgrade(403, MARKED, "text/plain"),
        "other error" to upgrade(403, """{"error":"unauthorized"}"""),
        "Device_Revoked" to upgrade(403, """{"error":"Device_Revoked"}"""),
        "HTML" to upgrade(403, "<html>403</html>", "text/html"),
        "empty" to upgrade(403),
        "1025 bytes" to upgrade(403, """{"error":"device_revoked","pad":"${"x".repeat(990)}"}"""),
        "JSON array" to upgrade(403, "[$MARKED]"),
        "trailing garbage" to upgrade(403, "$MARKED x"),
        "duplicate error" to upgrade(403, """{"error":"device_revoked","error":"device_revoked"}"""),
        "no content type" to upgrade(403, MARKED, null),
    )
