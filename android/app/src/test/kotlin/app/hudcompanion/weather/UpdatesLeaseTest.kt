// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The place listener's registration (security review I-6): taken once, given back once, taken again on demand. */
class UpdatesLeaseTest {
    private class Rig(
        var accepts: Boolean = true,
    ) {
        var registered = 0
        var removed = 0
        val lease = UpdatesLease(acquire = { accepts.also { if (it) registered++ } }, release = { removed++ })
    }

    @Test
    fun `start registers once, stop removes the listener once, a second stop does nothing`() {
        val rig = Rig()
        assertTrue(rig.lease.start())
        assertTrue(rig.lease.start(), "held: still true")
        assertEquals(1, rig.registered, "one registration however often start is called")
        assertTrue(rig.lease.active)
        rig.lease.stop()
        rig.lease.stop()
        assertEquals(1, rig.removed, "the listener is removed exactly once")
        assertFalse(rig.lease.active)
    }

    @Test
    fun `after a stop the next start registers again, a refused registration holds nothing to remove`() {
        val rig = Rig()
        rig.lease.start()
        rig.lease.stop()
        assertTrue(rig.lease.start())
        assertEquals(2, rig.registered)
        val refused = Rig(accepts = false)
        assertFalse(refused.lease.start())
        refused.lease.stop()
        assertEquals(0, refused.removed, "nothing was registered, so nothing is removed")
    }

    @Test
    fun `stop before any start does nothing`() {
        val rig = Rig()
        rig.lease.stop()
        assertEquals(0, rig.removed)
        assertEquals(0, rig.registered)
    }
}
