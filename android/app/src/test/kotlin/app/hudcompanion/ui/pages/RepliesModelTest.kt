// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.hermeslink.link.ReplyChannels
import app.hudcompanion.protocol.generated.ReplyChannelChannelsItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The state behind the Settings `Replies` row and its sheet (spec reply-channel section 6): what the row reads from
 * the lane's state, what the sheet lists, and that a pick sends only the set and never
 * moves the value (the server's confirming `reply.channel` does).
 */
class RepliesModelTest {
    private class Lane(
        first: ReplyChannels = ReplyChannels(),
    ) : RepliesLane {
        val flow = MutableStateFlow(first)
        val sent = mutableListOf<String>()

        override val state: StateFlow<ReplyChannels> get() = flow

        override fun set(platform: String) {
            sent += platform
        }
    }

    private val offered =
        listOf(ReplyChannelChannelsItem("telegram", "Telegram"), ReplyChannelChannelsItem("slack", "Slack"))

    private fun live(current: String) = ReplyChannels(current, offered, live = true)

    private fun model(lane: Lane?): RepliesModel {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        return RepliesModel("App", { lane }, scope, Dispatchers.Unconfined)
    }

    @Test
    fun `the row value is the label of the current channel and App for glasses`() {
        val lane = Lane(live("glasses"))
        val model = model(lane)
        val watch = model.listen {}
        assertEquals("App", model.label())
        lane.flow.value = live("telegram")
        assertEquals("Telegram", model.label())
        lane.flow.value = live("slack")
        assertEquals("Slack", model.label())
        watch.close()
    }

    @Test
    fun `a confirming state changes the value and a state naming the old channel leaves it`() {
        val lane = Lane(live("glasses"))
        val model = model(lane)
        val watch = model.listen {}
        model.pick("telegram")
        assertEquals("App", model.label(), "a refusal sends the unchanged state: the old value stays")
        lane.flow.value = live("glasses").copy(channels = offered.reversed())
        assertEquals("App", model.label())
        lane.flow.value = live("telegram")
        assertEquals("Telegram", model.label())
        watch.close()
    }

    @Test
    fun `no state yet reads no value and a state that is not live keeps the last value`() {
        val none = model(null)
        val noLink = none.listen {}
        assertNull(none.label(), "no link: no value")
        assertFalse(none.live)
        noLink.close()
        val lane = Lane()
        val model = model(lane)
        val watch = model.listen {}
        assertNull(model.label(), "the server never sent reply.channel: no value")
        assertFalse(model.live)
        lane.flow.value = live("telegram")
        assertTrue(model.live)
        lane.flow.value = lane.flow.value.copy(live = false)
        assertFalse(model.live, "the connection ended: not live")
        assertEquals("Telegram", model.label(), "the last value of this app run stays")
        watch.close()
    }

    @Test
    fun `the sheet lists App first then the channels in server order with the current one marked`() {
        val lane = Lane(live("slack"))
        val model = model(lane)
        val watch = model.listen {}
        assertEquals(
            listOf(ReplyChoice("glasses", "App"), ReplyChoice("telegram", "Telegram"), ReplyChoice("slack", "Slack")),
            model.choices(),
        )
        assertEquals(2, model.selected())
        lane.flow.value = live("glasses")
        assertEquals(0, model.selected())
        watch.close()
    }

    @Test
    fun `a pick sends the platform of its row and the value stays until the server confirms`() {
        val lane = Lane(live("glasses"))
        val model = model(lane)
        val changes = mutableListOf<String?>()
        val watch = model.listen { changes += model.label() }
        val picked = model.choices()[1]
        model.pick(picked.platform)
        assertEquals(listOf("telegram"), lane.sent)
        assertEquals("App", model.label(), "the row has not changed: no confirming frame yet")
        assertEquals(listOf<String?>("App"), changes)
        lane.flow.value = live("telegram")
        assertEquals("Telegram", model.label())
        watch.close()
    }
}
