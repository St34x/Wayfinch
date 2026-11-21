// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import app.hudcompanion.hermeslink.identity.TrustLoad
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.371 "Enrolled or not": only an identity that could connect (not revoked, an alias, a `Present` token, a `Trusted`
 * record) is enrolled; a revoked, partial, unreadable or throwing store is not, so the enrolment screen opens.
 * Planted negatives: the old T1.23m answers (a lone alias, an unreadable store, a throw, a revoked phone with its
 * identity kept) must all read as not enrolled.
 */
class EnrolledTest {
    private val trusted = TrustLoad.Trusted("https://good.example", listOf("sha256/" + "A".repeat(43) + "="))
    private val token = TokenLoad.Present(Token("t"))
    private val no = { false }

    @Test
    fun `a complete identity that is not revoked is enrolled`() {
        assertTrue(isEnrolled({ "alias" }, { token }, { trusted }, no))
    }

    @Test
    fun `nothing anywhere is not enrolled`() {
        assertFalse(isEnrolled({ null }, { TokenLoad.Missing }, { TrustLoad.Missing }, no))
    }

    @Test
    fun `a revoked phone is not enrolled even with its whole identity kept`() {
        assertFalse(isEnrolled({ "alias" }, { token }, { trusted }, { true }))
    }

    @Test
    fun `a lone alias, token or trust record is not enrolled`() {
        assertFalse(isEnrolled({ "alias" }, { TokenLoad.Missing }, { TrustLoad.Missing }, no))
        assertFalse(isEnrolled({ "alias" }, { TokenLoad.Missing }, { trusted }, no))
        assertFalse(isEnrolled({ null }, { token }, { trusted }, no))
        assertFalse(isEnrolled({ "alias" }, { token }, { TrustLoad.Missing }, no))
    }

    @Test
    fun `an unreadable store is not enrolled`() {
        assertFalse(isEnrolled({ "alias" }, { TokenLoad.Unreadable }, { trusted }, no))
        assertFalse(isEnrolled({ "alias" }, { token }, { TrustLoad.Unreadable }, no))
    }

    @Test
    fun `a read that throws is not enrolled`() {
        assertFalse(isEnrolled({ error("keystore") }, { token }, { trusted }, no))
        assertFalse(isEnrolled({ "alias" }, { error("file") }, { trusted }, no))
        assertFalse(isEnrolled({ "alias" }, { token }, { error("file") }, no))
        assertFalse(isEnrolled({ "alias" }, { token }, { trusted }, { error("prefs") }))
    }
}
