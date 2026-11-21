// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import app.hudcompanion.enroll.EnrolStarter
import app.hudcompanion.hermeslink.enroll.EnrolResult
import app.hudcompanion.protocol.enroll.EnrolmentPayload
import app.hudcompanion.state.EnrolState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.382a (PS-00 Route, E40, E104): the router's decision over the stores' answers. The read goes through the same
 * [EnrolStarter] seam as the enrolment screen; a read that throws is a storage error, never a first run.
 */
class RouterTest {
    private class Stores(
        private val enrolled: () -> Boolean = { false },
        private val revoked: () -> Boolean = { false },
    ) : EnrolStarter {
        override fun startupCheck(): EnrolResult? = null

        override fun inProgress(): Boolean = false

        override fun enrolled(): Boolean = enrolled.invoke()

        override fun revoked(): Boolean = revoked.invoke()

        override fun start(
            parsed: EnrolmentPayload.Parsed,
            keyShown: (String) -> Unit,
        ): EnrolResult = error("the router starts no enrolment")
    }

    @Test
    fun `not enrolled and not revoked routes to the first-run enrolment screen`() {
        assertEquals(Route.ENROL_FIRST_RUN, Router.route(Stores()))
    }

    @Test
    fun `a set revoked flag routes to the revoked variant whether or not an identity is left`() {
        assertEquals(Route.ENROL_REVOKED, Router.route(Stores(revoked = { true })))
        assertEquals(Route.ENROL_REVOKED, Router.route(Stores(enrolled = { true }, revoked = { true })))
    }

    @Test
    fun `an enrolled phone routes to Home`() {
        assertEquals(Route.HOME, Router.route(Stores(enrolled = { true })))
    }

    @Test
    fun `a store that throws routes to the storage error and never to an enrolment screen or Home`() {
        val boom = { error("sealed store unreadable") }
        for (stores in listOf(
            Stores(enrolled = boom),
            Stores(revoked = boom),
            Stores(enrolled = { true }, revoked = boom),
        )) {
            assertEquals(Route.STORAGE_ERROR, Router.route(stores))
        }
    }

    @Test
    fun `only an Exception is a store fault - an Error is not swallowed`() {
        assertThrows(AssertionError::class.java) {
            Router.route(Stores(enrolled = { throw AssertionError("not a store fault") }))
        }
    }

    @Test
    fun `every enrolment state has its own route`() {
        val routes = EnrolState.entries.map { Router.route(it) }
        assertEquals(EnrolState.entries.size, routes.toSet().size)
        assertNotEquals(Route.HOME, Router.route(EnrolState.STORAGE_ERROR))
        assertEquals(Route.STORAGE_ERROR, Router.route(EnrolState.STORAGE_ERROR))
    }

    @Test
    fun `the splash hold is at most one second`() {
        assertTrue(Router.HOLD_MS in 1..1000, "hold ${Router.HOLD_MS} ms")
    }
}
