// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.LinkPlan
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import app.hudcompanion.hermeslink.link.tls.TlsFixture
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * T1.24i, T1.24a gate round 2 "Pin length", one rule with enrolment: a pin must be `sha256/` and 44 base64 characters
 * that decode to 32 bytes and encode back to the same text. [TrustLoad.Trusted] refuses any
 * other pin, so `save` cannot write one, and a stored record holding one reads `Unreadable`: the planner refuses with
 * `TRUST_UNREADABLE` before any DNS.
 */
class PinLengthTest {
    @TempDir
    lateinit var dir: File

    private val fx = TlsFixture()
    private val log = IdentityLog { }
    private val sealer = SoftwareSealer()

    private fun file() = SealedFile(File(dir, "trust.bin"), sealer, log, "trust")

    private fun store() = ServerTrustStore(file(), log)

    /** Writes a record as raw lines (not through [TrustLoad.Trusted]) and reads it back through the store. */
    private fun loadStored(pins: List<String>): TrustLoad {
        assertTrue(file().write((listOf(ORIGIN) + pins).joinToString("\n").toByteArray(Charsets.UTF_8)))
        return store().load()
    }

    /** Plans from a raw record ([loadStored]); the plan is a refusal, so nothing is attempted. */
    private fun planFromStored(pins: List<String>): LinkPlan {
        val inputs = LinkInputs(loadStored(pins), TokenLoad.Present(fx.token), fx.identity())
        return fx.assertNoAttempt(fx.planner().plan(inputs))
    }

    @Test
    fun `a short pin among good pins makes the trust unreadable and the plan TRUST_UNREADABLE with no DNS`() {
        BAD.forEach { bad ->
            val plan = planFromStored(listOf(fx.rootPin(), bad, GOOD))
            assertEquals(LinkPlan.Refused(RefuseReason.TRUST_UNREADABLE), plan, bad)
        }
        assertEquals(0, fx.dnsCalls.get(), "DNS lookups")
    }

    @Test
    fun `the trusted record refuses those pins at construction, so save cannot write a record load refuses`() {
        BAD.forEach { bad ->
            assertThrows<IllegalArgumentException>(bad) { TrustLoad.Trusted(ORIGIN, listOf(fx.rootPin(), bad)) }
        }
    }

    @Test
    fun `F1 a pin with non-zero pad bits is refused as enrolment refuses it, its canonical twin loads`() {
        val json = { pin: String -> """{"version":1,"url":"$ORIGIN","code":"${"A".repeat(CODE)}","pins":["$pin"]}""" }
        assertTrue(EnrolmentPayload.parse(json(NON_CANONICAL)) is EnrolmentPayload.Refused, "enrolment refuses it")
        assertTrue(EnrolmentPayload.parse(json(GOOD)) is EnrolmentPayload.Parsed, "control: enrolment takes the twin")
        assertThrows<IllegalArgumentException> { TrustLoad.Trusted(ORIGIN, listOf(NON_CANONICAL)) }
        assertEquals(LinkPlan.Refused(RefuseReason.TRUST_UNREADABLE), planFromStored(listOf(NON_CANONICAL)))
    }

    @Test
    fun `control - 32-byte canonical pins load as trusted, stored raw or saved`() {
        assertEquals(2, (loadStored(listOf(fx.rootPin(), GOOD)) as? TrustLoad.Trusted)?.pins?.size, "stored raw")
        assertTrue(store().save(TrustLoad.Trusted(ORIGIN, listOf(fx.rootPin(), GOOD))))
        assertEquals(2, (store().load() as TrustLoad.Trusted).pins.size)
    }

    private companion object {
        const val ORIGIN = "https://h.example.com"
        const val CODE = 22
        const val SHORT = 39
        const val LONG = 44
        const val BODY = 42
        val BAD = listOf("sha256/AAAA", "sha256/" + "A".repeat(SHORT) + "=", "sha256/" + "A".repeat(LONG))

        /** The same 32 bytes as [GOOD], with the two pad bits of the last character set (`B` for `A`). */
        val NON_CANONICAL = "sha256/" + "B".repeat(BODY) + "B="
        val GOOD = "sha256/" + "B".repeat(BODY) + "A="
    }
}
