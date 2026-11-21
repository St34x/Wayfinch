// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * T1.339 the rules of the link owner (A3, A4, A5, A9, A10, A11; SEC R1, R4, R5, R6) on fakes: a link before enrolment
 * or after a revocation is null and builds nothing, one instance per owner, the main-thread guard reads nothing, the
 * start-up check comes first, and the owner's lines are fixed tokens.
 */
class LinkOwnerTest {
    private class Fake(
        val n: Int,
    ) {
        @Volatile var revoked = false
        val stops = AtomicInteger()
        var onRevoked: (() -> Unit)? = null
    }

    private class Rig {
        var offMain = true
        var alias: String? = "hermeslink-a"
        var token: TokenLoad = TokenLoad.Present(Token("planted-token"))
        var trust: TrustLoad = trusted()
        var revoked = false
        var checkFails = false
        val reads = AtomicInteger()
        val builds = AtomicInteger()
        val order: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val owner =
            LinkOwner(
                OwnerPorts(
                    offMain = { offMain },
                    debuggable = false,
                    alias = { reads.incrementAndGet().let { alias } },
                    token = { reads.incrementAndGet().let { token } },
                    trust = { reads.incrementAndGet().let { trust } },
                    revoked = { reads.incrementAndGet().let { revoked } },
                    startupCheck = {
                        order += "startupCheck"
                        check(!checkFails) { "marker unreadable" }
                    },
                    log = { lines += it },
                ),
                OwnerHooks(
                    build = { Fake(builds.incrementAndGet()).also { order += "build" } },
                    stop = { it.stops.incrementAndGet() },
                    isRevoked = { it.revoked },
                    onRevoked = { link, drop -> link.onRevoked = drop },
                ),
            )
    }

    @Test
    fun `A3 no link before enrolment and for each partial or unreadable store, and a null is not cached`() {
        val cases: List<Rig.() -> Unit> =
            listOf(
                { alias = null },
                { token = TokenLoad.Missing },
                { trust = TrustLoad.Missing },
                { trust = TrustLoad.Unreadable },
                { token = TokenLoad.Unreadable },
                {
                    alias = null
                    token = TokenLoad.Missing
                },
            )
        cases.forEach { plant ->
            val rig = Rig().apply(plant)
            assertNull(rig.owner.link())
            assertEquals(0, rig.builds.get())
        }
        val rig = Rig().apply { alias = null }
        assertNull(rig.owner.link())
        rig.alias = "hermeslink-a"
        assertNotNull(rig.owner.link(), "a null was cached")
        assertEquals(1, rig.builds.get())
    }

    @Test
    fun `R4 a debuggable build gets no link and builds nothing`() {
        val builds = AtomicInteger()
        val store = Rig()
        val owner =
            LinkOwner(
                OwnerPorts({ true }, true, { store.alias }, { store.token }, { store.trust }, { false }, {}, {}),
                OwnerHooks({ Fake(builds.incrementAndGet()) }, {}, { false }, { _, _ -> }),
            )
        assertNull(owner.link())
        assertEquals(0, builds.get())
        assertNotNull(store.owner.link(), "the same stores give a link in a non-debuggable build")
    }

    @Test
    fun `A4 a set revoked flag gives no link, and a link that reached REVOKED is stopped once and dropped`() {
        val flagged = Rig().apply { revoked = true }
        assertNull(flagged.owner.link())
        assertEquals(0, flagged.builds.get())

        val rig = Rig()
        val first = checkNotNull(rig.owner.link())
        first.revoked = true
        checkNotNull(first.onRevoked).invoke()
        checkNotNull(first.onRevoked).invoke()
        rig.revoked = true
        assertNull(rig.owner.link())
        assertEquals(1, first.stops.get())
        assertTrue("link owner: dropped reason=revoked" in rig.lines)

        rig.revoked = false
        rig.alias = "hermeslink-b"
        val second = rig.owner.link()
        assertNotNull(second)
        assertNotSame(first, second)
        assertTrue(first.revoked)
        assertEquals(1, first.stops.get(), "the old link was stopped again")
    }

    @Test
    fun `A4 a REVOKED link is never handed out again even before its watcher ran`() {
        val rig = Rig()
        val first = checkNotNull(rig.owner.link())
        first.revoked = true
        val next = rig.owner.link()
        assertNotSame(first, next)
        assertEquals(1, first.stops.get())
    }

    @Test
    fun `A5 eight threads at once get one instance`() {
        val rig = Rig()
        val pool = Executors.newFixedThreadPool(THREADS)
        val go = CountDownLatch(1)
        val got = (1..THREADS).map { pool.submit<Fake?> { go.await().let { rig.owner.link() } } }
        go.countDown()
        val links = got.map { it.get(WAIT_S, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, links.toSet().size)
        assertEquals(1, rig.builds.get())
    }

    @Test
    fun `A9 on the main thread link throws before it reads anything`() {
        val rig = Rig().apply { offMain = false }
        assertThrows<IllegalStateException> { rig.owner.link() }
        assertEquals(0, rig.reads.get())
        assertEquals(emptyList<String>(), rig.order)
    }

    @Test
    fun `A10 the start-up check runs once, before the first build, and a failed check hands out nothing`() {
        val rig = Rig()
        rig.owner.link()
        rig.owner.link()
        assertEquals(listOf("startupCheck", "build"), rig.order)

        val failing = Rig().apply { checkFails = true }
        assertNull(failing.owner.link())
        assertEquals(0, failing.builds.get())
        failing.checkFails = false
        assertNotNull(failing.owner.link())
        assertEquals(listOf("startupCheck", "startupCheck", "build"), failing.order)
    }

    @Test
    fun `A11 R6 the owner's lines are fixed tokens and carry no alias, token or origin`() {
        val rig = Rig()
        rig.owner.link()
        rig.alias = null
        rig.owner.link()
        rig.alias = "hermeslink-a"
        rig.revoked = true
        rig.owner.link()
        rig.trust = TrustLoad.Unreadable
        rig.owner.link()
        val reasons = "not_enrolled|revoked|unreadable|debuggable"
        val allowed = Regex("""link owner: (built|dropped reason=revoked|none reason=($reasons))""")
        assertTrue(rig.lines.isNotEmpty())
        assertEquals(emptyList<String>(), rig.lines.filterNot { allowed.matches(it) })
        val secrets = listOf("hermeslink-a", "planted-token", "example.org", "sha256/")
        assertEquals(emptyList<String>(), rig.lines.filter { line -> secrets.any { it in line } })
    }

    private companion object {
        const val THREADS = 8
        const val WAIT_S = 10L

        fun trusted(): TrustLoad = TrustLoad.Trusted(ORIGIN, listOf("sha256/" + "A".repeat(PIN_CHARS) + "="))

        const val ORIGIN = "https://hermes.example.org"
        const val PIN_CHARS = 43
    }
}
