// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.view.View
import android.view.WindowInsets
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.awaitReady
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.enrolAt
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.enroll.ScreenKit.touch
import app.hudcompanion.enroll.ScreenKit.views
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * M45: a paste copied from a chat message (text around the link, no-break and zero-width characters) reaches the
 * confirm; a refused paste keeps the field and "Paste" with the reason, so the user can retry; the screen's text is
 * below the status bar. Fake payloads only; the starter never touches the network.
 */
class EnrolPasteChatTextInstrumentedTest {
    private val starter = ScriptedStarter()
    private val link = fragment(json("https://paste.example"))
    private val other = fragment(json("https://other.example"))

    @Before
    fun setUp() {
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        EnrolStarter.testStarter = null
    }

    @Test
    fun aCopiedChatMessageWithTheLinkShowsEnrolAtItsHostAndSendsNothing() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            awaitReady(screen)
            paste(screen, "Root side: enrol your phone\nOpen this link on the phone:\n\u00A0$link\u200B\u00A0\n")
            eventually("Enrol at the pasted host") { enrolAt("paste.example") in shown(screen) }
            assertEquals("no attempt before the confirm tap", 0, starter.started.size)
        }
    }

    @Test
    fun aRefusedPasteKeepsTheFieldAndPasteWithTheReasonAndARetryWorks() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            awaitReady(screen)
            paste(screen, "Root side: here is no link at all")
            eventually("the reason") { shows(screen, R.string.app_enrol_refused_no_link) }
            assertInput(screen)
            paste(screen, "$link\n$other")
            eventually("the reason") { shows(screen, R.string.app_enrol_refused_two_links) }
            assertTrue("no raw code", shown(screen).none { "TWO_LINKS" in it })
            assertInput(screen)
            paste(screen, "again:\n$link")
            eventually("Enrol at the pasted host after a retry") { enrolAt("paste.example") in shown(screen) }
            assertEquals(0, starter.started.size)
        }
    }

    @Test
    fun theTitleIsBelowTheStatusBar() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            awaitReady(screen)
            val (top, bar) =
                onScreen(screen) { a ->
                    val title = views(a.window.decorView).filterIsInstance<TextView>().first { it !is EditText }
                    val at = IntArray(2).also { title.getLocationOnScreen(it) }
                    val root = a.window.decorView.rootWindowInsets
                    at[1] to root.getInsets(WindowInsets.Type.statusBars()).top
                }
            assertTrue("title top $top is below the status bar $bar", top >= bar)
        }
    }

    @Test
    fun thePasteButtonIsInTheMiddleThirdOfTheScreen() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            awaitReady(screen)
            val (centre, height) =
                onScreen(screen) { a ->
                    val paste = requireNotNull(button(a))
                    val at = IntArray(2).also { paste.getLocationOnScreen(it) }
                    (at[1] + paste.height / 2) to a.window.decorView.height
                }
            assertTrue("button centre $centre is in the middle third of $height", centre in height / 3..height * 2 / 3)
        }
    }

    private fun shows(
        screen: ActivityScenario<EnrollActivity>,
        text: Int,
    ): Boolean = shown(screen).any { target.getString(text) in it }

    private fun paste(
        screen: ActivityScenario<EnrollActivity>,
        text: String,
    ) {
        screen.onActivity { clips(it).setPrimaryClip(ClipData.newPlainText("chat", text)) }
        awaitReady(screen)
        touch(screen) // "Paste"
    }

    private fun assertInput(screen: ActivityScenario<EnrollActivity>) {
        val paste = target.getString(R.string.app_enrol_paste)
        assertTrue("the paste input hint", shown(screen).any { target.getString(R.string.app_enrol_hint) in it })
        onScreen(screen) { a ->
            assertEquals("the field", View.VISIBLE, field(a).visibility)
            assertEquals("the button", View.VISIBLE, button(a)?.visibility)
            assertEquals("the button says Paste", paste, button(a)?.text.toString())
        }
    }

    private fun clips(activity: Activity): ClipboardManager = activity.getSystemService(ClipboardManager::class.java)

    private fun field(activity: Activity): EditText =
        views(activity.window.decorView).filterIsInstance<EditText>().single()
}
