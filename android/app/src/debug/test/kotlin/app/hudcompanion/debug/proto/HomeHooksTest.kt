// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.home.HomeTarget
import app.hudcompanion.home.IdleScreen
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.service.LinkChange
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * T1.357c c-3 hooks of the debug and prototype builds: the answered, revoked and link callbacks of [ProtoController]
 * reach the idle screen (the one `IdleScreen.replace` installed, T1.451) before the controller's own handling, and
 * `ProtoProcess` sets the `GlassesOwner.adapterMade` hook that the glasses factory calls with each new adapter. The
 * `ProtoProcess` build needs an Android context, so its one line is read as source; the planted negative of the
 * task (that line removed) fails the source test.
 */
class HomeHooksTest {
    private val rig = ProtoRig()
    private val heard = CopyOnWriteArrayList<String>()
    private val session =
        object : HomeTarget {
            override fun answerShown() {
                heard += "answer"
            }

            override fun revoked() {
                heard += "revoked"
            }

            override fun linkChanged(change: LinkChange) {
                heard += "link:${change.up}"
            }

            override fun end() {
                heard += "end"
            }
        }

    @AfterEach
    fun close() {
        IdleScreen.replace(null)
        rig.close()
    }

    private fun source(path: String): String = File(androidRoot, "app/src/$path").readText()

    @Test
    fun `answered, revoked and link changes of the controller reach the session, Revoked before the inner end`() {
        IdleScreen.replace(session)
        rig.controller.open { heard += "inner end" }
        rig.await("the link started") { rig.link.startThreads.isNotEmpty() }
        rig.settle()
        rig.linkUp()
        rig.settle()
        rig.link.answer("an answer")
        rig.settle()
        rig.link.status.value = LinkStatus(connected = false, started = false, state = LinkState.REVOKED)
        rig.settle()
        assertEquals(listOf("link:true", "answer", "revoked", "inner end", "link:false"), heard.toList())
    }

    @Test
    fun `ProtoProcess sets the adapter hook and the glasses factory calls it with each new adapter`() {
        val process = source("debug/kotlin/app/hudcompanion/debug/proto/ProtoProcess.kt")
        val owner = source("main/kotlin/app/hudcompanion/service/GlassesOwner.kt")
        val controller = source("debug/kotlin/app/hudcompanion/debug/proto/ProtoController.kt")
        assertTrue("GlassesOwner.adapterMade = idleHook()" in process, "ProtoProcess sets no Home hook")
        assertTrue(".also { adapterMade?.invoke(it) }" in owner, "the glasses factory calls no hook")
        assertTrue(Regex("""IdleScreen\.events\(\s*object : ConversationEvents""").containsMatchIn(controller))
        assertTrue("c.replyPage = { settings.get(SettingKeys.GLASSES_REPLY_PAGE) }" in process, "no page switch")
        assertTrue(
            File(androidRoot, "app/src/release").walkTopDown().none { it.isFile && "adapterMade" in it.readText() },
        )
    }
}
