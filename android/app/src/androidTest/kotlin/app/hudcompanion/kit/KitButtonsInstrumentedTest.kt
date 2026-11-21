// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.KitFormsActivity
import app.hudcompanion.shell.kit.KitAction
import app.hudcompanion.shell.kit.KitActionArea
import app.hudcompanion.shell.kit.KitButton
import app.hudcompanion.shell.kit.KitButtonPair
import app.hudcompanion.shell.kit.KitButtonSpec
import app.hudcompanion.shell.kit.KitButtonStyle
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.util.concurrent.atomic.AtomicReference

/**
 * T1.379b round 1, buttons / action area / progress on api36, in dp from the window: a button is 48 high between the 16
 * dp margins, two buttons 8 apart, stacked from font scale 1.5, the action area 80 and 136 high, the progress bar 4
 * high under the app bar. One recipe number per test, so a planted change of that number has its own red test.
 */
class KitButtonsInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.FORMS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val both = listOf(Viewport.REFERENCE, Viewport.SMALL)

    private fun each(
        viewports: List<Viewport>,
        check: (KitFormsActivity, Viewport) -> Unit,
    ) = viewports.forEach { check(rig.show(it) as KitFormsActivity, it) }

    private fun Activity.buttons(): List<KitButton> = findViewById<View>(android.R.id.content).all()

    private fun Activity.button(label: String): KitButton = buttons().first { it.text.toString() == label }

    private fun onMain(body: () -> Unit) = instrumentation.runOnMainSync(body)

    /** Builds views on the main thread (some views need its looper) and hands them back. */
    private fun <T : Any> onMainResult(body: () -> T): T {
        val out = AtomicReference<T>()
        instrumentation.runOnMainSync { out.set(body()) }
        return checkNotNull(out.get())
    }

    @Test
    fun everyButtonStyleIs48HighBetweenTheMargins() =
        each(both) { activity, viewport ->
            listOf("Filled button", "Outlined button", "Text button", "Forget these glasses").forEach {
                val box = activity.button(it).boundsDp()
                KitChecks.near("$it height", box.height(), 48f)
                KitChecks.near("$it left", box.left, 16f)
                KitChecks.near("$it right", viewport.widthDp - box.right, 16f)
            }
        }

    @Test
    fun aLongLabelGrowsTheButtonAtFontScaleTwoAndStaysInsideTheMargins() =
        each(listOf(Viewport.REFERENCE_200, Viewport.SMALL_200)) { activity, viewport ->
            val box = activity.button("A button with a long label that wraps at large font sizes").boundsDp()
            assertTrue("grows past 48: ${box.height()}", box.height() > 48f + 1f)
            KitChecks.near("left", box.left, 16f)
            KitChecks.near("right", viewport.widthDp - box.right, 16f)
        }

    @Test
    fun aButtonOnTheScreenHasRadius12() =
        each(both) { activity, _ ->
            val filled = activity.button("Filled button")
            val accent = KitStyle(activity).accent
            val background = KitStyle(activity).background
            // 3 dp in from the corner is outside a radius 12 and inside a radius 8
            KitChecks.pixelIs(filled, 3f, 3f, background)
            KitChecks.pixelIs(filled, 24f, 24f, accent)
        }

    @Test
    fun aButtonInAContainerHasRadius8() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val style = KitStyle(activity)
            val spec = KitButtonSpec("Nested", inContainer = true)
            val nested = onMainResult { KitButton(activity, style, KitAction(spec) {}) }
            onMain { activity.page.addBlock(nested) }
            Thread.sleep(SETTLE_MS)
            onMain { activity.page.scroll.fullScroll(View.FOCUS_DOWN) }
            Thread.sleep(SETTLE_MS)
            KitChecks.pixelIs(nested, 3f, 3f, style.accent)
        }

    @Test
    fun twoButtonsStandSideBySideEightApartAtNormalFontScale() =
        each(both) { activity, viewport ->
            val pair = activity.findViewById<View>(android.R.id.content).all<KitButtonPair>().single()
            val left = pair.secondaryButton.boundsDp()
            val right = pair.primaryButton.boundsDp()
            val each = (viewport.widthDp - 32f - 8f) / 2f
            KitChecks.near("gap", right.left - left.right, 8f)
            KitChecks.near("left width", left.width(), each)
            KitChecks.near("right width", right.width(), each)
            KitChecks.near("same row", left.top, right.top)
        }

    @Test
    fun twoButtonsStackEightApartAtFontScaleTwoWithThePrimaryOnTop() =
        each(listOf(Viewport.REFERENCE_200, Viewport.SMALL_200)) { activity, viewport ->
            val pair = activity.findViewById<View>(android.R.id.content).all<KitButtonPair>().single()
            val top = pair.primaryButton.boundsDp()
            val under = pair.secondaryButton.boundsDp()
            KitChecks.near("gap", under.top - top.bottom, 8f)
            KitChecks.near("full width", top.width(), viewport.widthDp - 32f)
            KitChecks.near("full width", under.width(), viewport.widthDp - 32f)
        }

    @Test
    fun aDisabledButtonIsAnnouncedAsDisabledAndHasNoRipple() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val off = activity.button("Disabled button")
            val node = off.createAccessibilityNodeInfo()
            assertFalse("announced as enabled", node.isEnabled)
            assertEquals("android.widget.Button", node.className.toString())
            assertFalse("a disabled button has a ripple", off.background is RippleDrawable)
            assertTrue("an enabled button has none", activity.button("Filled button").background is RippleDrawable)
        }

    @Test
    fun aDisabledButtonIsDrawnAt38Percent() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            assertEquals(0.38f, activity.button("Disabled button").alpha, 0.001f)
            assertEquals(1f, activity.button("Filled button").alpha, 0f)
        }

    @Test
    fun aPressedOutlinedButtonFillsWithSurfaceVariant() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val outlined = activity.button("Outlined button")
            val style = KitStyle(activity)
            KitChecks.pixelIs(outlined, 24f, 10f, style.background) // at rest nothing is behind the label
            onMain { outlined.isPressed = true }
            Thread.sleep(SETTLE_MS)
            KitChecks.pixelIs(outlined, 24f, 10f, style.surfaceVariant)
        }

    @Test
    fun keyboardFocusDrawsATwoDpAccentRing() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val outlined = activity.button("Outlined button")
            val style = KitStyle(activity)
            KitChecks.pixelIs(outlined, 1.5f, 24f, style.background) // the resting edge is 1 dp: 1.5 dp is outside it
            onMain {
                outlined.isFocusableInTouchMode = true
                outlined.requestFocus()
            }
            Thread.sleep(SETTLE_MS)
            KitChecks.pixelIs(outlined, 1.5f, 24f, style.accent)
        }

    @Test
    fun anOutlinedButtonDrawsAOneDpOutline() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val outlined = activity.button("Outlined button")
            KitChecks.pixelIs(outlined, 0.5f, 24f, KitStyle(activity).outline)
        }

    private fun withActionArea(
        activity: KitFormsActivity,
        secondary: Boolean,
    ): KitActionArea {
        val primary = KitAction(KitButtonSpec("Go")) {}
        val second = if (secondary) KitAction(KitButtonSpec("Back", KitButtonStyle.OUTLINED)) {} else null
        val area = onMainResult { KitActionArea(activity, activity.style, primary, second) }
        onMain { activity.page.setActionArea(area) }
        Thread.sleep(SETTLE_MS)
        return area
    }

    @Test
    fun theActionAreaIs80HighWithOneButton() =
        each(both) { activity, viewport ->
            val box = withActionArea(activity, secondary = false).boundsDp()
            KitChecks.near("one button", box.height(), 80f)
            KitChecks.near("width", box.width(), viewport.widthDp.toFloat())
        }

    @Test
    fun theActionAreaIs136HighWithTwoButtons() =
        each(both) { activity, _ ->
            val box = withActionArea(activity, secondary = true).boundsDp()
            KitChecks.near("two buttons", box.height(), 136f)
        }

    @Test
    fun theActionAreaButtonsSpanTheMarginsAndStackEightApart() =
        each(both) { activity, viewport ->
            val area = withActionArea(activity, secondary = true)
            val primary = area.primaryButton.boundsDp()
            val secondary = checkNotNull(area.secondaryButton).boundsDp()
            KitChecks.near("button left", primary.left, 16f)
            KitChecks.near("button right", viewport.widthDp - primary.right, 16f)
            KitChecks.near("gap", secondary.top - primary.bottom, 8f)
        }

    @Test
    fun theActionAreaStaysVisibleAtTheBottomOfASmallScreen() =
        each(listOf(Viewport.SMALL)) { activity, viewport ->
            val area = withActionArea(activity, secondary = true).boundsDp()
            assertTrue("area ends at ${area.bottom} in ${viewport.heightDp}", area.bottom <= viewport.heightDp)
            assertTrue("area is on screen", area.top > 0f)
        }

    @Test
    fun theActionAreaShowsATopLineOnlyWhileContentIsUnderIt() =
        each(listOf(Viewport.SMALL)) { activity, _ ->
            val area = withActionArea(activity, secondary = true)
            val style = KitStyle(activity)
            assertTrue("content is under the area at rest", activity.page.scroll.canScrollVertically(1))
            KitChecks.pixelIs(area, 100f, 0.5f, style.outlineVariant)
            onMain { activity.page.scroll.fullScroll(View.FOCUS_DOWN) }
            Thread.sleep(SETTLE_MS)
            KitChecks.pixelIs(area, 100f, 0.5f, style.surface)
        }

    @Test
    fun theProgressBarIs4DpHighUnderTheAppBarAndNamedForTalkBack() =
        each(both) { activity, viewport ->
            onMain { activity.page.showProgress("Checking the link") }
            Thread.sleep(SETTLE_MS)
            val bar = checkNotNull(activity.page.progress).boundsDp()
            KitChecks.near("height", bar.height(), 4f)
            KitChecks.near("width", bar.width(), viewport.widthDp.toFloat())
            KitChecks.near(
                "top",
                bar.top,
                activity.page.appBar
                    .boundsDp()
                    .bottom,
            )
            val node: AccessibilityNodeInfo = checkNotNull(activity.page.progress).createAccessibilityNodeInfo()
            assertEquals("Checking the link", node.contentDescription.toString())
            onMain { activity.page.showProgress(null) }
            assertNull("hidden again", activity.page.progress)
        }

    private companion object {
        const val SETTLE_MS = 700L
    }
}
