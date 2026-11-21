// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.enroll.EnrolRun
import app.hudcompanion.enroll.EnrolScreenState
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.345 (operator 2026-11-04): the `POST_NOTIFICATIONS` ask is made on the enrolment success screen; the Settings ->
 * Link page asks once as the fallback; a held permission is never asked for; the two asks never double up.
 */
class NotificationAskTest {
    private class Asked(
        override var notificationAsked: Boolean = false,
    ) : NotificationAskStore

    private val success = EnrolScreenState.Success("dev-1", "F1NG")

    @Test
    fun `the success screen asks when the permission is missing`() {
        assertTrue(askAtEnrolSuccess(success, granted = false, askedForThisAttempt = false))
    }

    @Test
    fun `the success screen does not ask when the permission is held`() {
        assertFalse(askAtEnrolSuccess(success, granted = true, askedForThisAttempt = false))
    }

    @Test
    fun `the success screen asks once per attempt`() {
        assertFalse(askAtEnrolSuccess(success, granted = false, askedForThisAttempt = true))
    }

    @Test
    fun `no other enrolment state asks`() {
        listOf(
            EnrolScreenState.Waiting(null),
            EnrolScreenState.Waiting("F1NG"),
            EnrolScreenState.Input(ready = true),
            EnrolScreenState.Busy,
            EnrolScreenState.Failed,
            EnrolScreenState.AttemptFailed,
            EnrolScreenState.AskNewLink,
            EnrolScreenState.NotUsable,
            EnrolScreenState.Enrolled,
            EnrolScreenState.StartupFailed,
        ).forEach { assertFalse(askAtEnrolSuccess(it, granted = false, askedForThisAttempt = false), "$it") }
    }

    @Test
    fun `a new attempt has not asked yet`() {
        assertFalse(EnrolRun().notificationAsked)
    }

    @Test
    fun `the settings page asks once with the link on and the permission missing`() {
        val store = Asked()
        assertTrue(askAtSettings(wanted = true, granted = false, store = store))
        assertTrue(store.notificationAsked)
        assertFalse(askAtSettings(wanted = true, granted = false, store = store), "a second ask")
    }

    @Test
    fun `the settings page does not ask when the permission is held and keeps the ask for later`() {
        val store = Asked()
        assertFalse(askAtSettings(wanted = true, granted = true, store = store))
        assertFalse(store.notificationAsked)
    }

    @Test
    fun `the settings page does not ask while the link is off`() {
        val store = Asked()
        assertFalse(askAtSettings(wanted = false, granted = false, store = store))
        assertFalse(store.notificationAsked)
    }

    @Test
    fun `the enrolment ask does not use up the settings fallback`() {
        val store = Asked()
        val attemptAsked = askAtEnrolSuccess(success, granted = false, askedForThisAttempt = false)
        assertTrue(attemptAsked)
        // refused or dismissed there: the page still asks once, then never again
        assertTrue(askAtSettings(wanted = true, granted = false, store = store))
        assertFalse(askAtSettings(wanted = true, granted = false, store = store))
    }

    @Test
    fun `allowed on the success screen the settings page never asks`() {
        val store = Asked()
        assertTrue(askAtEnrolSuccess(success, granted = false, askedForThisAttempt = false))
        assertFalse(askAtSettings(wanted = true, granted = true, store = store)) // the user allowed it
        assertFalse(store.notificationAsked)
    }
}
