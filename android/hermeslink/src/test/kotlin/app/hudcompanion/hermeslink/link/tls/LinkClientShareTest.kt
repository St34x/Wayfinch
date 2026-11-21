// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link.tls

import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** Security G4 (T1.24h, item 7): every plan of one factory shares the base client's dispatcher and pool. */
class LinkClientShareTest {
    @Test
    fun `G4 two plans of one planner share one Dispatcher and one ConnectionPool`() {
        val fx = TlsFixture()
        val planner = fx.planner()
        val a = (planner.plan(fx.inputs(fx.server)) as LinkPlan.Connect).client
        val b = (planner.plan(fx.inputs(fx.server)) as LinkPlan.Connect).client
        assertNotSame(a, b, "one client per plan")
        assertSame(a.dispatcher, b.dispatcher)
        assertSame(a.connectionPool, b.connectionPool)
        fx.server.shutdown()
    }
}
