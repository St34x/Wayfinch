// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.sat.androidRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The channel of the link notification follows the setting `notifications.app_icon_badge` (off by default): which id
 * each value picks, which channels are left to delete, and (source rules, with planted negatives, since a channel is
 * only built on a device) that the badge flag is the setting's value and the importance stays low. The device rows
 * (`canShowBadge` before and after a flip) are in `LinkChannelInstrumentedTest`.
 */
class LinkChannelTest {
    private val source = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/LinkChannel.kt").readText()
    private val service = File(androidRoot, "app/src/main/kotlin/app/hudcompanion/service/LinkService.kt").readText()

    @Test
    fun `the default of the setting is off and picks the channel without a badge`() {
        assertEquals(false, SettingKeys.APP_ICON_BADGE.default)
        assertEquals(LinkChannel.ID_QUIET, LinkChannel.idFor(SettingKeys.APP_ICON_BADGE.default))
        assertEquals(LinkChannel.ID_BADGE, LinkChannel.idFor(true))
    }

    @Test
    fun `the three channel ids differ and the old one is not reused for a new meaning`() {
        val ids = listOf(LinkChannel.ID_LEGACY, LinkChannel.ID_QUIET, LinkChannel.ID_BADGE)
        assertEquals(3, ids.toSet().size)
        assertEquals("app_channel_link", LinkChannel.ID_LEGACY)
    }

    @Test
    fun `a change of the setting leaves the legacy channel and the other variant to delete, never the live one`() {
        for (badge in listOf(false, true)) {
            val live = LinkChannel.idFor(badge)
            val gone = LinkChannel.obsolete(badge)
            assertFalse(live in gone, "badge=$badge deletes its own channel")
            assertEquals(setOf(LinkChannel.ID_LEGACY, LinkChannel.idFor(!badge)), gone.toSet(), "badge=$badge")
        }
    }

    private fun problems(
        channel: String,
        service: String,
    ): List<String> =
        buildList {
            if (Regex("""setShowBadge\(badge\)""").findAll(channel).count() !=
                1
            ) {
                add("the badge flag is not the setting")
            }
            if (Regex("""setShowBadge\((true|false)\)""").containsMatchIn(channel)) add("a fixed badge flag")
            if (!channel.contains("NotificationManager.IMPORTANCE_LOW")) add("the importance is not low")
            if (Regex("""IMPORTANCE_(DEFAULT|HIGH|MIN|NONE)""").containsMatchIn(channel)) add("another importance")
            if (!service.contains("LinkChannel.ensure(context)")) add("the notification builder skips the channel")
        }

    @Test
    fun `the channel is built from the setting with low importance`() {
        assertEquals(emptyList<String>(), problems(source, service))
    }

    @Test
    fun `planted a fixed badge flag, a louder importance and a builder that skips the channel all fail the rule`() {
        val plants =
            listOf(
                Triple(source, "setShowBadge(badge)", "setShowBadge(true)"),
                Triple(source, "NotificationManager.IMPORTANCE_LOW", "NotificationManager.IMPORTANCE_DEFAULT"),
                Triple(service, "LinkChannel.ensure(context)", "\"app_channel_link\""),
            )
        plants.forEach { (text, old, new) ->
            assertTrue(old in text, "the plant site '$old' moved: the plant would test nothing")
            val planted = text.replaceFirst(old, new)
            val found = if (text === source) problems(planted, service) else problems(source, planted)
            assertTrue(found.isNotEmpty(), "a planted '$new' passed")
        }
    }
}
