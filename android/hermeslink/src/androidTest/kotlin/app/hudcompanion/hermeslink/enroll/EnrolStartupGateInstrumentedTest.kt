// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TokenLoad
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val WAIT_S = 10L
private const val WAIT_MS = 10_000L
private const val SETTLE_MS = 300L

/** Counts marker reads; with a [hold] latch, every read waits on it before reading (a slow store). */
private class CountingPrefs(
    private val inner: SharedPreferences,
    private val hold: CountDownLatch? = null,
) : SharedPreferences by inner {
    val reads = AtomicInteger()
    val entered = CountDownLatch(1)

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? {
        reads.incrementAndGet()
        entered.countDown()
        hold?.await(WAIT_S, TimeUnit.SECONDS)
        return inner.getString(key, defValue)
    }
}

/**
 * T1.23n item 6: `startupCheck()` runs once per process and never during an attempt ([EnrolStartupGate]). One
 * [gate] per test stands for one process; the runners built by `EdgeFixture.attempt` share it.
 */
@RunWith(AndroidJUnit4::class)
class EnrolStartupGateInstrumentedTest {
    private val fx = EdgeFixture()
    private val gate = EnrolStartupGate()

    @After
    fun cleanUp() = fx.cleanUp()

    @Test
    fun twoFirstChecksAtOnceReadTheMarkerOnceOneGetsFailedTheOtherNull() {
        val killed = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killed.alias))
        val counting = CountingPrefs(fx.prefs)
        val attempts = List(2) { fx.attempt(markerPrefs = counting, gate = gate) }
        val start = CountDownLatch(1)
        val results = CopyOnWriteArrayList<EnrolResult?>()
        val threads =
            attempts.map { attempt ->
                thread {
                    start.await(WAIT_S, TimeUnit.SECONDS)
                    results += attempt.startupCheck()
                }
            }
        start.countDown()
        threads.forEach { it.join(WAIT_MS) }
        assertEquals("marker reads", 1, counting.reads.get())
        assertEquals("results", 2, results.size)
        assertEquals(setOf(EnrolResult.Failed, null), results.toSet())
        assertFalse("the killed attempt's alias", killed.alias in fx.ours())
    }

    @Test
    fun aCheckDuringARunReadsNoStoreUntilTheRunReturnsAndLeavesTheAttemptAlone() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val inSend = CountDownLatch(1)
        val release = CountDownLatch(1)
        fx.port.duringSend = {
            inSend.countDown()
            release.await(WAIT_S, TimeUnit.SECONDS)
        }
        var stored: EnrolResult? = null
        val runner = thread { stored = fx.attempt(gate = gate).run(fx.payload, key) }
        assertTrue("the run reached its send", inSend.await(WAIT_S, TimeUnit.SECONDS))
        val counting = CountingPrefs(fx.prefs)
        var checked: EnrolResult? = EnrolResult.Failed
        val checker = thread { checked = fx.attempt(markerPrefs = counting, gate = gate).startupCheck() }
        checker.join(SETTLE_MS)
        assertFalse("the check returned at once (REV T1.23n r1 S1)", checker.isAlive)
        assertNull("the check during the run", checked)
        assertEquals("store reads during the run", 0, counting.reads.get())
        assertEquals("the attempt's marker", key.alias, EnrolMarker(fx.prefs).read())
        assertTrue("the attempt's alias", key.alias in fx.ours())
        release.countDown()
        runner.join(WAIT_MS)
        checker.join(WAIT_MS)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), stored)
        assertNull("the check after the run", checked)
        assertEquals("store reads", 0, counting.reads.get())
    }

    @Test
    fun aRunThatStartsDuringASlowFirstCheckWaitsForItAndItsAliasSurvives() {
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        val hold = CountDownLatch(1)
        val counting = CountingPrefs(fx.prefs, hold)
        var checked: EnrolResult? = EnrolResult.Failed
        val checker = thread { checked = fx.attempt(markerPrefs = counting, gate = gate).startupCheck() }
        assertTrue("the check is in its marker read", counting.entered.await(WAIT_S, TimeUnit.SECONDS))
        val inSend = CountDownLatch(1)
        fx.port.duringSend = { inSend.countDown() }
        var result: EnrolResult? = null
        val runner = thread { result = fx.attempt(gate = gate).run(fx.payload, key) }
        assertFalse("the run sent during the check", inSend.await(SETTLE_MS, TimeUnit.MILLISECONDS))
        hold.countDown()
        checker.join(WAIT_MS)
        runner.join(WAIT_MS)
        assertNull("no marker at the check", checked)
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), result)
        assertEquals("the attempt's alias", key.alias, fx.keys.activeAlias())
    }

    @Test
    fun aRunBeforeAnyCheckHandlesAKilledAttemptsMarkerBeforeWritingItsOwn() {
        fx.installed()
        assertTrue("old token", fx.tokens.save(Token(EDGE_OLD_TOKEN)))
        val killed = fx.created()
        assertTrue(EnrolMarker(fx.prefs).write(killed.alias))
        val key = fx.created()
        fx.port.answer = fx.issuedFor(key)
        var atSend: List<Any?> = emptyList()
        fx.port.duringSend = {
            val token = fx.tokens.load() is TokenLoad.Present
            atSend = listOf(token, killed.alias in fx.ours(), EnrolMarker(fx.prefs).read())
        }
        assertEquals(EnrolResult.Stored(EDGE_DEVICE_ID), fx.attempt(gate = gate).run(fx.payload, key))
        assertEquals("token (kept, T1.376a), killed alias, marker at the send", listOf(true, false, key.alias), atSend)
        assertNull("a check after the run", fx.attempt(gate = gate).startupCheck())
    }
}
