// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.revoke

import android.content.Context
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.core.revoke.RevocationLog
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.KeystoreSealer
import app.hudcompanion.hermeslink.identity.SealedFile
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TokenStore
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.LinkParts
import app.hudcompanion.hermeslink.link.LinkSource
import app.hudcompanion.hermeslink.link.session.HelloInfo
import app.hudcompanion.hermeslink.link.session.SessionLog
import app.hudcompanion.hermeslink.link.tls.DeviceTlsFixture
import app.hudcompanion.hermeslink.link.tls.LinkInputs
import app.hudcompanion.protocol.generated.HelloGlasses
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * T1.24h item 10, the instrumented canary row (SF-3 (4), SEC residual R-5): a damaged preference XML of a real
 * `SharedPreferences` under a name this process has not opened (unique per run: `getSharedPreferences` keeps one
 * instance per name and would not read the file again) reads as an empty map, and the facade over it with a stored
 * token makes no attempt and shows `FLAG_UNREADABLE`. The file is a copy of one AOSP wrote for `armCanary()`, cut in
 * half; the uncut copy is the control (the path is the one AOSP reads, the canary survives, the facade connects).
 */
@RunWith(AndroidJUnit4::class)
class RevokePrefsInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val run = UUID.randomUUID().toString().replace("-", "")
    private val dir = File(context.filesDir, "i10-$run").apply { mkdirs() }
    private val sealer = KeystoreSealer("hermeslink-i10-$run")
    private val tokens = TokenStore(SealedFile(File(dir, "token.bin"), sealer, IdentityLog { }, "token"))
    private val fx = DeviceTlsFixture().apply { serve() }
    private val names = mutableListOf<String>()
    private val links = mutableListOf<HermesLink>()

    @After
    fun cleanUp() {
        links.forEach { link -> thread(isDaemon = true, name = "i10-stop") { link.stop() }.join(STOP_MS) }
        fx.server.shutdown()
        tokens.wipe()
        sealer.destroy()
        dir.delete()
        names.forEach { context.deleteSharedPreferences(it) }
    }

    private fun freshName(): String = "link-i10-$run-${names.size}".also { names += it }

    private fun fileOf(name: String) = File(context.dataDir, "shared_prefs/$name.xml")

    /** The bytes AOSP wrote for a preference file whose only entry is the canary (`armCanary()`, a `commit()`). */
    private fun armedFileBytes(): ByteArray {
        val name = freshName()
        RevokeWiring(context.getSharedPreferences(name, Context.MODE_PRIVATE), tokens, RevocationLog { }).armCanary()
        val file = fileOf(name)
        assertTrue("AOSP keeps the preference file at ${file.path}", file.isFile)
        return file.readBytes()
    }

    /** Writes [bytes] as the file of a name no instance of this process has opened, then opens it. */
    private fun openedOver(bytes: ByteArray): SharedPreferences {
        val name = freshName()
        fileOf(name).writeBytes(bytes)
        return context.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    private fun facade(prefs: SharedPreferences): HermesLink {
        val wiring = RevokeWiring(prefs, tokens, RevocationLog { })
        val stored = TrustLoad.Trusted(fx.origin(), listOf(fx.rootPin()))
        val inputs = { LinkInputs(stored, tokens.load(), fx.identity()) }
        val hello = HelloInfo("0.1.0", "sha256:" + "a".repeat(HASH_HEX), HelloGlasses("G2", "1.2.3"))
        val parts = LinkParts(LinkSource(inputs, fx.planner()), wiring, hello, SessionLog { })
        return HermesLink(parts).also { links += it }
    }

    @Test
    fun aDamagedPreferenceXmlReadsEmptyAndTheFacadeMakesNoAttemptWithFlagUnreadable() {
        assertTrue(tokens.save(fx.token))
        val armed = armedFileBytes()
        val prefs = openedOver(armed.copyOf(armed.size / 2))
        val refuted = "SEC R-5 refuted: AOSP does not read a damaged preference XML as an empty map"
        assertEquals(refuted, emptyMap<String, Any?>(), prefs.all)
        val link = facade(prefs)
        link.start()
        assertEquals(LinkFault.FLAG_UNREADABLE, link.state.value.fault)
        assertNull("no request reached the server", fx.server.takeRequest(QUIET_S, TimeUnit.SECONDS))
        assertEquals("DNS lookups", 0, fx.dnsCalls.get())
        assertEquals("sockets", 0, fx.socketCalls.get())
        assertTrue("token kept", tokens.load() is TokenLoad.Present)
        assertFalse("nothing written over the damaged file", prefs.contains("revoked_identity"))
    }

    @Test
    fun controlTheUncutCopyKeepsTheCanaryAndTheFacadeConnects() {
        assertTrue(tokens.save(fx.token))
        val prefs = openedOver(armedFileBytes())
        assertEquals(mapOf("link_canary" to "1"), prefs.all)
        fx.server.enqueue(MockResponse().withWebSocketUpgrade(AnsweringListener()))
        val link = facade(prefs)
        link.start()
        assertNotNull("the facade connected", fx.server.takeRequest(QUIET_S, TimeUnit.SECONDS))
        assertNull(link.state.value.fault)
    }

    private companion object {
        const val HASH_HEX = 64
        const val QUIET_S = 3L
        const val STOP_MS = 5_000L
    }
}

/**
 * The server side answers the client's close, so the close handshake ends and `MockWebServer.shutdown()` does not
 * wait on an open socket (KB `mockwebserver-websocket-must-answer-close.md`).
 */
private class AnsweringListener : WebSocketListener() {
    override fun onClosing(
        webSocket: WebSocket,
        code: Int,
        reason: String,
    ) {
        webSocket.close(code, null)
    }
}
