// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import android.content.Context
import app.hudcompanion.glasses.gate.CaseInbound
import app.hudcompanion.glasses.port.CaseInfo
import app.hudcompanion.glasses.text.link.LinkSupervisor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A raw `0x81` payload at the gate's case sink and the adapter's hooks: a caseInfo gives one line and one port event,
 * only while owner.
 */
class CaseHooksTest {
    private val lines = mutableListOf<String>()
    private val cases = mutableListOf<CaseInfo>()
    private var owner = true
    private val link = LinkSupervisor({ 0L }, { _, _ -> {} }, {}) {}

    private val events =
        object : DriverEvents {
            override fun battery(
                level: Int,
                charging: Boolean,
            ) = Unit

            override fun touch(
                gesture: String,
                source: Int?,
            ) = Unit

            override fun sysEvent(
                type: Int,
                source: Int?,
            ): String? = null

            override fun frameAllowed(
                serviceId: Int,
                command: Int,
            ) = Unit

            override fun textPathUsed() = Unit

            override fun caseInfo(info: CaseInfo) {
                cases += info
            }
        }

    private val hooks =
        object : ForwardingHooks() {
            override val context: Context get() = error("no context in a JVM test")
            override val supervisor: LinkSupervisor get() = link
            override val port: DriverEvents get() = events

            override fun isOwner(): Boolean = owner

            override fun line(text: String) {
                lines += text
            }
        }

    /** The driver's `0x81` sink as `G2GlassesText` installs it: the gate decodes, the hooks get the typed caseInfo. */
    private val sink = CaseInbound { hooks.caseInfo(it) }

    /** even-g2-protocol `RX_CASE_PUSH` payload: `{1: 1, 2: 0x40, 3: {1: 70, 3: 1, 4: 1}}`. */
    private val push = byteArrayOf(0x08, 0x01, 0x10, 0x40, 0x1A, 0x06, 0x08, 0x46, 0x18, 0x01, 0x20, 0x01)

    @Test
    fun `a caseInfo push gives one case line and one CaseInfo for the port`() {
        sink.accept(push)
        assertEquals(listOf("glasses: case in_case=1 lid_raw=1 case_battery=70 case_charging=0 error=0"), lines)
        assertEquals(listOf(CaseInfo(70, false, 1, true, 0)), cases)
    }

    @Test
    fun `another 0x81 shape and a payload after the hand-over give nothing`() {
        sink.accept(byteArrayOf(0x08, 0x02, 0x10, 0x40))
        owner = false
        sink.accept(push)
        assertEquals(emptyList<String>(), lines)
        assertEquals(emptyList<CaseInfo>(), cases)
    }
}
