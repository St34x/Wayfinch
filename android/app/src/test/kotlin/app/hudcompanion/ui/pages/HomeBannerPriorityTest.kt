// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.R
import app.hudcompanion.sat.androidRoot
import app.hudcompanion.state.BannerKind
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Home's banner slot as a user sees it over time: Home's facts in, the one banner out, written from the table of
 * `10-phone-screens.md` 7.1 (priority, "over 30 s", debounce 5 s, nothing for a revoked phone) and from the operator
 * rule of T1.263b r2 (no notice line on Home: no banner may say what was removed from under the quick row).
 */
class HomeBannerPriorityTest {
    private companion object {
        /** The operator removed "Glasses not connected" (row 9) on 2026-11-11: no banner says it in any form. */
        val NOT_CONNECTED = Regex("""(?:not|n't)\s+connected""", RegexOption.IGNORE_CASE)
        const val BANNER_STRINGS_MIN = 15
    }

    private var now = 0L
    private var banners = HomeBanners { now }

    private fun pick(
        link: LinkRowState = LinkRowState.UP,
        glasses: GlassesState = GlassesState.G5_CONNECTED,
        notifications: Boolean = true,
    ): BannerKind? {
        val facts = HomeFacts(link, null, glasses, BatteryPill.None)
        return banners.pick(bannerFactsOf(facts, notifications), noNetwork = false)?.kind
    }

    private fun pickAt(
        ms: Long,
        link: LinkRowState = LinkRowState.UP,
        glasses: GlassesState = GlassesState.G5_CONNECTED,
        notifications: Boolean = true,
    ): BannerKind? {
        now = ms
        return pick(link, glasses, notifications)
    }

    @Test
    fun `the wish off shows Stopped at once and beats the notification banner`() {
        assertEquals(BannerKind.STOPPED, pick(LinkRowState.STOPPED, notifications = false))
        assertEquals(BannerGo.LINK, bannerCardOf(BannerKind.STOPPED).go)
    }

    @Test
    fun `a lapsed phone shows the lapsed banner over everything else, however long`() {
        assertEquals(BannerKind.LAPSED, pickAt(0, LinkRowState.REFUSED, GlassesState.G6_AWAY, notifications = false))
        assertEquals(BannerKind.LAPSED, pickAt(31_000, LinkRowState.REFUSED, GlassesState.G6_AWAY, false))
        assertEquals(BannerKind.LAPSED, pickAt(90_000, LinkRowState.REFUSED, GlassesState.G6_AWAY, false))
    }

    @Test
    fun `an update-needed server shows its row banner over the notification one`() {
        assertEquals(BannerKind.UPDATE, pick(LinkRowState.UPDATE, notifications = false))
    }

    @Test
    fun `a phone that is not enrolled shows no banner, and one shown goes at once`() {
        assertNull(pickAt(0, LinkRowState.NOT_ENROLLED, GlassesState.G6_AWAY, notifications = false))
        assertNull(pickAt(40_000, LinkRowState.NOT_ENROLLED, GlassesState.G6_AWAY, notifications = false))
        banners = HomeBanners { now }
        assertEquals(BannerKind.LAPSED, pickAt(0, LinkRowState.REFUSED))
        assertNull(pickAt(1_000, LinkRowState.NOT_ENROLLED), "a revoke hides the banner without the 5 s gap")
    }

    @Test
    fun `disabled notifications show their banner at once, enabled ones show nothing`() {
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, pick(notifications = false))
        banners = HomeBanners { now }
        assertNull(pick(notifications = true))
        assertEquals(BannerGo.NOTIFICATIONS, bannerCardOf(BannerKind.NOTIFICATIONS_HIDDEN).go)
    }

    @Test
    fun `the offline banner needs 30 s without a break, and a flap starts the count again`() {
        assertNull(pickAt(0, LinkRowState.UNREACHABLE))
        assertNull(pickAt(29_999, LinkRowState.UNREACHABLE))
        assertEquals(BannerKind.OFFLINE, pickAt(30_000, LinkRowState.UNREACHABLE))
        banners = HomeBanners { now }
        assertNull(pickAt(100_000, LinkRowState.CONNECTING))
        assertNull(pickAt(120_000, LinkRowState.UP))
        assertNull(pickAt(121_000, LinkRowState.CONNECTING))
        assertNull(pickAt(150_999, LinkRowState.CONNECTING))
        assertEquals(BannerKind.OFFLINE, pickAt(151_000, LinkRowState.CONNECTING))
    }

    @Test
    fun `glasses away raise no banner however long, whatever the glasses state (row 9 is removed)`() {
        GlassesState.entries.forEach { state ->
            banners = HomeBanners { now }
            val seen = (0..120).mapNotNull { pickAt(it * 1_000L, glasses = state) }
            assertEquals(emptyList<BannerKind>(), seen, "$state never raises a banner")
        }
        assertFalse(BannerKind.entries.any { "GLASSES" in it.name }, "no glasses banner kind")
        assertFalse(BannerGo.entries.any { "GLASSES" in it.name }, "no banner leads to the glasses page")
    }

    @Test
    fun `no banner string and no rendered banner title says not connected`() {
        val sets = listOf("main", "debug").map { File(androidRoot, "app/src/$it/res/values") }
        val key = """app_(?:banner|action)_[a-z_]+"""
        val strings =
            sets
                .flatMap { dir -> dir.listFiles { f -> f.extension == "xml" }.orEmpty().toList() }
                .flatMap { Regex("""<string name="($key)"[^>]*>([^<]*)</string>""").findAll(it.readText()) }
                .associate { it.groupValues[1] to it.groupValues[2] }
        assertTrue(strings.size >= BANNER_STRINGS_MIN, "the scan found only ${strings.keys}")
        assertEquals(emptyMap<String, String>(), strings.filterValues { NOT_CONNECTED.containsMatchIn(it) })
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        BannerKind.entries.flatMap { kind -> listOf(true, false).map { bannerCardOf(kind, it) } }.forEach { card ->
            listOf(card.title, card.body).forEach { id ->
                val text = checkNotNull(strings[names[id]]) { "${card.kind}: no string for resource $id" }
                assertFalse(NOT_CONNECTED.containsMatchIn(text), "${card.kind} says \"$text\"")
            }
        }
    }

    @Test
    fun `a lower banner replaces a cleared higher one only after the 5 s gap`() {
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, pickAt(0, LinkRowState.UNREACHABLE, notifications = false))
        assertEquals(BannerKind.OFFLINE, pickAt(30_000, LinkRowState.UNREACHABLE, notifications = false))
        assertEquals(BannerKind.OFFLINE, pickAt(31_000, notifications = false))
        assertEquals(BannerKind.OFFLINE, pickAt(34_999, notifications = false))
        assertEquals(BannerKind.NOTIFICATIONS_HIDDEN, pickAt(35_000, notifications = false))
    }

    @Test
    fun `a banner that clears stays for the 5 s gap and then goes`() {
        assertEquals(BannerKind.LAPSED, pickAt(0, LinkRowState.REFUSED))
        assertEquals(BannerKind.LAPSED, pickAt(1_000))
        assertEquals(BannerKind.LAPSED, pickAt(4_999))
        assertNull(pickAt(5_000))
    }

    @Test
    fun `Keep trying never hides the lapsed banner`() {
        val facts = HomeFacts(LinkRowState.REFUSED, null, GlassesState.G5_CONNECTED, BatteryPill.None)
        val inputs = bannerFactsOf(facts, true, longOutage = true)
        banners.keepTrying()
        assertEquals(BannerKind.LAPSED, banners.pick(inputs, noNetwork = false)?.kind)
    }

    @Test
    fun `no banner says what the operator removed from under the quick row`() {
        val removed =
            setOf(
                R.string.app_home_glasses_in_case,
                R.string.app_home_glasses_charging_in_case,
                R.string.app_home_glasses_disconnected,
                R.string.app_glasses_reason_bt_off_short,
                R.string.app_glasses_reason_no_permission_short,
                R.string.app_glasses_reason_error_short,
                R.string.app_home_link_not_connected,
            )
        BannerKind.entries.flatMap { kind -> listOf(true, false).map { bannerCardOf(kind, it) } }.forEach { card ->
            assertFalse(card.title in removed || card.body in removed, "${card.kind} reuses a removed Home line")
        }
        val xml = File(androidRoot, "app/src/main/res/values/strings_banners.xml").readText().lowercase()
        listOf("in the case", "charging", "battery", "glasses check", "bluetooth", "nearby").forEach {
            assertFalse(xml.contains(it), "a banner text says \"$it\"")
        }
    }

    @Test
    fun `the removed Home lines are in no main string`() {
        val values = File(androidRoot, "app/src/main/res/values").listFiles { f -> f.extension == "xml" }.orEmpty()
        val all = values.joinToString("\n") { it.readText() }
        listOf("Glasses are in the case", "Needs a glasses check").forEach {
            assertFalse(all.contains(it), "\"$it\" is back in the strings")
        }
    }
}
