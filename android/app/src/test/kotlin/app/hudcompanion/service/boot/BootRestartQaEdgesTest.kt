// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service.boot

import android.content.Intent
import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.service.LinkWishStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.346 QA edges over [BootRestart] (JVM only): every broadcast re-reads the three stores (nothing is cached between
 * two runs), the rules keep their order when several fail, an identity whose `revoked()` throws is not usable, and
 * more system-looking actions are foreign. The main rows are in [BootRestartTest].
 */
class BootRestartQaEdgesTest {
    private class Flag(
        var value: Boolean,
    ) : BootOptInStore,
        LinkWishStore {
        var reads = 0

        override val enabled: Boolean get() = value.also { reads++ }
        override var wanted: Boolean
            get() = value.also { reads++ }
            set(v) {
                value = v
            }
    }

    private class Ident(
        var enrolled: Boolean = true,
        var revoked: Boolean = false,
        var revokedThrows: Boolean = false,
    ) : EnrolStarter {
        var reads = 0

        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = enrolled.also { reads++ }

        override fun revoked(): Boolean = if (revokedThrows) error("flag unreadable") else revoked

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("a boot broadcast never enrols")
    }

    private val boot = Intent.ACTION_BOOT_COMPLETED

    private fun rig(
        optIn: Flag = Flag(true),
        wish: Flag = Flag(true),
        ident: Ident = Ident(),
        starts: IntArray = IntArray(1),
    ) = BootRestart(optIn, wish, { ident }) {
        starts[0]++
        true
    }

    @Test
    fun `each run re-reads opt-in, wish and identity - a change between two broadcasts is seen`() {
        val optIn = Flag(true)
        val wish = Flag(true)
        val ident = Ident()
        val starts = IntArray(1)
        val run = rig(optIn, wish, ident, starts)
        assertEquals(BootStart.STARTED, run.run(boot))
        optIn.value = false
        assertEquals(BootStart.OPTED_OUT, run.run(boot))
        optIn.value = true
        wish.value = false
        assertEquals(BootStart.WISH_OFF, run.run(boot))
        wish.value = true
        ident.revoked = true
        assertEquals(BootStart.NOT_USABLE, run.run(boot))
        ident.revoked = false
        assertEquals(BootStart.STARTED, run.run(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(2, starts[0], "only the two fully allowed runs started the service")
    }

    @Test
    fun `an identity whose revoked flag cannot be read is not usable`() {
        val starts = IntArray(1)
        val result = rig(ident = Ident(revokedThrows = true), starts = starts).run(boot)
        assertEquals(BootStart.NOT_USABLE, result)
        assertEquals(0, starts[0])
    }

    @Test
    fun `when several rules fail the first in order answers and later stores stay unread`() {
        val wish = Flag(false)
        val ident = Ident(enrolled = false, revoked = true)
        assertEquals(BootStart.OPTED_OUT, rig(Flag(false), wish, ident).run(boot))
        assertEquals(0, wish.reads + ident.reads)
        assertEquals(BootStart.WISH_OFF, rig(Flag(true), wish, ident).run(boot))
        assertEquals(0, ident.reads)
        assertEquals(BootStart.NOT_USABLE, rig(Flag(true), Flag(true), ident).run(boot))
    }

    @Test
    fun `look-alike actions are foreign - no store is read and nothing starts`() {
        val optIn = Flag(true)
        val starts = IntArray(1)
        listOf(
            "app.hudcompanion.BOOT",
            Intent.ACTION_REBOOT,
            Intent.ACTION_USER_PRESENT,
            Intent.ACTION_MY_PACKAGE_UNSUSPENDED,
            "$boot\u0000",
            "$boot.",
            "$boot\n",
            "android.intent.action.my_package_replaced",
        ).forEach { action ->
            assertEquals(BootStart.FOREIGN, rig(optIn, starts = starts).run(action), action)
        }
        assertEquals(0, optIn.reads)
        assertEquals(0, starts[0])
    }
}
