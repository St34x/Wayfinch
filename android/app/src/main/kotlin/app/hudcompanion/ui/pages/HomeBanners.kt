// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import app.hudcompanion.R
import app.hudcompanion.R.string.app_banner_not_running_body
import app.hudcompanion.R.string.app_banner_not_running_title
import app.hudcompanion.R.string.app_banner_notif_body
import app.hudcompanion.R.string.app_banner_notif_title
import app.hudcompanion.R.string.app_banner_offline_title
import app.hudcompanion.R.string.app_banner_stopped_body
import app.hudcompanion.R.string.app_banner_stopped_title
import app.hudcompanion.R.string.app_banner_update_body
import app.hudcompanion.R.string.app_banner_update_title
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitActionBanner
import app.hudcompanion.shell.kit.KitActionPair
import app.hudcompanion.shell.kit.KitBannerSpec
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitGlyph
import app.hudcompanion.shell.kit.KitGlyph.NOTIFICATIONS_OFF
import app.hudcompanion.shell.kit.KitRowBanner
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.state.BannerFacts
import app.hudcompanion.state.BannerKind
import app.hudcompanion.state.BannerSelector
import app.hudcompanion.state.LinkRowState

/** Where a row banner leads: the Link page (PS-41), About (PS-43), or the system notification page. */
internal enum class BannerGo { LINK, ABOUT, NOTIFICATIONS }

/** The buttons of the two action banners (7.1 rows 2 and 6). */
internal enum class BannerButton { TRY_AGAIN, ENROL_AGAIN, KEEP_TRYING }

internal data class BannerAction(
    val id: BannerButton,
    val label: Int,
)

/**
 * One banner of `10-phone-screens.md` 7.1, all resources: a row banner has a [go] target and no button (the whole card
 * is the target); an action banner has a [secondary] and a [primary] button and no target. [critical] tints the icon.
 */
internal data class BannerCard(
    val kind: BannerKind,
    val glyph: KitGlyph,
    val title: Int,
    val body: Int,
    val critical: Boolean = false,
    val go: BannerGo? = null,
    val secondary: BannerAction? = null,
    val primary: BannerAction? = null,
) {
    val isAction: Boolean get() = primary != null
}

private fun action(
    id: BannerButton,
    label: Int,
) = BannerAction(id, label)

/** A row banner: the whole card leads to [go]; [words] is its title and body. */
private fun row(
    kind: BannerKind,
    glyph: KitGlyph,
    words: Pair<Int, Int>,
    go: BannerGo,
) = BannerCard(kind, glyph, words.first, words.second, go = go)

/** The card of [kind] (7.1); [noNetwork] picks the offline body that says there is no network on this phone. */
internal fun bannerCardOf(
    kind: BannerKind,
    noNetwork: Boolean = false,
): BannerCard =
    when (kind) {
        BannerKind.LAPSED -> {
            lapsedCard()
        }

        BannerKind.LONG_OUTAGE -> {
            longOutageCard()
        }

        BannerKind.UPDATE -> {
            row(kind, KitGlyph.SYSTEM_UPDATE, app_banner_update_title to app_banner_update_body, BannerGo.ABOUT)
        }

        BannerKind.STOPPED -> {
            row(kind, KitGlyph.LINK_OFF, app_banner_stopped_title to app_banner_stopped_body, BannerGo.LINK)
        }

        BannerKind.NOT_RUNNING -> {
            row(kind, KitGlyph.LINK_OFF, app_banner_not_running_title to app_banner_not_running_body, BannerGo.LINK)
        }

        BannerKind.OFFLINE -> {
            row(kind, KitGlyph.CLOUD_OFF, app_banner_offline_title to offlineBody(noNetwork), BannerGo.LINK)
        }

        BannerKind.NOTIFICATIONS_HIDDEN -> {
            row(kind, NOTIFICATIONS_OFF, app_banner_notif_title to app_banner_notif_body, BannerGo.NOTIFICATIONS)
        }
    }

private fun offlineBody(noNetwork: Boolean) =
    if (noNetwork) R.string.app_banner_offline_no_network else R.string.app_banner_offline_server

private fun lapsedCard() =
    BannerCard(
        BannerKind.LAPSED,
        KitGlyph.ERROR,
        R.string.app_banner_lapsed_title,
        R.string.app_banner_lapsed_body,
        critical = true,
        secondary = action(BannerButton.TRY_AGAIN, R.string.app_banner_try_again),
        primary = action(BannerButton.ENROL_AGAIN, R.string.app_banner_enrol_again),
    )

private fun longOutageCard() =
    BannerCard(
        BannerKind.LONG_OUTAGE,
        KitGlyph.HELP,
        R.string.app_banner_long_outage_title,
        R.string.app_banner_long_outage_body,
        secondary = action(BannerButton.KEEP_TRYING, R.string.app_action_keep_trying),
        primary = action(BannerButton.ENROL_AGAIN, R.string.app_action_reenrol),
    )

/** The rows where the server is not reached and a retry is under way or due (7.1 row 7: reconnecting or down). */
private val SERVER_OFF =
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

/**
 * What the selector reads, derived from Home's [facts]: the row, the server-off rows and the notification banner (wish
 * on, notifications disabled). [longOutage] has no source yet (the 10-attempt
 * counter of R-3 is not kept anywhere), so callers pass false.
 */
internal fun bannerFactsOf(
    facts: HomeFacts,
    notificationsEnabled: Boolean,
    longOutage: Boolean = false,
): BannerFacts {
    val wishOn = facts.link != LinkRowState.STOPPED && facts.link != LinkRowState.NOT_ENROLLED
    return BannerFacts(
        row = facts.link,
        longOutage = longOutage,
        serverOff = facts.link in SERVER_OFF,
        notificationsHidden = wishOn && !notificationsEnabled,
    )
}

/** Picks the one banner through ONE [BannerSelector] (its 5 s and 30 s rules) and keeps "Keep trying" for 24 h. */
internal class HomeBanners(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val selector = BannerSelector(clock)
    private var keepUntil = 0L

    fun pick(
        facts: BannerFacts,
        noNetwork: Boolean,
    ): BannerCard? {
        val hidden = clock() < keepUntil
        val shown = selector.select(facts.copy(longOutage = facts.longOutage && !hidden))
        return shown?.let { bannerCardOf(it, noNetwork) }
    }

    /** "Keep trying" (7.1 row 6): the long-outage banner is hidden for 24 h; the offline banner (row 7) stays. */
    fun keepTrying() {
        keepUntil = clock() + HIDE_MS
    }

    private companion object {
        const val HIDE_MS = 24 * 60 * 60 * 1_000L
    }
}

/** Draws a [BannerCard] into [host] (Home's banner slot) with the kit's row and action banners; GONE while empty. */
internal class BannerSlot(
    private val host: FrameLayout,
    private val style: KitStyle,
    private val onGo: (BannerGo) -> Unit,
    private val onButton: (BannerButton) -> Unit,
) {
    private var drawn: Pair<BannerCard?, Boolean>? = null

    /** Redraws only when the card or [busy] changed, so a tick never resets a pressed ripple. */
    fun show(
        card: BannerCard?,
        busy: Boolean,
    ) {
        if (drawn == card to busy) return
        drawn = card to busy
        host.removeAllViews()
        host.visibility = if (card == null) View.GONE else View.VISIBLE
        card?.let { host.addView(view(it, busy), FrameLayout.LayoutParams(MATCH, WRAP)) }
    }

    private fun view(
        card: BannerCard,
        busy: Boolean,
    ): View {
        val context = host.context
        val icon = card.glyph.drawable(style)
        val spec = KitBannerSpec(icon, context.getString(card.title), context.getString(card.body), card.critical)
        val go = card.go
        val secondary = card.secondary
        val primary = card.primary
        if (go != null || secondary == null || primary == null) {
            return KitRowBanner(context, style, spec) { go?.let(onGo) }
        }
        val retry = button(secondary, KitButtonStyle.TEXT, busy)
        return KitActionBanner(context, style, spec, KitActionPair(retry, button(primary, KitButtonStyle.FILLED, busy)))
    }

    /** Try again is disabled while its attempt runs (R3-5); the other buttons stay live. */
    private fun button(
        action: BannerAction,
        look: KitButtonStyle,
        busy: Boolean,
    ): KitAction {
        val label = host.context.getString(action.label)
        return KitAction(KitButtonSpec(label, look, enabled = !busy || action.id != BannerButton.TRY_AGAIN)) {
            onButton(action.id)
        }
    }

    private companion object {
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
        const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
    }
}
