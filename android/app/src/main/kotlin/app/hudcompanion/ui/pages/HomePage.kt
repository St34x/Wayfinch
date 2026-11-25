// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.content.Context
import android.text.format.DateFormat
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.MirrorZone
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.shell.kit.PluginIcon
import app.hudcompanion.shell.kit.PluginIcons
import app.hudcompanion.shell.kit.PluginTile
import app.hudcompanion.shell.kit.PluginTileSpec
import app.hudcompanion.shell.kit.StatusCard
import app.hudcompanion.state.BatteryPill
import app.hudcompanion.state.GlassesControls
import app.hudcompanion.state.GlassesMirror
import app.hudcompanion.state.LinkRowState
import app.hudcompanion.state.QuickRowInputs
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.home.HomeTileGrid
import app.hudcompanion.ui.home.MirrorCard
import app.hudcompanion.ui.home.MirrorClock
import app.hudcompanion.ui.home.MirrorStatus
import app.hudcompanion.ui.home.QuickRow
import app.hudcompanion.ui.home.WeatherCell
import app.hudcompanion.ui.home.mirrorCard
import app.hudcompanion.ui.home.mirrorScreen
import app.hudcompanion.ui.home.quickRowPlan
import app.hudcompanion.uitokens.generated.Space
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PS-21 Home (T1.383a, `10-phone-screens.md` section 7, operator rounds 5-8), a top-level page with NO app bar (round
 * 6: content starts under the status bar): the banner slot ([banner]: T1.383b, the one banner of 7.1 picked by
 * [HomeBanners] on every render and every second, gone while empty; its buttons and rows act through [hooks]),
 * the mirror [zone] (T1.263b round 2: a full-width band one step darker than the page, 16 around the [preview] mirror
 * of the glasses screen, T1.412 [MirrorCard] painting the phone's own copy of the glasses screen from the [mirror]
 * state, GS-4: our page, the Even AI window placeholder or the dashboard copy with the phone's clock, green while the
 * glasses display is active; hidden in G0), the
 * [quickRow] 12 under the zone (T1.413b: Brightness slider, Silent mode, Screen position, hidden in G0, fed by
 * [quick]) and the tile grid under it: the glasses [tile] (-> PS-42 Glasses) in the START half of the first row and the
 * plugin tiles ([pluginTiles], today To-do list -> PD-07) after it, same size and style, two per row (operator
 * 2026-11-15); in the one-column mode ([oneColumn]: the quick row's decision, see [quickRowPlan]) every tile is full
 * width. No notice line
 * anywhere (operator 2026-11-09: the tile and the picture already say it). While the link has been Connecting for over
 * 2 s a progress bar runs at the top. The page only shows [render]'s facts: it reads no store and never starts or
 * stops anything. T1.462: the quick row writes the glasses through [quick] (Brightness level, Silent mode); the
 * Brightness tile is the slider only (a drag sets the level, a tap opens nothing; Auto brightness is on the Settings
 * page), Screen position opens its page;
 * Home renders again after each write and each glasses report, so a refused write shows the real state again.
 */
internal class HomePage(
    context: Context,
    style: KitStyle,
    private val open: (PageId) -> Unit,
    private val quick: QuickRowInputs = QuickRowInputs(SettingsStore(PrefsSettingsStorage(context), SettingsLog {})),
) {
    val frame: PageFrame = PageFrame(context, style, context.applicationInfo.loadLabel(context.packageManager))
    val banner: FrameLayout = FrameLayout(context).apply { visibility = View.GONE }

    /** T1.383b: what the banners do (Try again, Enrol again, the notification page); null: they only show. */
    var hooks: BannerHooks? = null
    private val banners = HomeBanners()
    private val slot = BannerSlot(banner, style, ::goTo, ::press)
    private val tick: Runnable =
        Runnable {
            shown?.let(::updateBanner)
            shown?.takeIf { clockNow() != shownClock || weather() != shownWeather }?.let(::render) // minute, weather
            frame.postDelayed(tick, TICK_MS)
        }
    val zone: FrameLayout = FrameLayout(context).apply { setBackgroundColor(MirrorZone.fill(style.night)) }
    val preview: MirrorCard = MirrorCard(context, style)

    /**
     * GS-4: what the phone knows of the glasses now (the shell binds the variant's `HomeFeed.mirror`, read on every
     * render; nothing bound: every field UNKNOWN). [mirrorScreen] turns it into the copy the mirror card paints.
     */
    var mirror: () -> GlassesMirror = { GlassesMirror() }
    private var shownClock: MirrorClock? = null

    /**
     * WEATHER-PHONE: the weather corner of the copy now (the shell binds `homeWeather`: the process's weather in the
     * unit of `units.metric`), read on every render and every tick; nothing bound: none (the cloud and `--`).
     */
    var weather: () -> WeatherCell? = { null }
    private var shownWeather: WeatherCell? = null

    val tile: StatusCard = StatusCard(context, style).apply { setOnClickListener { open(PageId.GLASSES) } }

    /**
     * The plugin tiles, in the order of [HOME_PLUGINS], after the glasses [tile] in the same grid (operator
     * 2026-11-15: the glasses tile is the sample: half the width, tall, same style, two per row; each tile its own
     * icon, the title and a chevron, no kind label). Each opens its page.
     */
    val pluginTiles: List<PluginTile> =
        HOME_PLUGINS.map { plugin ->
            val spec = PluginTileSpec(context.getString(plugin.name), plugin.icon)
            PluginTile(context, style, spec).apply { setOnClickListener { open(plugin.page) } }
        }

    private val plan = quickRowPlan(context, style)
    val quickRow: QuickRow =
        QuickRow(context, style, plan).apply {
            onSilent = silentTap(quick) { shown?.let(::render) }
            onLevel = { level ->
                quick.setLevel(level)
                shown?.let(::render)
            }
            onPosition = { open(PageId.POSITION) }
        }

    /**
     * The one-column mode (PS-21 7.2), decided once for the quick row and the tile together ([quickRowPlan]): font
     * scale >= 150 %, a half column under 156 dp, or a quick-row text that does not fit one line.
     */
    val oneColumn: Boolean = plan.oneColumn
    private val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val tileRow = LinearLayout(context)
    private val gap = style.px(Space.GROUP_DP)
    private val below = style.px(Space.Phone.SM_DP)
    private val margin = style.px(Space.Phone.MARGIN_DP)
    private val progress = Runnable { frame.showProgress(context.getString(R.string.app_home_link_connecting)) }
    private var shown: HomeFacts? = null

    init {
        frame.appBar.visibility = View.GONE
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(banner, edges(margin, below))
        zone.setPadding(margin, margin, margin, margin)
        zone.addView(preview, FrameLayout.LayoutParams(MATCH, WRAP))
        column.addView(zone, LinearLayout.LayoutParams(MATCH, WRAP))
        controls.addView(quickRow, LinearLayout.LayoutParams(MATCH, WRAP))
        tile.halfRow = !oneColumn
        pluginTiles.forEach { it.halfRow = !oneColumn }
        val tiles = listOf<View>(tile) + pluginTiles
        HomeTileGrid.rows(tiles.size, oneColumn).forEachIndexed { index, cells ->
            val row = if (index == 0) tileRow else LinearLayout(context)
            cells.forEachIndexed { slot, at -> row.addView(tiles[at], cell(slot)) }
            if (!oneColumn && cells.size < StatusCard.COLUMNS) {
                row.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = gap })
            }
            controls.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { if (index > 0) topMargin = gap })
        }
        column.addView(controls, edges(margin, 0))
        frame.addBand(column)
        quick.onChange = { frame.post { shown?.let(::render) } }
        frame.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    frame.postDelayed(tick, TICK_MS)
                    GlassesControls.port?.refreshSettings() // NOTIF-COUNT: the bell shows the glasses' count now
                }

                override fun onViewDetachedFromWindow(v: View) {
                    frame.removeCallbacks(tick)
                }
            },
        )
    }

    /** Shows [facts]: the banner, the preview, the tile's words and battery lines, and the Connecting progress bar. */
    fun render(facts: HomeFacts) {
        val context = frame.context
        val shownPreview = previewShown(facts.glasses)
        val inputs = quick.state.value
        val clock = clockNow()
        val screen = mirrorScreen(mirror(), clock, mirrorStatus(facts)) { context.getString(it) }
        val card = mirrorCard(facts, inputs.paused, screen.green)
        val description = card.description?.let { context.getString(it) }.orEmpty()
        preview.show(card, screen, inputs.level, description)
        shownClock = clock
        zone.visibility = if (shownPreview) View.VISIBLE else View.GONE
        quickRow.visibility = if (shownPreview) View.VISIBLE else View.GONE
        updateBanner(facts)
        quickRow.render(inputs, facts.glasses)
        (tileRow.layoutParams as LinearLayout.LayoutParams).topMargin = if (shownPreview) gap else 0
        val words = glassesTile(facts)
        val lines =
            words.lines.map {
                val spoken = context.getString(it.spoken, it.percent)
                StatusCard.Line(context.getString(it.text, it.percent), spoken, it.low)
            }
        val title = context.getString(R.string.app_home_glasses)
        val separator = context.getString(R.string.app_home_spoken_separator)
        tile.show(StatusCard.Words(title, context.getString(words.state)), lines, separator)
        tileRow.requestLayout()
        if (facts.link != LinkRowState.CONNECTING) {
            frame.removeCallbacks(progress)
            frame.showProgress(null)
        } else if (shown?.link != LinkRowState.CONNECTING) {
            frame.postDelayed(progress, PROGRESS_AFTER_MS)
        }
        shown = facts
    }

    /**
     * The phone's clock for the copy (GS-4, MIRROR-DASH): the date line from the `app_home_copy_date_pattern`
     * resource in English (R45 `Sat 24`; the glasses' system language R37, which the phone cannot read) and the two
     * clock rows in the phone's 12 / 24-hour setting, two digits each (the references show `09` over `53`).
     */
    private fun clockNow(): MirrorClock {
        val context = frame.context
        val now = Date()
        val locale = Locale.getDefault()
        val hours = if (DateFormat.is24HourFormat(context)) HOURS_24 else HOURS_12
        return MirrorClock(
            SimpleDateFormat(context.getString(R.string.app_home_copy_date_pattern), Locale.ENGLISH).format(now),
            SimpleDateFormat(hours, locale).format(now),
            SimpleDateFormat(MINUTES, locale).format(now),
        )
    }

    /**
     * The live corner values of the copy (MIRROR-DASH): the glasses level of the battery pill (the link's reading,
     * the same one the glasses tile shows); NOTIF-COUNT: the bell's count is the glasses' own (settings tag 19, the
     * mirror's `unread`; unknown: `--`). WEATHER-PHONE: the weather corner is [weather] (null: the cloud and `--`).
     */
    private fun mirrorStatus(facts: HomeFacts): MirrorStatus {
        val cell = weather().also { shownWeather = it }
        val level = (facts.battery as? BatteryPill.Level)?.percent
        return MirrorStatus(level, unread = mirror().unread, temperature = cell)
    }

    /** One grid cell: the whole row in the one-column mode, else half of it, the second one [gap] after the first. */
    private fun cell(slot: Int): LinearLayout.LayoutParams =
        if (oneColumn) {
            LinearLayout.LayoutParams(MATCH, WRAP)
        } else {
            LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (slot > 0) marginStart = gap }
        }

    /** The banner slot (T1.383b): picks the one banner for [facts] (7.1) and puts Home's controls under it. */
    private fun updateBanner(facts: HomeFacts) {
        val inputs = bannerFactsOf(facts, hooks?.notificationsEnabled() ?: true)
        slot.show(banners.pick(inputs, hooks?.noNetwork() == true), hooks?.busy() == true)
        val top =
            when {
                previewShown(facts.glasses) -> below
                banner.visibility == View.VISIBLE -> 0
                else -> margin
            }
        val params = controls.layoutParams as LinearLayout.LayoutParams
        if (params.topMargin != top) {
            params.topMargin = top
            controls.requestLayout()
        }
    }

    private fun goTo(go: BannerGo) {
        when (go) {
            BannerGo.LINK -> open(PageId.LINK)
            BannerGo.ABOUT -> open(PageId.ABOUT)
            BannerGo.NOTIFICATIONS -> hooks?.notificationSettings()
        }
    }

    private fun press(button: BannerButton) {
        when (button) {
            BannerButton.TRY_AGAIN -> hooks?.tryAgain { shown?.let(::updateBanner) }
            BannerButton.ENROL_AGAIN -> hooks?.enrolAgain()
            BannerButton.KEEP_TRYING -> banners.keepTrying()
        }
        shown?.let(::updateBanner)
    }

    /** Full-width layout params with the page margin at the sides and [top] / [bottom] above and below. */
    private fun edges(
        top: Int,
        bottom: Int,
    ): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(margin, top, margin, bottom) }

    private companion object {
        const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

        /** PS-21 row 1: the bar shows only once the link has been Connecting for over 2 s. */
        const val PROGRESS_AFTER_MS = 2_000L

        /** The banner slot is picked again this often: the 5 s gap and the 30 s delays of 7.1 need a clock tick. */
        const val TICK_MS = 1_000L

        /** The clock rows of the copy (java.text.SimpleDateFormat patterns, two digits each). */
        const val HOURS_24 = "HH"
        const val HOURS_12 = "hh"
        const val MINUTES = "mm"
    }
}

/**
 * A plugin of Home's tile grid: its name (a string resource), its own [icon] (null: none chosen yet, the tile shows no
 * glyph) and the page the tile opens.
 */
internal class HomePlugin(
    val name: Int,
    val page: PageId,
    val icon: PluginIcon?,
)

/**
 * The plugins that have a Home tile, in grid order after the glasses tile (PD-07 To-do list, T1.264b). The To-do icon
 * is the pixel set's `todo` (two ticks with a line each; the operator picked variant B on 2026-11-15).
 */
internal val HOME_PLUGINS: List<HomePlugin> =
    listOf(HomePlugin(R.string.module_todo_name, PageId.TODO, icon = PluginIcons.TODO))

/**
 * The Silent tile's handler on Home (T1.412j fix round; T1.462: [QuickRowInputs.setSilent] sends the firmware's
 * silent frame and writes the flag only when it passed the gate): the write, then [repaint]
 * draws Home again, so the mirror card (`on`, TalkBack description) follows the toggle at once. The card reads the
 * inputs only when Home renders and nothing else re-renders Home after a settings write, so the repaint cannot be
 * left to a later event. [repaint] runs on the tapping (main) thread; it is a no-op until Home has shown a state.
 */
internal fun silentTap(
    quick: QuickRowInputs,
    repaint: () -> Unit,
): (Boolean) -> Unit =
    { paused ->
        quick.setSilent(paused)
        repaint()
    }
