// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service.boot

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.LinkWishStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/**
 * T1.346 (SAT-PL-80, -83; SEC-SPEC-17 rule part): the rules of one boot or update broadcast. Opted out, the link
 * switched off, a phone that is not enrolled, a revoked one or an identity read that throws: nothing starts. Opted in,
 * wish on and enrolled: one start. A foreign action reads no store; no rule writes the wish. The opt-in is OFF on a
 * fresh install. The device rows are in `BootRestartInstrumentedTest`.
 */
class BootRestartTest {
    private class OptIn(
        private val value: Boolean,
    ) : BootOptInStore {
        var reads = 0

        override val enabled: Boolean get() = value.also { reads++ }
    }

    private class Wish(
        private var value: Boolean,
    ) : LinkWishStore {
        var reads = 0
        var writes = 0

        override var wanted: Boolean
            get() = value.also { reads++ }
            set(v) {
                writes++
                value = v
            }
    }

    private class Identity(
        private val enrolled: Boolean = true,
        private val revoked: Boolean = false,
        private val throws: Boolean = false,
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = if (throws) error("store unreadable") else enrolled

        override fun revoked(): Boolean = revoked

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("a boot broadcast never enrols")
    }

    private class Rig(
        optedIn: Boolean = true,
        wanted: Boolean = true,
        identity: Identity = Identity(),
        refused: Boolean = false,
    ) {
        val optIn = OptIn(optedIn)
        val wish = Wish(wanted)
        var identityReads = 0
        var starts = 0
        val boot =
            BootRestart(optIn, wish, { identity.also { identityReads++ } }) {
                starts++
                !refused
            }
    }

    private val actions = listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)

    @Test
    fun `opted in, link wanted, enrolled - each system action starts the service once`() {
        actions.forEach { action ->
            val rig = Rig()
            assertEquals(BootStart.STARTED, rig.boot.run(action))
            assertEquals(1, rig.starts, action)
            assertEquals(0, rig.wish.writes, "a boot never writes the wish")
        }
    }

    @Test
    fun `opted out - nothing starts and neither the wish nor the identity is read`() {
        actions.forEach { action ->
            val rig = Rig(optedIn = false)
            assertEquals(BootStart.OPTED_OUT, rig.boot.run(action))
            assertEquals(0, rig.starts)
            assertEquals(0, rig.wish.reads)
            assertEquals(0, rig.identityReads)
        }
    }

    @Test
    fun `the link switched off - nothing starts and the identity is not read`() {
        val rig = Rig(wanted = false)
        assertEquals(BootStart.WISH_OFF, rig.boot.run(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(0, rig.starts)
        assertEquals(0, rig.identityReads)
        assertEquals(0, rig.wish.writes)
    }

    @Test
    fun `revoked - nothing starts`() {
        actions.forEach { action ->
            val rig = Rig(identity = Identity(revoked = true))
            assertEquals(BootStart.NOT_USABLE, rig.boot.run(action))
            assertEquals(0, rig.starts, "a revoked phone started the link on $action")
            assertEquals(0, rig.wish.writes)
        }
    }

    @Test
    fun `not enrolled or an unreadable identity - nothing starts`() {
        listOf(Identity(enrolled = false), Identity(throws = true)).forEach { identity ->
            val rig = Rig(identity = identity)
            assertEquals(BootStart.NOT_USABLE, rig.boot.run(Intent.ACTION_BOOT_COMPLETED))
            assertEquals(0, rig.starts)
        }
    }

    @Test
    fun `a foreign or missing action reads no store and starts nothing`() {
        val foreign =
            listOf(
                null,
                "",
                "x.Y",
                Intent.ACTION_LOCKED_BOOT_COMPLETED,
                Intent.ACTION_PACKAGE_REPLACED,
                "android.intent.action.QUICKBOOT_POWERON",
                Intent.ACTION_BOOT_COMPLETED.lowercase(),
                " ${Intent.ACTION_BOOT_COMPLETED}",
            )
        foreign.forEach { action ->
            val rig = Rig()
            assertEquals(BootStart.FOREIGN, rig.boot.run(action), "action '$action'")
            assertEquals(0, rig.starts)
            assertEquals(0, rig.optIn.reads + rig.wish.reads + rig.identityReads)
        }
    }

    @Test
    fun `the receiver acts on exactly the two system actions`() {
        assertEquals(actions.toSet(), BootRestart.ACTIONS)
    }

    @Test
    fun `a start the platform refuses is reported and the wish is kept`() {
        val rig = Rig(refused = true)
        assertEquals(BootStart.REFUSED, rig.boot.run(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(1, rig.starts)
        assertEquals(0, rig.wish.writes)
    }

    @Test
    fun `the opt-in is off on a fresh install and an off is written synchronously`() {
        assertFalse(BootOptIn.DEFAULT)
        val prefs = Prefs()
        assertFalse(BootOptIn(prefs.context()).enabled, "a fresh install is opted in")
        BootOptIn(prefs.context()).enabled = true
        assertTrue(BootOptIn(prefs.context()).enabled)
        BootOptIn(prefs.context()).enabled = false
        assertFalse(BootOptIn(prefs.context()).enabled)
        assertEquals(listOf("apply", "commit"), prefs.flushes)
    }
}

/** Preferences files over a map; [context] is a new process over the same "disk". */
private class Prefs {
    val files = mutableMapOf<String, MutableMap<String, Any?>>()
    val flushes = mutableListOf<String>()

    fun context(): Context =
        object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this

            override fun getSharedPreferences(
                name: String?,
                mode: Int,
            ): SharedPreferences = over(files.getOrPut(checkNotNull(name)) { mutableMapOf() })
        }

    private fun over(map: MutableMap<String, Any?>): SharedPreferences {
        val loader = javaClass.classLoader
        val editor =
            Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
                when (method.name) {
                    "putBoolean" -> map[args[0] as String] = args[1]
                    "apply", "commit" -> flushes += method.name
                    else -> error("unexpected Editor.${method.name}")
                }
                if (method.name == "commit") true else self
            } as SharedPreferences.Editor
        return Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean" -> map[args[0] as String] ?: args[1]
                "edit" -> editor
                else -> error("unexpected SharedPreferences.${method.name}")
            }
        } as SharedPreferences
    }
}
