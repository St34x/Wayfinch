// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.service.LinkChange
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * T1.377b R4-5: the session tells its owner when the server link comes up (`welcome`) and when it drops, once per
 * change and with the link's state; a status that changes in another field says nothing.
 */
class ProtoLinkChangeTest {
    private val rig = ProtoRig()
    private val changes = CopyOnWriteArrayList<LinkChange>()

    @AfterEach
    fun close() = rig.close()

    /** Opens the session and waits until the link is started, so its status collector runs. */
    private fun started() {
        rig.controller.open()
        rig.await("the link started") { rig.link.startThreads.isNotEmpty() }
        rig.settle()
    }

    private fun status(value: LinkStatus) {
        rig.link.status.value = value
        rig.settle()
    }

    @Test
    fun `up and down are reported once each with the state of the link`() {
        rig.controller.watchLink { changes += it }
        started()
        status(LinkStatus(connected = true, started = true))
        status(LinkStatus(connected = false, started = true, state = LinkState.NO_CONNECTION))
        status(LinkStatus(connected = true, started = true))
        status(LinkStatus(connected = false, started = false, state = LinkState.REVOKED))
        assertEquals(
            listOf(
                LinkChange(true, LinkState.NO_CONNECTION),
                LinkChange(false, LinkState.NO_CONNECTION),
                LinkChange(true, LinkState.NO_CONNECTION),
                LinkChange(false, LinkState.REVOKED),
            ),
            changes,
        )
    }

    @Test
    fun `a status that keeps the connection reports nothing`() {
        rig.controller.watchLink { changes += it }
        started()
        status(LinkStatus(started = true))
        status(LinkStatus(started = true, state = LinkState.ACCESS_DENIED))
        status(LinkStatus(connected = true, started = true))
        status(LinkStatus(connected = true, started = true, fault = null))
        status(LinkStatus(connected = true, started = false))
        assertEquals(listOf(LinkChange(true, LinkState.NO_CONNECTION)), changes)
    }

    @Test
    fun `a controller nobody watches takes a status without a callback`() {
        started()
        status(LinkStatus(connected = true))
        assertEquals(emptyList<LinkChange>(), changes)
    }
}
