// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.hermeslink.link.LinkStatus
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.374 R1-4 on the controller: a returned network (`LinkService` -> `LinkSession.retryNow()`) reaches the started
 * link's `retryNow()` once per call; never before the link started, never after `Stop`, and never while the link is
 * connected (review T1.375 I2: a failing store read inside `retryNow()` would overwrite `connected`).
 */
class ProtoRetryNowTest {
    private val rig = ProtoRig()

    @AfterEach
    fun close() = rig.close()

    /** Opens the session and waits until the started link takes a retry (the controller's `live` is set). */
    private fun started() {
        rig.controller.open()
        rig.await("a started link takes the retry") {
            rig.controller.retryNow()
            rig.link.retries.get() > 0
        }
    }

    @Test
    fun `no session or a closed one passes nothing on`() {
        rig.controller.retryNow()
        assertEquals(0, rig.link.retries.get(), "before open")
        started()
        rig.controller.close()
        val before = rig.link.retries.get()
        repeat(3) { rig.controller.retryNow() }
        assertEquals(before, rig.link.retries.get(), "after Stop")
    }

    @Test
    fun `a started link that is not connected takes one retry per call`() {
        started()
        val before = rig.link.retries.get()
        repeat(3) { rig.controller.retryNow() }
        assertEquals(before + 3, rig.link.retries.get())
    }

    @Test
    fun `a connected link is left alone and takes retries again after the drop`() {
        started()
        val before = rig.link.retries.get()
        rig.linkUp()
        repeat(3) { rig.controller.retryNow() }
        assertEquals(before, rig.link.retries.get(), "retryNow reached a connected link")
        rig.link.status.value = LinkStatus(started = true)
        rig.controller.retryNow()
        assertEquals(before + 1, rig.link.retries.get())
    }
}
