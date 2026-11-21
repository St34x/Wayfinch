// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.EnrolmentKey
import app.hudcompanion.hermeslink.identity.KeyLevel
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerLog
import app.hudcompanion.protocol.enroll.EnrolRequest
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import java.security.KeyPairGenerator
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The T1.389 rows' wire: one [TlsFixture] server, a real [EnrolClient] over its test roots, a throwaway P-256 key and
 * the payload pinned to the fixture root. [settled] runs the shipped [settle] and counts what it would abandon/store.
 */
internal class EnrolWire(
    wait: Duration = Duration.ofSeconds(WAIT_S),
) {
    val fx = TlsFixture()
    val server = fx.server
    val lines = CopyOnWriteArrayList<String>()
    val client = EnrolClient(EnrolAnswerLog { lines += it }, fx.clientTrust.trustManager, wait)
    var abandoned = 0
    var stored = 0
    private val key =
        EnrolmentKey(
            "hermeslink-id-t1389",
            KeyLevel.SOFTWARE,
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(EC_BITS) }
                .generateKeyPair(),
        )

    /** The payload for the fixture server; [origin] another origin on the same host (a closed port). */
    fun payload(origin: String = fx.origin(server)): EnrolmentPayload.Parsed =
        EnrolmentPayload.Parsed(origin, server.hostName, CODE, listOf(fx.rootPin()))

    fun request(payload: EnrolmentPayload.Parsed = payload()): EnrolRequest.Ready =
        checkNotNull(client.prepare(payload, key))

    fun send(payload: EnrolmentPayload.Parsed = payload()): EnrolOutcome = client.send(payload, request(payload))

    /** The body of the next request the server took. */
    fun takenBody(): String = fx.taken().body.readUtf8()

    fun settled(outcome: EnrolOutcome): EnrolResult =
        settle(outcome, { abandoned++ }) { _: EnrolAnswer.Issued ->
            stored++
            EnrolResult.Failed
        }

    fun stop() = server.shutdown()

    companion object {
        const val CODE = "AAAAAAAAAAAAAAAAAAAAAA"
        const val WAIT_S = 20L
        const val EC_BITS = 256
    }
}
