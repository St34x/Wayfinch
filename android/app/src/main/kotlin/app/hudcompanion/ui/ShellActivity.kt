// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Insets
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import app.hudcompanion.R
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.service.LinkSessions
import app.hudcompanion.service.LinkStartOnOpen
import app.hudcompanion.settings.PrefsSettingsStorage
import app.hudcompanion.shell.ScreenCapture
import app.hudcompanion.shell.kit.BottomBar
import app.hudcompanion.shell.kit.BottomBar.TabGlyph
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.PageFrame
import app.hudcompanion.ui.home.homeWeather
import app.hudcompanion.ui.pages.AboutPage
import app.hudcompanion.ui.pages.AssistantPage
import app.hudcompanion.ui.pages.AssistantScreen
import app.hudcompanion.ui.pages.BackgroundPage
import app.hudcompanion.ui.pages.DisplayPage
import app.hudcompanion.ui.pages.FillerWordsPage
import app.hudcompanion.ui.pages.GlassesPage
import app.hudcompanion.ui.pages.HeadUpPage
import app.hudcompanion.ui.pages.HomePage
import app.hudcompanion.ui.pages.LinkPage
import app.hudcompanion.ui.pages.NotificationsPage
import app.hudcompanion.ui.pages.OtherLanguagePage
import app.hudcompanion.ui.pages.PluginsPage
import app.hudcompanion.ui.pages.PositionPage
import app.hudcompanion.ui.pages.SettingsPage
import app.hudcompanion.ui.pages.ShellBannerHooks
import app.hudcompanion.ui.pages.TodoPage
import app.hudcompanion.ui.pages.VoiceFillerWordsPage
import app.hudcompanion.ui.pages.VoicePage
import app.hudcompanion.ui.pages.WeatherUnitsPage
import app.hudcompanion.weather.WeatherProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The phone shell (PS-20, T1.382b): ONE activity holding the pages of the four tabs Home, Assistant, Plugins and
 * Settings and the bottom bar under the top-level pages. Each tab keeps its own back stack ([PageStack]); Back on a
 * sub-page goes to its parent, on a tab root to Home, on Home's root the system takes it and the app is left (the
 * service, which owns the link, is never stopped or bound here: screens only observe it; the one start is T1.374's
 * `LinkStartOnOpen` on resume, for a link the user already wants). Home (T1.383a) shows the variant's `HomeFeed`
 * facts on resume and on every change, and its mirror the phone's own copy of the glasses screen (GS-4,
 * `HomeFeed.mirror`). The
 * navigation state survives
 * recreation and process death through the saved-instance bundle (one string). Not exported, no intent filter; it
 * reads nothing it was started with. The launch router opens it for an enrolled phone (`router_home_screen`). The
 * Assistant tab's dictation hears the activity's stop and destroy and the answer to the microphone dialog here; the
 * mic shows once the link session offers a dictation (`LinkSession.dictation`: a running link in debug and prototype
 * builds, none in release), bound once per activity and followed by the session for link loss and revocation.
 */
@Suppress("TooManyFunctions") // reason: the activity lifecycle callbacks are one function each
class ShellActivity : Activity() {
    private lateinit var style: KitStyle
    private lateinit var root: LinearLayout
    private lateinit var pages: FrameLayout
    private lateinit var bar: BottomBar
    private var nav = PageStack()

    /** Home's page (the Home tab's root, built once and kept); null until the Home tab is first shown. */
    internal var home: HomePage? = null
        private set
    private var stopWatching: () -> Unit = {}
    private var bannerHooks: ShellBannerHooks? = null

    /** The Assistant tab's chat (built once and kept); null until the tab is first shown. */
    private var assistant: AssistantScreen? = null
    private var stopAssistant: () -> Unit = {}

    /** The Assistant dictation's scope (main thread), cancelled with the activity; [micBound] once the mic shows. */
    private val micScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var micBound = false

    /** Tells the link session to forget this activity's dictation (set when it is bound; called on destroy). */
    private var unfollowMic: () -> Unit = {}
    private val built = mutableMapOf<PageId, MutableList<Pair<PageEntry, View>>>()
    private val backCallback = OnBackInvokedCallback { back() }
    private var backRegistered = false

    /** The pages opened from another page, each with a back arrow (T1.462: a table, so [build] stays simple). */
    private val pushedPages: Map<PageId, () -> View> =
        mapOf(
            PageId.LINK to { LinkPage.build(this, style, ::back) },
            PageId.GLASSES to { GlassesPage.build(this, style, ::back) },
            PageId.NOTIFICATIONS to { NotificationsPage.build(this, style, ::back) }, // NF-5, from the Settings row
            PageId.ABOUT to { AboutPage.build(this, style, ::back, ::open) },
            PageId.TODO to { TodoPage(this, style, ::back).frame }, // PD-07, opened from the Home row (T1.264b)
            PageId.POSITION to { PositionPage.build(this, style, ::back) }, // frame 7, from the Home Position tile
            PageId.DISPLAY to { DisplayPage.build(this, style, ::back, ::open) }, // SET-1 F2, from the Settings row
            PageId.HEADUP to { HeadUpPage.build(this, style, ::back) }, // F3, from the Display page's HeadUp row
            PageId.WEATHER_UNITS to { WeatherUnitsPage.build(this, style, ::back) }, // SET-1 F6
            PageId.BACKGROUND to { BackgroundPage.build(this, style, ::back) }, // SET-1 F7
            PageId.VOICE to { VoicePage.build(this, style, ::open, ::back) }, // I-15, from the Settings Voice row
            // I-15b v4: Voice > Filler words, and the page of a typed language code from its Add language sheet
            PageId.FILLER_WORDS to { VoiceFillerWordsPage.build(this, style, ::openCoded, ::back) },
            PageId.OTHER_LANGUAGE to { OtherLanguagePage.build(this, style, ::openCoded, ::back) },
        )

    override fun onCreate(savedInstanceState: Bundle?) {
        ScreenCapture.apply(this) // T1.371: the one FLAG_SECURE decision, before super.onCreate
        super.onCreate(savedInstanceState)
        nav = PageStack.decode(savedInstanceState?.getString(STATE))
        style = KitStyle(this)
        pages = FrameLayout(this)
        bar = BottomBar(this, style, tabs(this)) { select(PageStack.TABS[it]) }
        bar.labels = TAB_LABELS
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.setBackgroundColor(style.background)
        root.addView(pages, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        root.setOnApplyWindowInsetsListener { _, insets -> fitInsets(insets) }
        setContentView(root)
        show()
        stopWatching = HomeFeed.watch(this) { home?.render(HomeFeed.read(this)) }
        stopAssistant =
            AssistantFeed.watch(this) { facts ->
                assistant?.render(facts)
                bindMic() // the link came up after the tab was built: the mic shows now
            }
    }

    /** T1.383a: Home shows the facts now; T1.374 (R1-1 on the shell Home): the wish on and no link -> it starts. */
    override fun onResume() {
        super.onResume()
        WeatherProcess.resume() // WEATHER-PHONE: the place listener is back while the screen is on
        home?.render(HomeFeed.read(this))
        LinkStartOnOpen.onVisible(this)
    }

    /** WEATHER-PHONE (security review I-6): the app is no location user while its screen is off. */
    override fun onStop() {
        assistant?.away() // home, screen off, another app: a dictation stops and releases the mic here
        WeatherProcess.stop()
        super.onStop()
    }

    override fun onDestroy() {
        assistant?.away() // a rebuilt activity runs no recorder of the old one
        unfollowMic() // and the session keeps no reference to the old one's dictation
        micScope.cancel()
        stopWatching()
        stopAssistant()
        bannerHooks?.close()
        super.onDestroy()
    }

    /** Android's answer to a permission dialog of this activity: the mic's answer goes to the Assistant tab. */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        assistant?.permission(permissions, grantResults)
    }

    /** The system file picker came back (the Assistant tab's attach glyph): a picked file goes to the tab. */
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ATTACH_REQUEST && resultCode == RESULT_OK) assistant?.picked(data?.data)
        if (requestCode == SAVE_REQUEST) assistant?.saved(if (resultCode == RESULT_OK) data?.data else null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE, nav.encode())
    }

    /** Opens the sub-page [page] on the selected tab (the Settings rows and Home cards of the page rows call it). */
    internal fun open(page: PageId) {
        nav.push(page)
        show()
    }

    /** [open] for a page that needs a language [code] (the page of one filler language, I-15b v4); null = none. */
    internal fun openCoded(
        page: PageId,
        code: String?,
    ) {
        nav.push(page, code)
        show()
    }

    private fun select(tab: PageId) {
        val retap = nav.select(tab)
        show()
        if (retap) (built.getValue(tab).first().second as? PageFrame)?.scroll?.scrollTo(0, 0)
    }

    private fun back() {
        nav.back()
        show()
        home?.render(HomeFeed.read(this)) // a sub-page may have changed what Home shows (T1.386a: Forget, Disconnect)
    }

    /** Puts the top page of the selected tab in front (built once per stack entry) and updates the bar and Back. */
    private fun show() {
        val stack = nav.pages(nav.tab)
        val views = built.getOrPut(nav.tab) { mutableListOf() }
        val kept = views.indices.takeWhile { it < stack.size && views[it].first == stack[it] }.count()
        while (views.size > kept) views.removeAt(views.lastIndex)
        while (views.size < stack.size) views += stack[views.size].let { it to build(it) }
        pages.removeAllViews()
        pages.addView(views.last().second, FrameLayout.LayoutParams(MATCH, MATCH))
        bar.selected = PageStack.TABS.indexOf(nav.tab)
        bar.visibility = if (nav.barShown) View.VISIBLE else View.GONE
        root.requestApplyInsets()
        val wanted = nav.canGoBack
        if (wanted != backRegistered) {
            if (wanted) {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    backCallback,
                )
            } else {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
            }
            backRegistered = wanted
        }
    }

    private fun build(entry: PageEntry): View =
        when (val page = entry.id) {
            PageId.HOME -> {
                val homePage = HomePage(this, style, ::open)
                home = homePage
                bannerHooks = ShellBannerHooks(this).also { homePage.hooks = it }
                homePage.mirror = HomeFeed::mirror // GS-4: the glasses mirror, read on every render
                homePage.weather = { homeWeather(this) } // WEATHER-PHONE: the weather corner, read on every render
                homePage.render(HomeFeed.read(this))
                homePage.frame
            }

            PageId.ASSISTANT -> {
                val screen = AssistantPage.create(this, style, AssistantFeed.host(this))
                assistant = screen
                screen.onAttach = { runCatching { startActivityForResult(it, ATTACH_REQUEST) } }
                screen.onSave = { runCatching { startActivityForResult(it, SAVE_REQUEST) } }
                screen.render(AssistantFeed.read(this))
                bindMic()
                screen.root
            }

            PageId.PLUGINS -> {
                PluginsPage.build(this, style)
            }

            PageId.SETTINGS -> {
                SettingsPage.build(this, style, ::open)
            }

            PageId.FILLER_LANGUAGE -> {
                // I-15b v4: the page of one filler language, over the list of the code its stack entry carries
                FillerWordsPage.build(this, style, checkNotNull(entry.code), ::back)
            }

            else -> {
                // the Debug page exists in debug and prototype builds only (DeveloperTools); release builds none
                checkNotNull(pushedPages[page]?.invoke() ?: DeveloperTools.page(this, style, page, ::back)) {
                    "no builder for $page"
                }
            }
        }

    /**
     * Binds the Assistant mic once: the link session's dictation (over the session's running link, read at each key,
     * and its voice lease) on the composer, followed by the session so a link drop or a revocation stops it, and
     * unfollowed when this activity is destroyed. Nothing while the tab is not built or the session has none (no
     * running link yet; release: no session).
     */
    private fun bindMic() {
        val screen = assistant?.takeIf { !micBound } ?: return
        val session = LinkSessions.of(this) ?: return
        val wiring = session.dictation(SettingsStore(PrefsSettingsStorage(this), SettingsLog {}))
        if (wiring != null) {
            micBound = true
            screen.dictate { input ->
                val phone = session.follow(wiring.build(this, input, micScope))
                unfollowMic = { session.unfollow(phone) }
                phone
            }
        }
    }

    /**
     * With the bar shown (a top-level page, no keyboard), the bar takes the navigation inset as its bottom padding and
     * the page gets the other insets only; otherwise the bar is hidden and the page takes them all.
     */
    private fun fitInsets(insets: WindowInsets): WindowInsets {
        val withBar = nav.barShown && !insets.isVisible(WindowInsets.Type.ime())
        bar.visibility = if (withBar) View.VISIBLE else View.GONE
        if (!withBar) return insets
        val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        val edges = insets.getInsets(types)
        bar.setPadding(edges.left, 0, edges.right, edges.bottom)
        return WindowInsets.Builder(insets).setInsets(types, Insets.of(edges.left, edges.top, edges.right, 0)).build()
    }

    internal companion object {
        /** The saved-instance key of the navigation state ([PageStack.encode]). */
        const val STATE = "shell_nav"

        /** The request code of the Assistant tab's system file picker ([onActivityResult]). */
        private const val ATTACH_REQUEST = 7301

        /** The request code of a file card's Save, the system 'save as' ([onActivityResult]). */
        private const val SAVE_REQUEST = 7302
        private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
        private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

        /** 10-OPEN-1 (accepted: icons only; the name on long-press and for screen readers). */
        private const val TAB_LABELS = false

        private fun tabs(screen: Activity): List<BottomBar.Tab> =
            listOf(
                BottomBar.Tab(screen.getString(R.string.app_tab_home), TabGlyph.HOME),
                BottomBar.Tab(screen.getString(R.string.app_tab_assistant), TabGlyph.ASSISTANT),
                BottomBar.Tab(screen.getString(R.string.app_tab_plugins), TabGlyph.PLUGINS),
                BottomBar.Tab(screen.getString(R.string.app_tab_settings), TabGlyph.SETTINGS),
            )
    }
}
