// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.hudcompanion.glasses.text.GlassesTextState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy

/** Preferences files that outlive a "process": [files] is the disk, a new [ContextOf] is a new process over it. */
private class Disk {
    val files = mutableMapOf<String, MutableMap<String, Any?>>()

    /** How each edit was flushed, in order: `apply` (asynchronous) or `commit` (on disk when it returns). */
    val flushes = mutableListOf<String>()

    fun context(): Context = ContextOf(this)
}

private class ContextOf(
    private val disk: Disk,
) : ContextWrapper(null) {
    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String?,
        mode: Int,
    ): SharedPreferences = prefsOver(disk.files.getOrPut(checkNotNull(name)) { mutableMapOf() })

    private fun prefsOver(map: MutableMap<String, Any?>): SharedPreferences {
        val loader = javaClass.classLoader
        val editor =
            Proxy.newProxyInstance(loader, arrayOf(SharedPreferences.Editor::class.java)) { self, method, args ->
                when (method.name) {
                    "putBoolean" -> map[args[0] as String] = args[1]
                    "apply", "commit" -> disk.flushes += method.name
                    else -> error("unexpected Editor.${method.name}")
                }
                if (method.name == "commit") true else self
            } as SharedPreferences.Editor
        return Proxy.newProxyInstance(loader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean" -> map[args[0] as String] ?: args[1]
                "edit" -> editor
                else -> error("unexpected SharedPreferences.${method.name}")
            }
        } as SharedPreferences
    }
}

class GlassesWishStoreTest {
    private val disk = Disk()

    @Test
    fun `a fresh install does not want the glasses`() {
        assertFalse(GlassesWish(disk.context()).wanted)
    }

    @Test
    fun `the wish survives the death of the process that set it, and a clear survives too`() {
        GlassesWish(disk.context()).wanted = true
        assertTrue(GlassesWish(disk.context()).wanted, "a new process reads the stored wish")
        GlassesWish(disk.context()).wanted = false
        assertFalse(GlassesWish(disk.context()).wanted)
    }

    @Test
    fun `clearing the wish is written to disk before the call returns, setting it may be asynchronous`() {
        GlassesWish(disk.context()).wanted = true
        GlassesWish(disk.context()).wanted = false
        assertEquals(listOf("apply", "commit"), disk.flushes)
    }

    @Test
    fun `the glasses wish and the link wish do not touch each other`() {
        LinkWish(disk.context()).wanted = true
        assertFalse(GlassesWish(disk.context()).wanted)
        GlassesWish(disk.context()).wanted = true
        LinkWish(disk.context()).wanted = false
        assertTrue(GlassesWish(disk.context()).wanted, "Stop of the link keeps the glasses wish")
        GlassesWish(disk.context()).wanted = false
        LinkWish(disk.context()).wanted = true
        assertTrue(LinkWish(disk.context()).wanted, "forgetting the glasses leaves the link wish")
        assertEquals(setOf("wanted", "glasses_wanted"), disk.files.getValue("link_service").keys)
    }

    @Test
    fun `the policy over the stored wish connects after a restart only with a wish`() {
        val first = Process(disk)
        first.policy.connectRequested() // Connect: the wish is stored
        first.policy.onState(GlassesTextState.ERROR)
        val restarted = Process(disk) // the first process died: its timer and memory are gone
        restarted.policy.sessionOpened()
        assertEquals(1, restarted.attempts, "wish stored: the sticky restart connects")
        restarted.policy.giveUp() // Cancel or Forget
        val again = Process(disk)
        again.policy.sessionOpened()
        assertEquals(0, again.attempts, "wish cleared: the sticky restart leaves the glasses alone")
        val stopped = Process(disk)
        stopped.policy.connectRequested()
        stopped.policy.sessionClosed() // Stop keeps the wish
        val afterStop = Process(disk)
        afterStop.policy.sessionOpened()
        assertEquals(1, afterStop.attempts)
    }

    private class Process(
        disk: Disk,
    ) {
        var attempts = 0
        val policy = GlassesReconnect({ 0L }, CountingTimer(), GlassesWish(disk.context())) { attempts++ }
    }
}
