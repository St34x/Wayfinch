// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.KitFormsActivity
import app.hudcompanion.shell.kit.KitField
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.379b round 1, text fields on api36: 56 dp high between the 16 dp margins, label as body text inside and as a
 * caption once focused or filled, 1 dp `outline` / 2 dp `accent` / 2 dp `critical` edge, error glyph 24 dp at x 380,
 * error text 4 dp below from x 32; TalkBack reads the label as the input's name and the error as its error; the
 * whole forms page conforms to T1.380's rules at the four viewports. One recipe number per test.
 */
class KitFieldInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.FORMS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val both = listOf(Viewport.REFERENCE, Viewport.SMALL)

    private fun each(
        viewports: List<Viewport>,
        check: (KitFormsActivity, Viewport) -> Unit,
    ) = viewports.forEach { check(rig.show(it) as KitFormsActivity, it) }

    private fun KitFormsActivity.fields(): List<KitField> = findViewById<View>(android.R.id.content).all()

    private fun KitFormsActivity.field(label: String): KitField =
        fields().first { it.labelView.text.toString() == label }

    private fun onMain(body: () -> Unit) = instrumentation.runOnMainSync(body)

    /** The box of a field without its error text (the field view includes it). */
    private fun KitField.boxDp() = input.boundsDp()

    @Test
    fun aFieldIs56HighBetweenTheMargins() =
        each(both) { activity, viewport ->
            activity.fields().forEach {
                val box = it.boxDp()
                KitChecks.near("height", box.height(), 56f)
                KitChecks.near("left", box.left, 16f)
                KitChecks.near("right", viewport.widthDp - box.right, 16f)
            }
        }

    @Test
    fun theErrorTextSitsFromX32() =
        each(both) { activity, _ ->
            val field = activity.field("Field with an error")
            val error = field.all<android.widget.TextView>().first { it.text == "This link is not valid" }
            KitChecks.near("error x", error.boundsDp().left, 32f)
        }

    @Test
    fun theErrorTextSitsFourBelowTheField() =
        each(both) { activity, _ ->
            val field = activity.field("Field with an error")
            val error = field.all<android.widget.TextView>().first { it.text == "This link is not valid" }
            KitChecks.near("error gap", error.boundsDp().top - field.boxDp().bottom, 4f)
        }

    @Test
    fun theErrorGlyphIs24DpAtTheEndOfTheField() =
        each(both) { activity, viewport ->
            val field = activity.field("Field with an error")
            val glyph = field.all<View>().first { it.javaClass.simpleName == "GlyphView" }.boundsDp()
            KitChecks.near("glyph size", glyph.width(), 24f)
            KitChecks.near("glyph end", viewport.widthDp - glyph.right, 32f)
        }

    @Test
    fun aFieldWithoutAnErrorHasNoGlyphAndNoSupportingText() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Empty field")
            assertTrue("glyph shown", field.all<View>().none { it.javaClass.simpleName == "GlyphView" && it.isShown })
            assertEquals("the field is its box alone", field.boxDp().height(), field.boundsDp().height(), 0.6f)
        }

    @Test
    fun anEmptyUnfocusedFieldShowsItsLabelAsBodyTextInsideTheBox() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Empty field")
            val style = KitStyle(activity)
            assertEquals("label size", style.spPx(16).toFloat(), field.labelView.textSize, 0.5f)
            KitChecks.near("label centred", field.labelView.boundsDp().centerY(), field.boxDp().centerY())
        }

    @Test
    fun aFilledFieldFloatsItsLabelAsACaptionAboveTheText() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Filled field")
            val style = KitStyle(activity)
            assertEquals("label size", style.spPx(12).toFloat(), field.labelView.textSize, 0.5f)
            assertTrue("label above the text", field.labelView.boundsDp().bottom <= field.input.boundsDp().centerY())
        }

    @Test
    fun focusFloatsTheLabelOfAnEmptyField() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Empty field")
            onMain { field.input.requestFocus() }
            Thread.sleep(SETTLE_MS)
            assertEquals("label size", KitStyle(activity).spPx(12).toFloat(), field.labelView.textSize, 0.5f)
        }

    @Test
    fun aFieldAtRestHasAOneDpOutlineEdge() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Empty field")
            val style = KitStyle(activity)
            KitChecks.pixelIs(field.input, 0.5f, 28f, style.outline)
            KitChecks.pixelIs(field.input, 1.5f, 28f, style.surface) // inside the edge: the field's surface fill
        }

    @Test
    fun aFocusedFieldHasATwoDpAccentEdge() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Empty field")
            onMain { field.input.requestFocus() }
            Thread.sleep(SETTLE_MS)
            KitChecks.pixelIs(field.input, 1.5f, 28f, KitStyle(activity).accent)
        }

    @Test
    fun aFieldInErrorHasATwoDpCriticalEdge() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Field with an error")
            KitChecks.pixelIs(field.input, 1.5f, 28f, KitStyle(activity).critical)
        }

    @Test
    fun aFieldReportsTheTextTyped() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Empty field")
            val heard = mutableListOf<String>()
            field.onChange = { heard += it }
            onMain { field.input.setText("abc") }
            assertEquals(listOf("abc"), heard)
            assertEquals("abc", field.value)
        }

    @Test
    fun theInputIsNamedByItsLabelAndItsErrorIsReadAsAnError() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val field = activity.field("Field with an error")
            val node: AccessibilityNodeInfo = field.input.createAccessibilityNodeInfo()
            assertEquals("name", "Field with an error", KitChecks.labelText(field.input)?.toString())
            assertEquals("error", "This link is not valid", node.error?.toString())
            assertTrue("invalid", node.isContentInvalid)
            val plain = activity.field("Empty field").input.createAccessibilityNodeInfo()
            assertFalse("no error on a field without one", plain.isContentInvalid)
        }

    @Test
    fun everyControlOfTheFormsPageHasAName() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val controls = activity.findViewById<View>(android.R.id.content).all<View>()
            val unnamed =
                controls.filter { it.isClickable || it is EditText }.filter {
                    val node = it.createAccessibilityNodeInfo()
                    val label = KitChecks.labelText(it)
                    node.text.isNullOrBlank() && node.contentDescription.isNullOrBlank() && label == null
                }
            assertTrue("controls without a name: $unnamed", unnamed.isEmpty())
        }

    private fun conforms(viewport: Viewport) {
        val report = ScreenConformance().inspect(rig.show(viewport), "kit-forms", viewport)
        val broken = KitChecks.unallowed(report, viewport)
        assertTrue("T1.380 rules broken: ${report.summary()}", broken.isEmpty())
        assertTrue("too few targets measured: ${report.summary()}", report.targets >= FORMS_TARGETS)
    }

    @Test
    fun theFormsPageConformsAt412x915() = conforms(Viewport.REFERENCE)

    @Test
    fun theFormsPageConformsAt360x640() = conforms(Viewport.SMALL)

    @Test
    fun theFormsPageConformsAt412x915Font200() = conforms(Viewport.REFERENCE_200)

    @Test
    fun theFormsPageConformsAt360x640Font200() = conforms(Viewport.SMALL_200)

    private companion object {
        const val SETTLE_MS = 700L

        /** Six buttons, the two of the pair and three fields. */
        const val FORMS_TARGETS = 11
    }
}
