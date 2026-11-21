// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.glasses.text.FakeGlassesText
import app.hudcompanion.glasses.text.FakeGlassesText.Kind
import app.hudcompanion.kit.KitChecks
import app.hudcompanion.service.GlassesController
import app.hudcompanion.service.GlassesOwner
import app.hudcompanion.ui.PageId
import app.hudcompanion.ui.ShellActivity
import app.hudcompanion.ui.ShellRig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runners.MethodSorters

/**
 * Settings > Glasses with a stored pin on the emulator, the Forget confirm as the kit's bottom sheet: Forget in the
 * sheet drops the pin and closes it, Cancel, Back and a tap on the dimmed page close it and forget nothing, and the
 * Forget card is still on the page afterwards. The sheet is found and tapped through the accessibility tree, like a
 * user's finger would; the controller is the real one over a fake adapter. One screenshot of the open sheet
 * (`T1380SHOT ds25-forget-sheet-...` in logcat).
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class GlassesForgetSheetInstrumentedTest {
    private val display = DisplayRig()
    private val rig = ShellRig(display)
    private val harness = ScreenConformance()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fake = FakeGlassesText()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val glasses = GlassesController({ fake }, scope, pinKept = { true })

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig.kit)

    @After
    fun giveTheControllerBack() {
        GlassesOwner.install(null)
        scope.cancel()
    }

    private fun word(id: Int) = rig.target.getString(id)

    private fun forgetCardWord() = word(R.string.app_glasses_forget)

    private fun title() = word(R.string.app_dialog_forget_title)

    private fun node(text: String): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return root.findAccessibilityNodeInfosByText(text).firstOrNull { it.text?.toString() == text }
    }

    private fun waitFor(
        what: String,
        present: Boolean,
        text: String,
    ) {
        val end = System.currentTimeMillis() + WAIT_MS
        while ((node(text) != null) != present && System.currentTimeMillis() < end) Thread.sleep(POLL_MS)
        assertEquals("$what: \"$text\" is ${if (present) "shown" else "gone"}", present, node(text) != null)
    }

    private fun tapNode(text: String) {
        val bounds = Rect().also { checkNotNull(node(text)) { "no \"$text\" on screen" }.getBoundsInScreen(it) }
        KitChecks.tapPx(bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun pageWithTheSheetOpen(): ShellActivity {
        GlassesOwner.install(glasses)
        val activity = rig.show(Viewport.REFERENCE)
        rig.open(activity, PageId.GLASSES)
        waitFor("the page", present = true, text = forgetCardWord())
        tapNode(forgetCardWord())
        waitFor("the sheet", present = true, text = title())
        return activity
    }

    private fun forgets() = fake.calls.count { it.kind == Kind.FORGET }

    private fun assertSheetClosedAndNothingForgotten() {
        waitFor("the sheet", present = false, text = title())
        assertEquals("nothing was forgotten", 0, forgets())
        assertNotNull("the Forget card is still on the page", node(forgetCardWord()))
    }

    @Test
    fun aForgetInTheSheetForgetsAndClosesIt() {
        pageWithTheSheetOpen()
        harness.shoot("ds25-forget-sheet-${Viewport.REFERENCE.label}", logcat = true)
        tapNode(word(R.string.app_dialog_forget))
        waitFor("the sheet", present = false, text = title())
        assertEquals("the key was dropped once", 1, forgets())
    }

    @Test
    fun bCancelClosesTheSheetAndForgetsNothing() {
        pageWithTheSheetOpen()
        tapNode(word(R.string.app_dialog_cancel))
        assertSheetClosedAndNothingForgotten()
    }

    @Test
    fun cBackClosesTheSheetAndForgetsNothing() {
        val activity = pageWithTheSheetOpen()
        rig.pressBack()
        assertSheetClosedAndNothingForgotten()
        assertEquals(
            "Back closed the sheet only, the page stays",
            word(R.string.app_glasses_title),
            rig.title(activity),
        )
    }

    @Test
    fun dATapOnTheDimmedPageClosesTheSheetAndForgetsNothing() {
        pageWithTheSheetOpen()
        KitChecks.tapScreen(SCRIM_X_DP, SCRIM_Y_DP)
        assertSheetClosedAndNothingForgotten()
    }

    @Test
    fun eTheSheetIsGoneAfterTheFirstCancelSoItOpensAgain() {
        pageWithTheSheetOpen()
        tapNode(word(R.string.app_dialog_cancel))
        waitFor("the sheet", present = false, text = title())
        assertNull(node(title()))
        tapNode(forgetCardWord())
        waitFor("the sheet again", present = true, text = title())
        assertTrue("Forget is offered again", node(word(R.string.app_dialog_forget)) != null)
        assertFalse("nothing forgotten yet", forgets() > 0)
    }

    private companion object {
        private const val WAIT_MS = 5_000L
        private const val POLL_MS = 100L

        /** On the dimmed page above the sheet (below the status bar, where an injected tap would be refused). */
        private const val SCRIM_X_DP = 206f
        private const val SCRIM_Y_DP = 120f
    }
}
