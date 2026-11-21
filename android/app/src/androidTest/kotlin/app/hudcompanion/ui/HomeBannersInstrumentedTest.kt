// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.graphics.RectF
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.proto.TryAgain
import app.hudcompanion.kit.boundsDp
import app.hudcompanion.shell.kit.KitActionBanner
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.state.BannerKind
import app.hudcompanion.state.GlassesState
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.ui.pages.BannerSlot
import app.hudcompanion.ui.pages.HomeFacts
import app.hudcompanion.ui.pages.HomePage
import app.hudcompanion.ui.pages.bannerCardOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import kotlin.math.abs

/**
 * T1.383b on the emulator (PS-21 7.1, UX-APP-108, UX-LINK-29..38): the banner of every state in Home's slot at
 * 412 x 915 and 360 x 640 (`T1380SHOT t1383b-<state>-<viewport>` lines in logcat) with its words, size (row >= 72
 * dp, action >= 164 dp), 16 dp sides and the 12 dp under it, the T1.380 rules, and NO notice line elsewhere on Home
 * (T1.263b r2);
 * the REENROL card (Try again disabled while its attempt runs, Enrol again -> PS-52 -> Cancel / Continue), the rows to
 * their pages (Link, About, the system notification page), and the 5 s and 30 s rules through the page's own
 * 1 s tick on a clock the test moves (no long sleep). The glasses-away banner (row 9) is gone (operator 2026-11-11):
 * glasses away raise no banner and no rendered banner says "not connected".
 */
class HomeBannersInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val fixture = HomeBannerRig(rig, display)
    private val harness = ScreenConformance()
    private val nightBefore = display.shell("cmd uimode night").trim()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun backToTheNightModeOfBefore() {
        display.shell(if (nightBefore.endsWith("yes")) "cmd uimode night yes" else "cmd uimode night no")
    }

    /** One banner state: the facts, the system answers, and the kind that must show. */
    private data class Case(
        val name: String,
        val facts: HomeFacts,
        val kind: BannerKind,
        val notifications: Boolean = true,
        val noNetwork: Boolean = false,
    )

    private class Page(
        val activity: ShellActivity,
        val home: HomePage,
        val clock: BannerClock,
        val hooks: PinnedHooks,
    ) {
        /** The selector's clock after Home settled quiet; the test's own times count from here. */
        val base: Long = clock.now

        fun at(ms: Long) {
            clock.now = base + ms
        }
    }

    /** A page whose selector is mine and quiet: whatever the real link showed first has had its 5 s gap. */
    private fun open(viewport: Viewport = Viewport.REFERENCE): Page {
        val activity = rig.show(viewport)
        val home = checkNotNull(activity.home)
        fixture.freezeFeed(activity)
        val clock = fixture.selectorOn(home)
        val hooks = fixture.pinHooks(home)
        fixture.render(home, fixture.facts())
        clock.now = SETTLED_MS
        fixture.render(home, fixture.facts())
        return Page(activity, home, clock, hooks)
    }

    /** Renders [case] on a fresh selector: at 0 s, then at 31 s (the delayed kinds are due, the others stay). */
    private fun show(
        page: Page,
        case: Case,
    ) {
        page.hooks.notifications = case.notifications
        page.hooks.network = !case.noNetwork
        val clock = fixture.selectorOn(page.home)
        fixture.render(page.home, case.facts)
        clock.now = DELAYED_MS
        fixture.render(page.home, case.facts)
    }

    /** What is wrong with the banner of [case] on the page now (empty = nothing). */
    private fun problems(
        page: Page,
        case: Case,
    ): List<String> {
        val banner = fixture.banner(page.home) ?: return listOf("no banner for ${case.kind}")
        val card = bannerCardOf(case.kind, case.noNetwork)
        val ids = listOfNotNull(card.title, card.body, card.secondary?.label, card.primary?.label)
        val words = ids.map { rig.target.getString(it) }
        val shown = fixture.texts(banner)
        val box = rig.onMain { banner.boundsDp() }
        val width = rig.onMain { page.activity.resources.configuration.screenWidthDp }
        val next = rig.onMain { (if (page.home.zone.isShown) page.home.zone else page.home.tile).boundsDp() }
        val least = if (card.isAction) ACTION_MIN_DP else ROW_MIN_DP
        val inset = fixture.statusBarDp(page.activity)
        return listOfNotNull(
            "words $shown, wanted $words".takeIf { shown.sorted() != words.sorted() },
            "a rendered text says \"not connected\": $shown".takeIf { shown.any { NOT_CONNECTED in it.lowercase() } },
            "height ${box.height()} < $least".takeIf { box.height() < least - TOL },
            "sides ${box.left}..${box.right} of $width".takeIf { sidesOff(box, width) },
            "top ${box.top - inset}, not $MARGIN under the status bar".takeIf { off(box.top - inset, MARGIN) },
            "gap below ${next.top - box.bottom}, not $GAP".takeIf { off(next.top - box.bottom, GAP) },
        )
    }

    private fun off(
        actual: Float,
        want: Int,
    ): Boolean = abs(actual - want) > TOL

    private fun sidesOff(
        box: RectF,
        width: Int,
    ): Boolean = off(box.left, MARGIN) || off(box.right, width - MARGIN)

    /** Every state inspected, the shots taken, then the failures together (as the Home states test does). */
    private fun everyBanner(viewport: Viewport) {
        display.shell("cmd uimode night no")
        Thread.sleep(NIGHT_MS)
        val page = open(viewport)
        val found =
            CASES.map { case ->
                show(page, case)
                val report = harness.inspect(page.activity, "t1383b-${case.name}", viewport, logcat = true)
                val notices = fixture.noticesOutsideBanner(page.home).map { "notice line $it" }
                val geometry = rig.homeUnallowed(page.activity, report, viewport).map { it.toString() }
                report.label to (problems(page, case) + notices + geometry)
            }
        assertEquals(found.toString(), emptyList<String>(), found.flatMap { it.second })
        val long = longOutage(page, viewport)
        assertEquals(long.toString(), emptyList<String>(), long.second)
    }

    /** The long-outage card (7.1 row 6) has no source in the app yet: draw it into Home's own slot host. */
    private fun longOutage(
        page: Page,
        viewport: Viewport,
    ): Pair<String, List<String>> {
        fixture.selectorOn(page.home)
        fixture.render(page.home, fixture.facts())
        rig.onMain {
            val slot = BannerSlot(page.home.banner, KitStyle(page.activity), {}, {})
            slot.show(bannerCardOf(BannerKind.LONG_OUTAGE), busy = false)
        }
        rig.settle()
        val report = harness.inspect(page.activity, "t1383b-long-outage", viewport, logcat = true)
        val case = Case("long-outage", fixture.facts(), BannerKind.LONG_OUTAGE)
        val notices = fixture.noticesOutsideBanner(page.home).map { "notice line $it" }
        val geometry = rig.homeUnallowed(page.activity, report, viewport).map { it.toString() }
        return report.label to (problems(page, case) + notices + geometry)
    }

    @Test
    fun everyBannerAt412x915() = everyBanner(Viewport.REFERENCE)

    @Test
    fun everyBannerAt360x640() = everyBanner(Viewport.SMALL)

    @Test
    fun noBannerForAPhoneThatIsNotEnrolledOrWhenAllIsWell() {
        val page = open()
        page.hooks.notifications = false
        fixture.render(page.home, fixture.facts(LinkRowState.NOT_ENROLLED, GlassesState.G6_AWAY))
        page.at(DELAYED_MS)
        fixture.render(page.home, fixture.facts(LinkRowState.NOT_ENROLLED, GlassesState.G6_AWAY))
        assertNull("revoked or never enrolled: no banner", fixture.banner(page.home))
        page.hooks.notifications = true
        page.at(DELAYED_MS * 2)
        fixture.render(page.home, fixture.facts())
        assertNull("all is well: no banner", fixture.banner(page.home))
        val preview = page.home.preview
        val top = rig.onMain { preview.boundsDp().top } - fixture.statusBarDp(page.activity)
        assertEquals("without a banner the mirror preview starts at 16", MARGIN.toFloat(), top, TOL)
        page.at(DELAYED_MS * 3)
        fixture.render(page.home, fixture.facts(glasses = GlassesState.G6_AWAY))
        page.at(DELAYED_MS * 4)
        fixture.render(page.home, fixture.facts(glasses = GlassesState.G6_AWAY))
        assertNull("glasses away for over 30 s: no banner (row 9 is removed)", fixture.banner(page.home))
    }

    @Test
    fun tryAgainIsDisabledWhileItsAttemptRunsAndLiveAgainAfter() {
        val page = open()
        assertTrue("an earlier attempt ended", fixture.waitFor(IDLE_MS) { !TryAgain.home.busy() })
        fixture.render(page.home, fixture.facts(LinkRowState.REFUSED))
        val before = checkNotNull(fixture.banner(page.home)) as KitActionBanner
        assertTrue("Try again is live at first", rig.onMain { before.secondaryButton.isEnabled })
        fixture.tap(before.secondaryButton)
        val disabled = fixture.waitFor(SHORT_MS) { !tryAgainLive(page) }
        assertTrue("Try again is disabled while the attempt and its floor run", disabled)
        val again = fixture.banner(page.home) as KitActionBanner
        val enrolLive = rig.onMain { again.primaryButton.isEnabled }
        assertTrue("Enrol again stays live", enrolLive)
        assertTrue("Try again is live again after the floor", fixture.waitFor(IDLE_MS) { tryAgainLive(page) })
    }

    private fun tryAgainLive(page: Page): Boolean {
        val banner = fixture.banner(page.home) as? KitActionBanner ?: return false
        return rig.onMain { banner.secondaryButton.isEnabled }
    }

    @Test
    fun enrolAgainAsksFirstCancelChangesNothingContinueOpensThePasteInput() {
        val page = open()
        fixture.render(page.home, fixture.facts(LinkRowState.REFUSED))
        val title = rig.target.getString(R.string.app_dialog_reenrol_title)
        val enrol = checkNotNull(fixture.banner(page.home)) as KitActionBanner
        fixture.tap(enrol.primaryButton)
        assertTrue("PS-52 shows", fixture.waitFor(SHORT_MS) { fixture.node(title) != null })
        fixture.tapNode(checkNotNull(fixture.node(rig.target.getString(R.string.app_action_cancel))))
        assertTrue("Cancel closes it", fixture.waitFor(SHORT_MS) { fixture.node(title) == null })
        assertFalse("Cancel opens nothing", fixture.resumed("EnrollActivity"))
        assertNotNull("the banner is still there", fixture.banner(page.home))
        fixture.tap(checkNotNull(fixture.banner(page.home) as KitActionBanner).primaryButton)
        assertTrue("PS-52 shows again", fixture.waitFor(SHORT_MS) { fixture.node(title) != null })
        fixture.tapNode(checkNotNull(fixture.node(rig.target.getString(R.string.app_action_continue))))
        val enrolment = fixture.waitFor(SHORT_MS) { fixture.resumed("EnrollActivity") }
        assertTrue("Continue opens the enrolment screen", enrolment)
        assertTrue("with the paste input", fixture.waitFor(SHORT_MS) { fixture.editableShown() })
        rig.pressBack()
    }

    @Test
    fun theRowBannersLeadToTheirPages() {
        val rows =
            listOf(
                Case("stopped", fixture.facts(LinkRowState.STOPPED), BannerKind.STOPPED) to LINK_TITLE,
                Case("not-running", fixture.facts(LinkRowState.NOT_RUNNING), BannerKind.NOT_RUNNING) to LINK_TITLE,
                Case("offline", fixture.facts(LinkRowState.UNREACHABLE), BannerKind.OFFLINE) to LINK_TITLE,
                Case("update", fixture.facts(LinkRowState.UPDATE), BannerKind.UPDATE) to R.string.app_about_title,
            )
        val wrong =
            rows.mapNotNull { (case, title) ->
                val page = open()
                show(page, case)
                fixture.tap(checkNotNull(fixture.banner(page.home)))
                val opened = rig.title(page.activity)
                "${case.name} opened '$opened'".takeIf { opened != rig.target.getString(title) }
            }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun theNotificationRowOpensTheSystemNotificationPageOfThisApp() {
        val page = open()
        show(page, Case("notif", fixture.facts(), BannerKind.NOTIFICATIONS_HIDDEN, notifications = false))
        fixture.tap(checkNotNull(fixture.banner(page.home)))
        val system = fixture.waitFor(SHORT_MS) { "com.android.settings" in fixture.top() }
        val top = fixture.top()
        rig.pressBack()
        assertTrue("the system settings are in front: $top", system)
        assertTrue("back in the app", fixture.waitFor(SHORT_MS) { fixture.resumed("ShellActivity") })
    }

    @Test
    fun theFiveAndThirtySecondRulesRunOnThePagesOwnTick() {
        val page = open()
        val away = fixture.facts(LinkRowState.UNREACHABLE)
        fixture.render(page.home, away)
        page.at(THIRTY_S - 1)
        Thread.sleep(TICKS_MS)
        assertNull("not before 30 s", fixture.banner(page.home))
        page.at(THIRTY_S)
        assertTrue("at 30 s, by the tick alone", fixture.waitFor(TICKS_MS) { fixture.banner(page.home) != null })
        page.at(THIRTY_S + 1_000)
        fixture.render(page.home, fixture.facts())
        page.at(THIRTY_S + FIVE_S - 1)
        Thread.sleep(TICKS_MS)
        assertNotNull("held for the 5 s gap", fixture.banner(page.home))
        page.at(THIRTY_S + FIVE_S)
        val gone = fixture.waitFor(TICKS_MS) { fixture.banner(page.home) == null }
        assertTrue("gone after the gap, by the tick alone", gone)
    }

    private companion object {
        const val NIGHT_MS = 2_000L
        const val NOT_CONNECTED = "not connected"
        const val SETTLED_MS = 10_000L
        val LINK_TITLE = R.string.app_link_title
        const val DELAYED_MS = 31_000L
        const val FIVE_S = 5_000L
        const val THIRTY_S = 30_000L
        const val TICKS_MS = 2_500L
        const val SHORT_MS = 5_000L
        const val IDLE_MS = 9_000L
        const val ROW_MIN_DP = 72
        const val ACTION_MIN_DP = 164
        const val MARGIN = 16
        const val GAP = 12
        const val TOL = 1.5f
        private val G0 = GlassesState.G0_NOT_PAIRED

        private fun facts(
            link: LinkRowState = LinkRowState.UP,
            glasses: GlassesState = GlassesState.G5_CONNECTED,
        ) = HomeFacts(link, null, glasses, app.hudcompanion.state.BatteryPill.None)

        val CASES =
            listOf(
                Case("lapsed", facts(LinkRowState.REFUSED), BannerKind.LAPSED),
                Case("update", facts(LinkRowState.UPDATE), BannerKind.UPDATE),
                Case("stopped-no-glasses", facts(LinkRowState.STOPPED, G0), BannerKind.STOPPED),
                Case("not-running", facts(LinkRowState.NOT_RUNNING), BannerKind.NOT_RUNNING),
                Case("offline-server", facts(LinkRowState.UNREACHABLE), BannerKind.OFFLINE),
                Case("offline-no-network", facts(LinkRowState.NO_NETWORK), BannerKind.OFFLINE, noNetwork = true),
                Case("notifications", facts(), BannerKind.NOTIFICATIONS_HIDDEN, notifications = false),
            )
    }
}
