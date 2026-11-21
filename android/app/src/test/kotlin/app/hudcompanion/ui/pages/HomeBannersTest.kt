// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.shell.kit.KitGlyph.CLOUD_OFF
import app.hudcompanion.shell.kit.KitGlyph.ERROR
import app.hudcompanion.shell.kit.KitGlyph.HELP
import app.hudcompanion.shell.kit.KitGlyph.LINK_OFF
import app.hudcompanion.shell.kit.KitGlyph.NOTIFICATIONS_OFF
import app.hudcompanion.shell.kit.KitGlyph.SYSTEM_UPDATE
import app.hudcompanion.state.BannerKind
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.BannerButton.ENROL_AGAIN
import app.hudcompanion.ui.pages.BannerButton.KEEP_TRYING
import app.hudcompanion.ui.pages.BannerButton.TRY_AGAIN
import app.hudcompanion.ui.pages.BannerGo.ABOUT
import app.hudcompanion.ui.pages.BannerGo.LINK
import app.hudcompanion.ui.pages.BannerGo.NOTIFICATIONS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * T1.383b, the model of Home's banner slot (`10-phone-screens.md` 7.1): the card of every banner kind (icon, words,
 * row or action, target, buttons) written out from the table, not read from the code; the facts the slot hands the
 * selector; the English texts behind the keys (UX-APP-110); and the icon copies against the approved glyph json.
 * The selector's own rules (priority, 5 s gap, 30 s delays) are `BannerSelectorTest`'s.
 */
class HomeBannersTest {
    private fun root(name: String) = File(androidRoot, name)

    private fun action(
        id: BannerButton,
        label: Int,
    ) = BannerAction(id, label)

    @Test
    fun `the two action banners name their icon, words, colour and buttons`() {
        val lapsed = bannerCardOf(BannerKind.LAPSED)
        assertEquals(ERROR, lapsed.glyph)
        assertEquals(R.string.app_banner_lapsed_title, lapsed.title)
        assertEquals(R.string.app_banner_lapsed_body, lapsed.body)
        assertTrue(lapsed.critical)
        assertEquals(action(TRY_AGAIN, R.string.app_banner_try_again), lapsed.secondary)
        assertEquals(action(ENROL_AGAIN, R.string.app_banner_enrol_again), lapsed.primary)
        assertNull(lapsed.go)
        val long = bannerCardOf(BannerKind.LONG_OUTAGE)
        assertEquals(HELP, long.glyph)
        assertEquals(R.string.app_banner_long_outage_title, long.title)
        assertEquals(R.string.app_banner_long_outage_body, long.body)
        assertEquals(action(KEEP_TRYING, R.string.app_action_keep_trying), long.secondary)
        assertEquals(action(ENROL_AGAIN, R.string.app_action_reenrol), long.primary)
        assertNull(long.go)
        assertFalse(long.critical)
    }

    @Test
    fun `the row banners name their icon, words and target`() {
        val rows =
            mapOf(
                BannerKind.UPDATE to
                    listOf(SYSTEM_UPDATE, R.string.app_banner_update_title, R.string.app_banner_update_body, ABOUT),
                BannerKind.STOPPED to
                    listOf(LINK_OFF, R.string.app_banner_stopped_title, R.string.app_banner_stopped_body, LINK),
                BannerKind.NOT_RUNNING to
                    listOf(LINK_OFF, R.string.app_banner_not_running_title, R.string.app_banner_not_running_body, LINK),
                BannerKind.OFFLINE to
                    listOf(CLOUD_OFF, R.string.app_banner_offline_title, R.string.app_banner_offline_server, LINK),
                BannerKind.NOTIFICATIONS_HIDDEN to
                    listOf(
                        NOTIFICATIONS_OFF,
                        R.string.app_banner_notif_title,
                        R.string.app_banner_notif_body,
                        NOTIFICATIONS,
                    ),
            )
        rows.forEach { (kind, want) ->
            val card = bannerCardOf(kind)
            assertEquals(want, listOf(card.glyph, card.title, card.body, card.go), "$kind")
            assertFalse(card.critical, "$kind")
            assertNull(card.primary, "$kind: a row banner has no button")
            assertNull(card.secondary, "$kind: a row banner has no button")
        }
    }

    @Test
    fun `the offline body says no network only without one`() {
        assertEquals(R.string.app_banner_offline_server, bannerCardOf(BannerKind.OFFLINE, noNetwork = false).body)
        assertEquals(R.string.app_banner_offline_no_network, bannerCardOf(BannerKind.OFFLINE, noNetwork = true).body)
        assertEquals(R.string.app_banner_update_body, bannerCardOf(BannerKind.UPDATE, noNetwork = true).body)
    }

    @Test
    fun `only the two action kinds carry buttons, and a card is an action exactly then`() {
        BannerKind.entries.forEach { kind ->
            val card = bannerCardOf(kind)
            val action = kind == BannerKind.LAPSED || kind == BannerKind.LONG_OUTAGE
            assertEquals(action, card.isAction, "$kind")
            assertEquals(!action, card.go != null, "$kind: a row banner is the whole target")
        }
    }

    private fun facts(
        link: LinkRowState,
        glasses: GlassesState = GlassesState.G5_CONNECTED,
    ) = HomeFacts(link, null, glasses, app.hudcompanion.state.BatteryPill.None)

    @Test
    fun `the server is off for the down rows and Connecting, not for the others`() {
        val off =
            setOf(
                LinkRowState.CONNECTING,
                LinkRowState.NO_NETWORK,
                LinkRowState.PORTAL,
                LinkRowState.DNS,
                LinkRowState.UNREACHABLE,
                LinkRowState.BUSY,
                LinkRowState.UNVERIFIED,
                LinkRowState.ELSEWHERE,
            )
        LinkRowState.entries.forEach { row ->
            assertEquals(row in off, bannerFactsOf(facts(row), true).serverOff, "$row")
            assertEquals(row, bannerFactsOf(facts(row), true).row, "$row")
        }
    }

    @Test
    fun `the notification banner needs the wish on and the notifications disabled`() {
        LinkRowState.entries.forEach { row ->
            val wishOn = row != LinkRowState.STOPPED && row != LinkRowState.NOT_ENROLLED
            assertEquals(wishOn, bannerFactsOf(facts(row), notificationsEnabled = false).notificationsHidden, "$row")
            assertFalse(bannerFactsOf(facts(row), notificationsEnabled = true).notificationsHidden, "$row enabled")
        }
    }

    @Test
    fun `the long outage has no source yet and is off unless the caller says so`() {
        assertFalse(bannerFactsOf(facts(LinkRowState.UNREACHABLE), true).longOutage)
        assertTrue(bannerFactsOf(facts(LinkRowState.UNREACHABLE), true, longOutage = true).longOutage)
    }

    @Test
    fun `the words are the spec words (UX-APP-110)`() {
        val xml = root("app/src/main/res/values/strings_banners.xml").readText()
        val want =
            mapOf(
                "app_banner_lapsed_title" to "Server no longer accepts this phone",
                "app_banner_lapsed_body" to "Nothing was erased. Try again, or enrol this phone again.",
                "app_banner_try_again" to "Try again",
                "app_banner_enrol_again" to "Enrol again",
                "app_banner_update_title" to "Update this app",
                "app_banner_update_body" to "Your server needs a newer version.",
                "app_banner_stopped_title" to "Hermes link is stopped",
                "app_banner_stopped_body" to "Turn it on in Settings › Link",
                "app_banner_not_running_title" to "Hermes link is not running",
                "app_banner_not_running_body" to "Open the link settings to start it again.",
                "app_banner_long_outage_title" to "Still can\\'t reach your server",
                "app_banner_long_outage_body" to
                    "If this phone was removed, enrol it again. " +
                    "Nothing on this phone is erased until a new enrolment finishes.",
                "app_action_keep_trying" to "Keep trying",
                "app_action_reenrol" to "Enrol again",
                "app_banner_offline_title" to "Can\\'t reach your server",
                "app_banner_offline_no_network" to "No network on this phone",
                "app_banner_offline_server" to "The server does not answer",
                "app_banner_notif_title" to "Status notification is hidden",
                "app_banner_notif_body" to "Tap to allow it",
            )
        want.forEach { (key, text) ->
            val found = Regex("""<string name="$key">([^<]*)</string>""").find(xml)?.groupValues?.get(1)
            assertEquals(text, found, key)
        }
    }

    @Test
    fun `the banner words live once, in the main set`() {
        val debug = root("app/src/debug/res/values/strings_prototype.xml").readText()
        listOf("app_banner_lapsed_title", "app_banner_try_again", "app_banner_enrol_again", "app_banner_offline_title")
            .forEach { assertFalse(debug.contains("name=\"$it\""), "$it is defined in the debug set too") }
    }

    @Test
    fun `the facts reach the selector through one selector, so a flap shows nothing`() {
        var now = 0L
        val banners = HomeBanners { now }
        val lapsed = bannerFactsOf(facts(LinkRowState.REFUSED), true)
        val up = bannerFactsOf(facts(LinkRowState.UP), true)
        val shown = mutableListOf<BannerKind?>()
        listOf(lapsed, up, lapsed, up).forEach {
            shown += banners.pick(it, noNetwork = false)?.kind
            now += 1_000
        }
        assertEquals(List(4) { BannerKind.LAPSED }, shown)
    }
}
