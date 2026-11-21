// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.SharedPreferences
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LinkParts
import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.LinkTiming
import app.hudcompanion.hermeslink.link.WaitScheduler
import app.hudcompanion.hermeslink.link.revoke.RevokeWiring
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.tls.LinkClientFactory
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.hermeslink.link.tls.LinkPlanner
import app.hudcompanion.protocol.generated.HelloGlasses
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * T1.376b (review T1.411 I-3, I-4): [LINK_RETRY_FLOOR_MS], which Home's Try again and the network trigger count on, is
 * the real `HermesLink.retryNow()` floor on the link's own clock: a call 1 ms before it after an attempt is dropped
 * (no store read), a call at it makes one attempt. The link is real (public parts, stores that read empty, so no
 * socket opens); an attempt is seen as a store read. Planted negative: `LINK_RETRY_FLOOR_MS` below the link's floor
 * (4 s) -> the call "at the floor" is dropped -> red.
 */
class LinkRetryFloorTest {
    @TempDir
    lateinit var dir: File

    private val reads = AtomicInteger()
    private val nanos = AtomicLong(START_NS)
    private lateinit var link: HermesLink

    @AfterEach
    fun close() {
        runCatching { link.stop() }
    }

    @Test
    fun `the app's floor is the link's floor`() {
        link = realLink()
        link.start()
        assertEquals(1, reads.get(), "the start's attempt")
        link.retryNow() // an attempt: the floor starts now
        assertEquals(2, reads.get(), "the first retryNow made an attempt")
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(LINK_RETRY_FLOOR_MS - 1))
        link.retryNow()
        assertEquals(2, reads.get(), "a call inside the floor read the stores")
        nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1))
        link.retryNow()
        assertEquals(3, reads.get(), "a call at LINK_RETRY_FLOOR_MS was dropped: the link's floor is longer")
    }

    private fun realLink(): HermesLink {
        val inputs = {
            reads.incrementAndGet()
            LinkInputs(TrustLoad.Missing, TokenLoad.Missing, null)
        }
        val parts =
            LinkParts(
                LinkSource(inputs, LinkPlanner(LinkClientFactory(), Instant::now)),
                RevokeWiring(emptyPrefs(), emptyTokens(), RevocationLog { }),
                HelloInfo("0.0.0", "none", HelloGlasses("none", "none")),
                SessionLog { },
            )
        return HermesLink(parts, LinkTiming(nanos = nanos::get, waits = WaitScheduler { _, _ -> }))
    }

    /** Preferences that read empty: no flag, no canary, no wipe mark (a first start of an unenrolled app). */
    private fun emptyPrefs(): SharedPreferences =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, _ ->
            check(method.name == "getString") { "unexpected SharedPreferences.${method.name}" }
            null
        } as SharedPreferences

    /** A real `TokenStore` over a file that does not exist (loads `Missing`); its constructors are module-internal. */
    private fun emptyTokens(): TokenStore {
        val sealer =
            object : Sealer {
                override fun seal(plain: ByteArray): ByteArray = error("never used: no token file")

                override fun open(sealed: ByteArray): ByteArray = error("never used: no token file")

                override fun destroy() = Unit
            }
        val fileClass = Class.forName("app.hudcompanion.hermeslink.identity.SealedFile")
        val file =
            fileClass.declaredConstructors
                .first { it.parameterCount == FILE_PARAMS }
                .apply { isAccessible = true }
                .newInstance(File(dir, "token.bin"), sealer, IdentityLog { }, "token")
        return TokenStore::class.java.declaredConstructors
            .first { it.parameterTypes.contentEquals(arrayOf(fileClass)) }
            .apply { isAccessible = true }
            .newInstance(file) as TokenStore
    }

    private companion object {
        const val FILE_PARAMS = 4
        const val START_NS = 1_000_000_000_000L
    }
}
