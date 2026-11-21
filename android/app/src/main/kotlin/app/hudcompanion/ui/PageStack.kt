// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import app.hudcompanion.core.settings.SettingKeys

/**
 * A page of the shell (PS-20): the four tab roots in bar order, then the sub-pages the later rows fill. A [coded]
 * page shows one language's filler words (I-15b v4): its stack entry carries that language's code ([PageEntry]); every
 * other page has none.
 */
internal enum class PageId(
    val tab: Boolean,
    val coded: Boolean = false,
) {
    HOME(tab = true),
    ASSISTANT(tab = true),
    PLUGINS(tab = true),
    SETTINGS(tab = true),
    LINK(tab = false),
    GLASSES(tab = false),
    NOTIFICATIONS(tab = false),
    ABOUT(tab = false),
    TODO(tab = false),
    POSITION(tab = false),
    DISPLAY(tab = false),
    HEADUP(tab = false),
    WEATHER_UNITS(tab = false),
    BACKGROUND(tab = false),
    DEBUG(tab = false),
    VOICE(tab = false),
    FILLER_WORDS(tab = false), // I-15b v4: Voice > Filler words, the languages of the roster
    FILLER_LANGUAGE(tab = false, coded = true), // the page of one language, its code in the entry
    OTHER_LANGUAGE(tab = false), // the page of a typed language code, from Add language
}

/** One entry of a back stack: the page [id] and, for a [PageId.coded] page only, its language [code]. */
internal data class PageEntry(
    val id: PageId,
    val code: String? = null,
) {
    /** The saved form: the page name, a coded page's code after a colon (`FILLER_LANGUAGE:sv`). */
    fun encode(): String = code?.let { "${id.name}$SEP$it" } ?: id.name

    companion object {
        private const val SEP = ":"

        /** True when [code] fits [id]: a code (a filler word language, `[a-z]{2,3}`) exactly on a coded page. */
        fun fits(
            id: PageId,
            code: String?,
        ): Boolean = if (id.coded) code != null && SettingKeys.fillerWords(code) != null else code == null

        /** The entry [encode] wrote, or null for anything else. */
        fun decode(text: String): PageEntry? {
            val name = text.substringBefore(SEP)
            val code = if (SEP in text) text.substringAfter(SEP) else null
            val id = PageId.entries.firstOrNull { it.name == name } ?: return null
            return PageEntry(id, code).takeIf { fits(id, code) }
        }
    }
}

/**
 * The shell's navigation (NAV-01, NAV-02, `10-phone-screens.md` sections 3 and 6), Android-free: the selected tab and
 * one back stack per tab, each starting at its tab root. Back: a sub-page goes to its parent, a tab root other than
 * Home goes to Home, Home's root leaves the app ([back] answers false). Tapping the selected tab pops its stack to the
 * root ([select] answers true: the screen scrolls the root to the top). The bar shows on tab roots only. The state is
 * saved as one plain string ([encode]) and anything [decode] does not recognise starts fresh on Home.
 */
internal class PageStack private constructor(
    tab: PageId,
    private val stacks: Map<PageId, MutableList<PageEntry>>,
) {
    constructor() : this(PageId.HOME, TABS.associateWith { mutableListOf(PageEntry(it)) })

    /** The selected tab. */
    var tab: PageId = tab
        private set

    /** The page in front: the top of the selected tab's stack. */
    val top: PageId get() = stacks.getValue(tab).last().id

    /** The bottom bar is shown on the four top-level pages only. */
    val barShown: Boolean get() = top.tab

    /** False exactly on Home's root, where Back leaves the app. */
    val canGoBack: Boolean get() = tab != PageId.HOME || stacks.getValue(PageId.HOME).size > 1

    fun stack(of: PageId): List<PageId> = stacks.getValue(of).map { it.id }

    /** [of]'s stack with the code of each coded page. */
    fun pages(of: PageId): List<PageEntry> = stacks.getValue(of).toList()

    /** Selects [tab] keeping its stack; on the selected tab it pops to the root and answers true (a re-tap). */
    fun select(tab: PageId): Boolean {
        require(tab.tab) { "$tab is not a tab" }
        if (tab != this.tab) {
            this.tab = tab
            return false
        }
        val stack = stacks.getValue(tab)
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        return true
    }

    /** Opens the sub-page [page] on top of the selected tab's stack; a coded page needs its language [code]. */
    fun push(
        page: PageId,
        code: String? = null,
    ) {
        require(!page.tab) { "$page is a tab root" }
        require(PageEntry.fits(page, code)) { "$page does not take the code $code" }
        stacks.getValue(tab).add(PageEntry(page, code))
    }

    /** One Back; false when the app should be left (Home's root). */
    fun back(): Boolean {
        val stack = stacks.getValue(tab)
        when {
            stack.size > 1 -> stack.removeAt(stack.lastIndex)
            tab != PageId.HOME -> tab = PageId.HOME
            else -> return false
        }
        return true
    }

    /** The selected tab, then each tab's stack in bar order: `SETTINGS|HOME|ASSISTANT|PLUGINS|SETTINGS,LINK`. */
    fun encode(): String =
        (listOf(tab.name) + TABS.map { root -> stacks.getValue(root).joinToString(",") { it.encode() } })
            .joinToString("|")

    companion object {
        val TABS: List<PageId> = PageId.entries.filter { it.tab }

        /** The state [encode] wrote, or a fresh one on Home when [text] is null or not exactly such a state. */
        fun decode(text: String?): PageStack = text?.let(::parse) ?: PageStack()

        private fun parse(text: String): PageStack? {
            val parts = text.split("|")
            val named = PageId.entries.firstOrNull { it.name == parts.first() }
            val tab = named?.takeIf { it.tab && parts.size == TABS.size + 1 }
            val stacks = TABS.zip(parts.drop(1)).associate { (root, part) -> root to stackOf(root, part) }
            val complete = stacks.mapNotNull { (root, stack) -> stack?.let { root to it } }.toMap()
            return if (tab == null || complete.size != TABS.size) null else PageStack(tab, complete)
        }

        /** [root]'s stack from its comma list: the root first, sub-pages only after it; null otherwise. */
        private fun stackOf(
            root: PageId,
            part: String,
        ): MutableList<PageEntry>? {
            val pages = part.split(",").map { PageEntry.decode(it) ?: return null }
            val valid = pages.first() == PageEntry(root) && pages.drop(1).none { it.id.tab }
            return pages.toMutableList().takeIf { valid }
        }
    }
}
