// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.glasses.page.GlassesPicture
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.GlassesTextState
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.state.LinkState
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.263 (security S-1): a revocation leaves no answer of the old identity for the Home preview to draw, whatever the
 * glasses' link. With the glasses away the last page used to stay (the lens clear runs only while connected), so a new
 * enrolment in the same process showed the old answer in grey. Planted negative: `revoked()` without `dropPages()`.
 */
class ProtoRevokeDropsPageTest {
    private val rig = ProtoRig()

    @AfterEach
    fun close() = rig.close()

    private fun answerOnTheLens() {
        rig.controller.open()
        rig.await("link started") { rig.link.startThreads.isNotEmpty() }
        rig.controller.connectGlasses()
        rig.await("adapter built") { rig.adapters.isNotEmpty() }
        rig.await("connect called") { rig.fake.calls.any { it.kind == FakeGlassesText.Kind.CONNECT } }
        rig.fake.setState(GlassesTextState.CONNECTED)
        rig.linkUp()
        rig.link.answer(ANSWER)
        rig.await("the answer on the lens") { rig.glasses.lastPage == GlassesPicture.textWall(ANSWER) }
    }

    private fun revoke() {
        rig.link.status.value = LinkStatus(LinkState.REVOKED)
        rig.await("revoked") { rig.controller.revoked }
        rig.settle()
    }

    @Test
    fun `revoked while the glasses are away keeps no page`() {
        answerOnTheLens()
        rig.fake.setState(GlassesTextState.DISCONNECTED)
        rig.settle()
        assertEquals(GlassesPicture.textWall(ANSWER), rig.glasses.lastPage, "away: the last page stays before")
        revoke()
        assertNull(rig.glasses.lastPage, "revoked: the old identity's answer is gone")
        assertNull(rig.glasses.picture.value)
        assertTrue(rig.fake.calls.none { it.kind == FakeGlassesText.Kind.CLEAR }, "no lens call while away")
    }

    @Test
    fun `revoked while connected clears the lens and keeps no answer`() {
        answerOnTheLens()
        revoke()
        assertTrue(rig.fake.calls.any { it.kind == FakeGlassesText.Kind.CLEAR }, "the lens is cleared")
        val kept = listOfNotNull(rig.glasses.lastPage, rig.glasses.picture.value)
        assertTrue(kept.all { it == GlassesPicture.empty() }, "no answer kept: $kept")
    }

    private companion object {
        const val ANSWER = "the old identity's last answer"
    }
}
