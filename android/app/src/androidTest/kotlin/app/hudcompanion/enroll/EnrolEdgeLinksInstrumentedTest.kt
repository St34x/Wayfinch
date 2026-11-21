// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.enroll

import android.view.View
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import app.hudcompanion.R
import app.hudcompanion.enroll.ScreenKit.CODE
import app.hudcompanion.enroll.ScreenKit.SETTLE_MS
import app.hudcompanion.enroll.ScreenKit.button
import app.hudcompanion.enroll.ScreenKit.eventually
import app.hudcompanion.enroll.ScreenKit.fragment
import app.hudcompanion.enroll.ScreenKit.json
import app.hudcompanion.enroll.ScreenKit.onScreen
import app.hudcompanion.enroll.ScreenKit.pin
import app.hudcompanion.enroll.ScreenKit.shown
import app.hudcompanion.enroll.ScreenKit.target
import app.hudcompanion.enroll.ScreenKit.touch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * QA T1.23k, user level: bad, odd and hostile enrolment links. A link the T1.23a parser refuses shows the fixed
 * text, no button and starts nothing, whatever the intent carries; a link it accepts shows the parsed host and
 * nothing else of the payload.
 */
class EnrolEdgeLinksInstrumentedTest {
    private val starter = ScriptedStarter()

    @Before
    fun setUp() {
        EnrolStarter.testStarter = starter
    }

    @After
    fun tearDown() {
        EnrolStarter.testStarter = null
    }

    @Test
    fun everyLinkTheParserRefusesShowsTheFixedTextNoButtonAndStartsNothing() {
        val ok = json("https://good.example")
        val bad =
            listOf(
                "wayfinch://enroll",
                "wayfinch://enroll#",
                "wayfinch://enroll#!!!",
                "wayfinch://enroll#" + "A".repeat(3000), // over the 2048 byte bound
                "wayfinch://enroll#" + "A".repeat(300_000),
                "wayfinch://other#" + fragment(ok).substringAfter('#'),
                "https://enroll#" + fragment(ok).substringAfter('#'),
                "WAYFINCH://enroll#" + fragment(ok).substringAfter('#'),
                fragment("not json"),
                fragment(json("http://good.example")), // not https
                fragment(json("https://user@good.example")), // user info: the shown host could lie
                fragment(json("https://good.example/path?x=1")),
                fragment(json("https://[::1]")),
                fragment(json("https://127.1")),
                fragment(json("https://g\u00f6od.example")), // not an A-label
                fragment(json("https://good.example.")), // empty label
                fragment(json("https://good.example", pins = "")), // no pin: an unpinned host
                fragment(json("https://good.example", pins = "\"sha256/short\"")),
                fragment(json("https://good.example", pins = (1..9).joinToString(",") { "\"${pin(it)}\"" })),
                fragment(json("https://good.example", pins = "\"${pin()}\",\"${pin()}\"")),
                fragment(json("https://good.example", extra = ",\"autoSend\":true")),
                fragment(ok.replace("\"version\":1", "\"version\":2")),
                fragment(ok.replace("\"code\":\"$CODE\",", "")),
            )
        val text = target.getString(R.string.app_enrol_not_usable)
        for (link in bad) {
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                eventually("the not-usable text for ${link.take(60)}") { text in shown(screen) }
                touch(screen)
                screen.onActivity { button(it)?.performClick() }
                Thread.sleep(SHORT_MS)
                // the action bar's app label is the only other text
                val own = shown(screen) - target.applicationInfo.loadLabel(target.packageManager).toString()
                assertEquals(link.take(60), listOf(target.getString(R.string.app_enrol_title), text), own)
                assertTrue(link.take(60), onScreen(screen) { button(it)?.visibility != View.VISIBLE })
            }
        }
        assertEquals("attempts from refused links", emptyList<Any>(), starter.started.toList())
    }

    @Test
    fun anIntentWithoutDataShowsThePasteInputAndStartsNothing() {
        ActivityScenario.launch<EnrollActivity>(ScreenKit.view(null)).use { screen ->
            val text = target.getString(R.string.app_enrol_hint) // T1.23n: no link, the paste input
            eventually("the paste input") { text in shown(screen) }
            screen.onActivity { button(it)?.performClick() }
            Thread.sleep(SHORT_MS)
        }
        assertEquals(emptyList<Any>(), starter.started.toList())
    }

    @Test
    fun anAcceptedLinkShowsTheParsedHostAndNeverTheCodeThePinsOrTheRawUrl() {
        val urls =
            listOf(
                "https://LOCALHOST:8443",
                "https://a.b-c.example/",
                "https://xn--bcher-kva.example",
                "https://192.0.2.7:1",
            )
        for (url in urls) {
            val link = fragment(json(url))
            val parsed = checkNotNull(ScreenKit.parsed(link)) { "the parser refuses $url" }
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                ScreenKit.awaitReady(screen)
                val all = shown(screen) + onScreen(screen) { button(it)?.text.toString() }
                assertTrue(url, ScreenKit.enrolAt(parsed.host) in all)
                assertFalse(url, all.any { CODE in it || "sha256/" in it || "https://" in it || "wayfinch" in it })
            }
        }
        assertEquals(emptyList<Any>(), starter.started.toList())
    }

    @Test
    fun theWindowIsSecureInTheHostStateTheNotUsableStateAndTheFailedState() {
        val states =
            listOf(
                Triple("host", fragment(json("https://good.example")), null),
                Triple("not usable", "wayfinch://enroll#!", null),
                Triple("failed", fragment(json("https://good.example")), IllegalStateException("x")),
            )
        for ((name, link, fails) in states) {
            starter.pendingThrows = fails
            ActivityScenario.launch<EnrollActivity>(ScreenKit.view(link)).use { screen ->
                Thread.sleep(SETTLE_MS)
                val flags = onScreen(screen) { it.window.attributes.flags }
                assertNotEquals("FLAG_SECURE in the $name state", 0, flags and WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    private companion object {
        const val SHORT_MS = 300L
    }
}
