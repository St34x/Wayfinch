// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * SEC-264b-B1: the app's enrolment seam reaches the `EnrolEntry` facade only through `TodoEntry.first` and
 * `ChatEntry.first`, so the to-do and chat wipe hooks exist before the facade's start re-run and before any enrolment
 * (the router, the boot receiver, the link start and the enrolment screen all use this seam). The behaviour is in
 * `TodoStartupWipeTest` and `ChatStartupWipeTest`.
 */
class TodoStartupRulesTest {
    private val starter = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/enroll/EnrolStarter.kt").readText()
    private val facade = Regex("""EnrolEntry\.get\(""")
    private val guarded = "TodoEntry.first(app) { ChatEntry.first(app) { EnrolEntry.get(app) } }"

    /** True when every facade lookup in [source] is the guarded one. */
    private fun allGuarded(source: String): Boolean =
        facade.findAll(source).count() == Regex(Regex.escape(guarded)).findAll(source).count()

    @Test
    fun `the starter takes the facade only after the to-do entry is built`() {
        assertEquals(1, facade.findAll(starter).count(), "one facade lookup in the starter")
        assertTrue(allGuarded(starter), "a facade lookup without the to-do entry first")
    }

    @Test
    fun `a starter that takes the facade directly is caught`() {
        assertFalse(allGuarded(starter.replace(guarded, "EnrolEntry.get(app)")), "planted negative passed")
        assertFalse(allGuarded("$starter\nval e = EnrolEntry.get(app)"), "planted negative passed")
    }
}
