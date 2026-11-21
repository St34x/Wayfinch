// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.IdentityLog
import app.hudcompanion.hermeslink.identity.IdentityStores
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import app.hudcompanion.hermeslink.link.state.LinkState
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * QA T1.371 on api36, the revocation as the user meets it: a real `HermesLink` over a real TLS WebSocket (the
 * MockWebServer of the T1.24h rows, client certificate from the Keystore), over the PROCESS's real stores
 * (`EnrolEntry.get`: sealed token and trust files, real `AndroidKeyStore` aliases, the real revoke wiring with the
 * T1.371 identity wipe). Only the trust anchor of the planner (a test root instead of the platform roots) and the
 * debuggable refusal of `LinkEntry` are replaced. The server really closes `4403` / answers a marked `403`;
 * nothing is scripted on the phone's side. Rows: A revoked while linked, B the next launch, C the marked 403,
 * D corrupt store files, E lone parts, F re-enrolment; G (nothing that is not a revocation may wipe) lives in
 * `RevokeOnTheWireNotRevokedInstrumentedTest`, the shared rig in `RevokeOnTheWireRig`.
 */
@RunWith(AndroidJUnit4::class)
class RevokeOnTheWireInstrumentedTest : RevokeOnTheWireRig() {
    // ---- A / B: 4403 while linked, then the next launch ---------------------------------------------------

    @Test
    fun a_serverClosesRevoked4403WhileLinked_everythingIsWiped_noReconnect_nextLaunchReadsNotEnrolled() {
        script(upgrade { it.close(CLOSE_REVOKED, "revoked") })
        val link = newLink()
        link.start()
        within("linked once") { link.state.value.connected || link.state.value.state == LinkState.REVOKED }
        within("REVOKED state") { link.state.value.state == LinkState.REVOKED }
        assertWiped()
        assertEquals("one connection so far", 1, seen.size)
        Thread.sleep(QUIET_MS) // longer than the first backoff step: a reconnect would show here
        assertEquals("the phone reconnected after the revocation", 1, seen.size)
        assertEquals(LinkState.REVOKED, link.state.value.state)

        // B: the next launch is a fresh object graph over the same disk (what a new process builds)
        val stores = IdentityStores(context, IdentityLog { })
        assertEquals(TokenLoad.Missing, stores.tokens.load())
        assertEquals(TrustLoad.Missing, stores.serverTrust.load())
        val owner = LinkEntry(context, entry, LinkEntry.Seams(entry.log, LinkTiming(), debuggable = false))
        assertNull("the link owner hands out a link to a revoked phone", owner.link())
        assertEquals("no connection from the owner", 1, seen.size)
        val second = newLink()
        second.start() // an old link object restarted in a new session must not connect either
        Thread.sleep(SETTLE_MS * 2)
        assertEquals("a restarted link connected with the dead identity", 1, seen.size)
        assertFalse(second.state.value.connected)
    }

    @Test
    fun b_processKilledAfterTheFlagBeforeTheWipe_theNextStartFinishesTheWholeWipe() {
        script(idleUpgrade())
        // step 0 only, then "kill": the flag is on disk, nothing else was erased
        val identity =
            device.leaf.publicKey.encoded.let {
                java.security.MessageDigest
                    .getInstance(
                        "SHA-256",
                    ).digest(it)
            }
        entry.revoke.flag.set(identity.joinToString("") { "%02x".format(it) })
        assertTrue(ours().isNotEmpty())
        assertTrue(entry.identity.tokens.load() is TokenLoad.Present)
        assertFalse("flag alone must already read not enrolled", entry.enrolled())
        val link = newLink()
        link.start()
        within("REVOKED after the resume") { link.state.value.state == LinkState.REVOKED }
        assertWiped()
        assertEquals("no connection on a revoked start", 0, seen.size)
    }

    // ---- C: marked 403 on the upgrade ---------------------------------------------------------------------

    @Test
    fun c_markedForbiddenOnTheUpgrade_isARevocation() {
        script(
            MockResponse()
                .setResponseCode(HTTP_FORBIDDEN)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"error\":\"device_revoked\"}"),
        )
        val link = newLink()
        link.start()
        within("REVOKED state") { link.state.value.state == LinkState.REVOKED }
        assertWiped()
        Thread.sleep(QUIET_MS)
        assertEquals("reconnect after a marked 403", 1, seen.size)
    }

    // ---- D / E: damaged and partial stores ----------------------------------------------------------------

    @Test
    fun d_corruptStoreFiles_readNotEnrolled_noCrash_noConnection() {
        script(idleUpgrade())
        val cases =
            mapOf<String, () -> Unit>(
                "token garbage" to { File(idDir, "token.bin").writeBytes(ByteArray(GARBAGE) { it.toByte() }) },
                "token empty" to { File(idDir, "token.bin").writeBytes(ByteArray(0)) },
                "trust garbage" to { File(idDir, "trust.bin").writeBytes(ByteArray(GARBAGE) { (it * 7).toByte() }) },
                "trust empty" to { File(idDir, "trust.bin").writeBytes(ByteArray(0)) },
                "trust truncated" to { File(idDir, "trust.bin").let { f -> f.writeBytes(f.readBytes().copyOf(5)) } },
                "token directory" to {
                    File(idDir, "token.bin").apply { delete() }.mkdirs()
                    Unit
                },
            )
        for ((name, damage) in cases) {
            File(idDir, "token.bin").let { if (it.isDirectory) it.delete() }
            entry.identity.tokens.save(Token("token-old"))
            entry.identity.serverTrust.save(TrustLoad.Trusted(fx.origin(), listOf(fx.rootPin())))
            assertTrue("$name: precondition enrolled", entry.enrolled())
            damage()
            notEnrolledAndQuiet(name)
        }
        File(idDir, "token.bin").let { if (it.isDirectory) it.delete() }
    }

    @Test
    fun e_partialIdentity_readsNotEnrolled() {
        script(idleUpgrade())
        // lone alias: token and trust gone
        entry.identity.tokens.wipe()
        entry.identity.serverTrust.wipe()
        assertTrue(ours().isNotEmpty())
        notEnrolledAndQuiet("lone alias")
        // alias + token, no trust
        entry.identity.tokens.save(Token("token-old"))
        notEnrolledAndQuiet("alias + token")
        // alias + trust, no token
        entry.identity.tokens.wipe()
        entry.identity.serverTrust.save(TrustLoad.Trusted(fx.origin(), listOf(fx.rootPin())))
        notEnrolledAndQuiet("alias + trust")
        // token + trust, no alias
        entry.identity.tokens.save(Token("token-old"))
        QaIdentity.deleteAll()
        notEnrolledAndQuiet("token + trust, no alias")
    }

    // ---- F: re-enrolment after the wire revocation --------------------------------------------------------

    @Test
    fun f_afterTheWireRevocationANewEnrolmentConnectsWithTheNewTokenAndTheNewCertificate() {
        script(upgrade { it.close(CLOSE_REVOKED, "revoked") })
        val first = newLink()
        first.start()
        within("REVOKED state") { first.state.value.state == LinkState.REVOKED }
        assertWiped()
        val oldLeaf = device.leaf

        // the enrolment's stores, as EnrolAttempt writes them: new alias+cert, flag cleared for the new identity
        script(idleUpgrade())
        val fresh = QaIdentity.install(fx.deviceCa, IdentityLog { })
        val spki =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(fresh.leaf.publicKey.encoded)
        assertTrue(entry.revoke.clearAfterNewEnrolment(spki.joinToString("") { "%02x".format(it) }))
        entry.revoke.armCanary()
        assertTrue(entry.identity.tokens.save(Token("token-NEW")))
        assertTrue(entry.identity.serverTrust.save(TrustLoad.Trusted(fx.origin(), listOf(fx.rootPin()))))
        assertTrue("enrolled again", entry.enrolled())
        assertNotEquals("a new key, not the old one", device.alias, fresh.alias)

        val before = seen.size
        val second = newLink() // a re-enrolment builds a new link (HermesLink KDoc)
        second.start()
        within("link up with the new identity") { second.state.value.connected }
        val request = seen[before]
        assertTrue(
            "new token sent: ${request.headers.names()}",
            (request.getHeader("Authorization") ?: "").contains("token-NEW"),
        )
        assertFalse("old token sent", (request.getHeader("Authorization") ?: "").contains("token-old"))
        assertEquals(
            "client certificate",
            listOf<java.security.cert.Certificate>(fresh.leaf),
            request.handshake?.peerCertificates,
        )
        assertNotEquals(oldLeaf, request.handshake?.peerCertificates?.firstOrNull())
        assertFalse("revoked flag cleared by the new enrolment", entry.revoke.flag.isSet())
    }
}
