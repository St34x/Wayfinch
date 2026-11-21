// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * QA T1.376a: tests written from the spec text (50-security-review.md SEC-SPEC-02 and SEC-SPEC-05 compare half), not
 * from the developer's code. The oracle is the spec's Then.
 */
class QaSwapSpecTest {
    private val points: List<String> =
        SwapWorld.STEPS.flatMap { listOf("before:$it", "after:$it", "fail:$it", "throw:$it") }

    private class AtStop(
        val oldKeyStillInstalled: Boolean,
        val committed: Boolean,
    )

    /**
     * SEC-SPEC-02: "Given the swap commits B, Then the old link has no running attempt with A's key after the commit,
     * and the old session is closed before A's keys are destroyed." The stop hook is the only thing that closes the old
     * session; so at EVERY single fault point (kill, failed step, thrown step) plus a restart: whenever the old key is
     * retired the hook ran before, it ran only after the commit record was on disk, and it saw the old key still
     * installed.
     */
    @Test
    fun `SEC-SPEC-02 QA the old link is stopped after the commit and before the old key goes at every fault point`() {
        val bad = mutableListOf<String>()
        for (point in points) {
            val world = SwapWorld()
            val seen = mutableListOf<AtStop>()
            world.links.onStop {
                val keyThere = world.installed == SwapWorld.OLD_ALIAS && SwapWorld.OLD_ALIAS in world.aliases
                seen += AtStop(keyThere, world.record != null)
            }
            world.faults += point
            runCatching { world.swap().commit(SwapWorld.newIdentity()) }
            world.faults.clear()
            runCatching { world.swap().resume() }
            val retiredAt = world.order.indexOf("install")
            val stoppedAt = world.order.indexOf("stop_old")
            if (retiredAt >= 0 && (stoppedAt < 0 || stoppedAt > retiredAt)) bad += "$point: no stop before install"
            if (seen.firstOrNull()?.oldKeyStillInstalled == false) bad += "$point: first stop after key retired"
            if (seen.any { !it.committed }) bad += "$point: hook ran before the commit record"
            if (SwapWorld.OLD_ALIAS !in world.aliases && seen.isEmpty()) bad += "$point: key retired, no stop"
        }
        assertEquals(emptyList<String>(), bad)
    }

    /** SEC-SPEC-02: a swap that never reached its commit point never touches the old link. */
    @Test
    fun `SEC-SPEC-02 QA a swap that never committed does not stop the old link and keeps the old identity`() {
        val uncommitted = listOf("before:stage", "after:stage", "fail:stage", "throw:stage")
        for (point in uncommitted + listOf("before:commit", "fail:commit", "throw:commit")) {
            val world = SwapWorld()
            var stops = 0
            world.links.onStop { stops++ }
            world.faults += point
            runCatching { world.swap().commit(SwapWorld.newIdentity()) }
            world.faults.clear()
            runCatching { world.swap().resume() }
            assertEquals(0, stops, "$point stopped the old link without a commit")
            assertEquals("OLD", world.complete(), point)
        }
    }

    /** SEC-SPEC-02: a stop hook that fails keeps the old key (the key is never destroyed under a running link). */
    @Test
    fun `SEC-SPEC-02 QA a failing stop hook never lets the old key go`() {
        val world = SwapWorld()
        world.links.onStop { error("planted") }
        val outcome = world.swap().commit(SwapWorld.newIdentity())
        assertEquals(IdentitySwap.Outcome.UNFINISHED, outcome)
        assertTrue(SwapWorld.OLD_ALIAS in world.aliases)
        assertEquals(SwapWorld.OLD_ALIAS, world.installed)
        assertFalse("install" in world.order, "${world.order}")
    }

    private val pinA = "sha256/" + "A".repeat(43) + "="
    private val pinB = "sha256/" + "Q".repeat(43) + "="
    private val pinC = "sha256/" + "g".repeat(43) + "="
    private val origin = "https://good.example"

    private fun payload(
        at: String = origin,
        pins: List<String>,
    ) = EnrolmentPayload.Parsed(at, at.removePrefix("https://").substringBefore(':'), "AAAAAAAAAAAAAAAAAAAAAA", pins)

    /**
     * SEC-SPEC-05 compare half / SEC-SPEC-06 predicate: "same host with different pins" is another server. Every
     * way of differing in the pin set, and the ways that must NOT count as different.
     */
    @Test
    fun `SEC-SPEC-05 QA other server means host or pins differ and only that`() {
        val stored = TrustLoad.Trusted(origin, listOf(pinA, pinB))
        assertFalse(isOtherServer(stored, payload(pins = listOf(pinA, pinB))), "identical")
        assertFalse(isOtherServer(stored, payload(pins = listOf(pinB, pinA))), "order only")
        assertFalse(isOtherServer(stored, payload(pins = listOf(pinA, pinB, pinA))), "a repeated pin")
        assertTrue(isOtherServer(stored, payload(pins = listOf(pinC))), "same host, disjoint pins")
        assertTrue(isOtherServer(stored, payload(pins = listOf(pinA))), "same host, a pin dropped")
        assertTrue(isOtherServer(stored, payload(pins = listOf(pinA, pinB, pinC))), "same host, a pin added")
        assertTrue(isOtherServer(stored, payload(pins = listOf(pinA, pinC))), "same host, one pin swapped")
        val same = listOf(pinA, pinB)
        assertTrue(isOtherServer(stored, payload(at = "https://evil.example", pins = same)), "other host, same pins")
        assertTrue(isOtherServer(stored, payload(at = "$origin:8443", pins = same)), "other port")
    }

    /** SEC-SPEC-06: anything but a readable trust record counts as another server, so the guard fails closed. */
    @Test
    fun `SEC-SPEC-06 QA an unreadable or missing stored record is never treated as the same server`() {
        val link = payload(pins = listOf(pinA))
        assertTrue(isOtherServer(TrustLoad.Missing, link))
        assertTrue(isOtherServer(TrustLoad.Unreadable, link))
        assertTrue(isOtherServer(null, link))
    }
}
