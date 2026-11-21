// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The last request wins whatever the order of `open` and `close` on the screen's controller: a Stop before any
 * start, two Stops in a row, many fast cycles ending on either call. The started count minus the stopped count is
 * the number of links left running; it must be 1 after a final open and 0 after a final close.
 */
class ProtoSessionOrderingsTest {
    private val rig = ProtoRig()

    @AfterEach
    fun close() = rig.close()

    private fun running(): Int = rig.link.startThreads.size - rig.link.stops.get()

    private fun drain() {
        rig.settle()
        Thread.sleep(DRAIN_MS)
        rig.settle()
    }

    @Test
    fun `a Stop before any open leaves nothing running and a later open starts the link`() {
        rig.controller.close()
        drain()
        assertEquals(0, rig.link.startThreads.size, "a Stop alone started the link")
        rig.controller.open { }
        rig.await("started") { rig.link.startThreads.size == 1 }
        drain()
        assertEquals(1, running(), "the open after a first Stop did not leave the link running")
    }

    @Test
    fun `two Stops in a row stop the link once`() {
        rig.controller.open { }
        rig.await("started") { rig.link.startThreads.size == 1 }
        rig.controller.close()
        rig.controller.close()
        drain()
        assertEquals(1, rig.link.stops.get(), "a double Stop stopped the link more or less than once")
        assertEquals(0, running())
    }

    @Test
    fun `many fast cycles ending on open leave exactly one running link`() {
        repeat(CYCLES) {
            rig.controller.open { }
            rig.controller.close()
        }
        rig.controller.open { }
        rig.await("the final open started a link") { running() == 1 }
        drain()
        assertEquals(1, running(), "starts=${rig.link.startThreads.size} stops=${rig.link.stops.get()}")
    }

    @Test
    fun `many fast cycles ending on close leave no running link`() {
        repeat(CYCLES) {
            rig.controller.open { }
            rig.controller.close()
        }
        drain()
        assertEquals(0, running(), "starts=${rig.link.startThreads.size} stops=${rig.link.stops.get()}")
    }

    @Test
    fun `a Stop right after each open and then a last open ends with the link running`() {
        repeat(CYCLES) {
            rig.controller.open { }
            Thread.sleep(it % JITTER_MS.toInt() + 1L)
            rig.controller.close()
        }
        rig.controller.open { }
        rig.await("the final open started a link") { running() == 1 }
        drain()
        assertEquals(1, running(), "starts=${rig.link.startThreads.size} stops=${rig.link.stops.get()}")
    }

    private companion object {
        const val CYCLES = 100
        const val DRAIN_MS = 200L
        const val JITTER_MS = 5L
    }
}
