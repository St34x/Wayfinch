// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.382b, the shell's navigation (NAV-02, `10-phone-screens.md` sections 3 and 6, S2-3): Back from a sub-page goes to
 * its parent, from a tab root to Home, and Home's root leaves; each tab keeps its own stack; a re-tap pops to the root;
 * the bar shows on tab roots only; the saved state survives a process death as one string and nothing else restores.
 */
class PageStackTest {
    @Test
    fun `a fresh shell is Home at its root with the bar and no Back of its own`() {
        val nav = PageStack()
        assertEquals(PageId.HOME, nav.tab)
        assertEquals(PageId.HOME, nav.top)
        assertTrue(nav.barShown)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back(), "Back on Home's root must leave the app")
    }

    @Test
    fun `the tabs are Home Assistant Plugins Settings in this order and nothing else`() {
        assertEquals(listOf(PageId.HOME, PageId.ASSISTANT, PageId.PLUGINS, PageId.SETTINGS), PageStack.TABS)
    }

    @Test
    fun `Back on a sub-page goes to its parent and hides then shows the bar`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        nav.push(PageId.LINK)
        assertFalse(nav.barShown, "the bar shows on a sub-page")
        assertTrue(nav.back())
        assertEquals(PageId.SETTINGS, nav.top)
        assertTrue(nav.barShown)
    }

    @Test
    fun `Back on a tab root other than Home goes to Home`() {
        for (tab in listOf(PageId.ASSISTANT, PageId.PLUGINS, PageId.SETTINGS)) {
            val nav = PageStack()
            nav.select(tab)
            assertTrue(nav.canGoBack)
            assertTrue(nav.back())
            assertEquals(PageId.HOME, nav.tab, "$tab root")
        }
    }

    @Test
    fun `Back on a sub-page of Home goes to the Home root, then leaves`() {
        val nav = PageStack()
        nav.push(PageId.GLASSES)
        assertTrue(nav.canGoBack)
        assertTrue(nav.back())
        assertEquals(PageId.HOME, nav.top)
        assertFalse(nav.back())
    }

    @Test
    fun `each tab keeps its own back stack across tab changes`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        nav.push(PageId.LINK)
        nav.select(PageId.HOME)
        nav.push(PageId.GLASSES)
        nav.select(PageId.SETTINGS)
        assertEquals(listOf(PageId.SETTINGS, PageId.LINK), nav.stack(PageId.SETTINGS))
        assertEquals(listOf(PageId.HOME, PageId.GLASSES), nav.stack(PageId.HOME))
        assertEquals(PageId.LINK, nav.top)
    }

    @Test
    fun `a re-tap of the selected tab pops its stack to the root and says so`() {
        val nav = PageStack()
        nav.select(PageId.SETTINGS)
        nav.push(PageId.LINK)
        nav.push(PageId.ABOUT)
        assertTrue(nav.select(PageId.SETTINGS))
        assertEquals(listOf(PageId.SETTINGS), nav.stack(PageId.SETTINGS))
        assertTrue(nav.select(PageId.SETTINGS), "a re-tap on the root still scrolls it to the top")
        assertFalse(nav.select(PageId.HOME), "a change of tab is not a re-tap")
    }

    @Test
    fun `a tab cannot be pushed and a sub-page cannot be selected`() {
        val nav = PageStack()
        assertThrows(IllegalArgumentException::class.java) { nav.push(PageId.SETTINGS) }
        assertThrows(IllegalArgumentException::class.java) { nav.select(PageId.LINK) }
    }

    @Test
    fun `the saved state restores tab and every stack after a process death`() {
        val nav = PageStack()
        nav.push(PageId.GLASSES)
        nav.select(PageId.SETTINGS)
        nav.push(PageId.LINK)
        nav.push(PageId.ABOUT)
        val saved = nav.encode()
        assertEquals("SETTINGS|HOME,GLASSES|ASSISTANT|PLUGINS|SETTINGS,LINK,ABOUT", saved)
        val back = PageStack.decode(saved)
        assertEquals(PageId.SETTINGS, back.tab)
        PageStack.TABS.forEach { assertEquals(nav.stack(it), back.stack(it), "$it") }
        assertEquals(saved, back.encode())
    }

    @Test
    fun `no saved state or a state it did not write starts fresh on Home`() {
        val bad =
            listOf(
                null,
                "",
                "LINK|HOME|ASSISTANT|PLUGINS|SETTINGS", // a sub-page as the selected tab
                "HOME|LINK|ASSISTANT|PLUGINS|SETTINGS", // a stack that does not start at its root
                "HOME|HOME,SETTINGS|ASSISTANT|PLUGINS|SETTINGS", // a tab pushed as a sub-page
                "HOME|HOME|ASSISTANT|PLUGINS", // a tab missing
                "HOME|HOME|ASSISTANT|PLUGINS|SETTINGS|HOME", // one too many
                "HOME|HOME,NOPE|ASSISTANT|PLUGINS|SETTINGS", // an unknown page
                "SETTINGS|HOME|PLUGINS|ASSISTANT|SETTINGS", // stacks out of bar order
            )
        bad.forEach { text ->
            val nav = PageStack.decode(text)
            assertEquals(PageStack().encode(), nav.encode(), "restored from <$text>")
        }
    }
}
