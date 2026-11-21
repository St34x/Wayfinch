// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * T1.381a: the router's enrolment state (PS-00 Route of `10-phone-screens.md`, AS-00 of the event matrix). A store
 * read that threw is the storage error, never the first-run input (CODE-DIFF 2); the revoked flag beats an
 * installed identity.
 */
class EnrolStateTest {
    @Test
    fun `every read maps to exactly one state`() {
        val table =
            listOf(
                EnrolRead.Unreadable to EnrolState.STORAGE_ERROR,
                EnrolRead.Facts(enrolled = false, revoked = false) to EnrolState.FIRST_RUN,
                EnrolRead.Facts(enrolled = true, revoked = false) to EnrolState.ENROLLED,
                EnrolRead.Facts(enrolled = false, revoked = true) to EnrolState.REVOKED,
                EnrolRead.Facts(enrolled = true, revoked = true) to EnrolState.REVOKED,
            )
        table.forEach { (read, state) -> assertEquals(state, enrolState(read), "$read") }
    }

    @Test
    fun `a store that cannot be read never looks like a phone that is not enrolled`() {
        assertEquals(EnrolState.STORAGE_ERROR, enrolState(EnrolRead.Unreadable))
    }

    @Test
    fun `the revoked flag wins until a new enrolment clears it`() {
        assertEquals(EnrolState.REVOKED, enrolState(EnrolRead.Facts(enrolled = true, revoked = true)))
    }

    @Test
    fun `only an installed identity without the flag is enrolled`() {
        val enrolled =
            listOf(true, false)
                .flatMap { e -> listOf(true, false).map { r -> EnrolRead.Facts(e, r) } }
                .filter { enrolState(it) == EnrolState.ENROLLED }
        assertEquals(listOf(EnrolRead.Facts(enrolled = true, revoked = false)), enrolled)
    }
}
