// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.kit

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.ImageView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.conformance.DisplayRig
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.conformance.Viewport
import app.hudcompanion.debug.KitBannersActivity
import app.hudcompanion.shell.kit.KitActionBanner
import app.hudcompanion.shell.kit.KitRowBanner
import app.hudcompanion.shell.kit.KitStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

/**
 * T1.379b round 2, banners on api36, in dp from the window: a row banner is at least 72 high with the icon at x 32,
 * the text from x 72 and a 24 dp chevron ending at x 380, and the whole card is one button with a ripple; an action
 * banner is at least 164 high with its two buttons end-aligned and 8 apart, no target itself. One recipe number per
 * test. The snackbar and the dialog are in `KitOverlaysInstrumentedTest`.
 */
class KitBannersInstrumentedTest {
    private val display = DisplayRig()
    private val rig = KitRig(display, KitRig.BANNERS)

    @get:Rule val rules: RuleChain = RuleChain.outerRule(display).around(rig)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val both = listOf(Viewport.REFERENCE, Viewport.SMALL)

    private fun each(
        viewports: List<Viewport>,
        check: (KitBannersActivity, Viewport) -> Unit,
    ) = viewports.forEach { check(rig.show(it) as KitBannersActivity, it) }

    private fun Activity.rows(): List<KitRowBanner> = findViewById<View>(android.R.id.content).all()

    private fun Activity.actions(): List<KitActionBanner> = findViewById<View>(android.R.id.content).all()

    private fun onMain(body: () -> Unit) = instrumentation.runOnMainSync(body)

    @Test
    fun aRowBannerIsAtLeast72HighBetweenTheMargins() =
        each(both) { activity, viewport ->
            activity.rows().forEach {
                val box = it.boundsDp()
                assertTrue("height ${box.height()}", box.height() >= 72f - 0.6f)
                KitChecks.near("left", box.left, 16f)
                KitChecks.near("right", viewport.widthDp - box.right, 16f)
            }
        }

    @Test
    fun aRowBannerHasItsIconAtX32() =
        each(both) { activity, _ ->
            val icon =
                activity
                    .rows()
                    .first()
                    .all<ImageView>()
                    .single()
                    .boundsDp()
            KitChecks.near("icon x", icon.left, 32f)
            KitChecks.near("icon size", icon.width(), 24f)
        }

    @Test
    fun aRowBannerTextStartsAtX72AndEndsBeforeTheChevron() =
        each(both) { activity, viewport ->
            val banner = activity.rows().first()
            val title = banner.titleView.boundsDp()
            KitChecks.near("title x", title.left, 72f)
            assertTrue("text ends at ${title.right}", title.right <= viewport.widthDp - 64f + 0.6f)
        }

    @Test
    fun aRowBannerHasAChevronOf24EndingAtX380() =
        each(both) { activity, viewport ->
            val chevron = checkNotNull(activity.rows().first().chevronView).boundsDp()
            KitChecks.near("chevron size", chevron.width(), 24f)
            KitChecks.near("chevron end", viewport.widthDp - chevron.right, 32f)
        }

    @Test
    fun theWholeRowBannerIsOneButtonThatClicksFromItsEdge() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val banner = activity.rows().first()
            val node = banner.createAccessibilityNodeInfo()
            assertTrue("clickable", node.isClickable)
            assertEquals("android.widget.Button", node.className.toString())
            KitChecks.tap(banner, 4f) // the card's left edge, far from the text and the chevron
            assertEquals(listOf("row"), activity.taps)
        }

    @Test
    fun aRowBannerHasARippleThatIsClippedToItsRoundedShape() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val banner = activity.rows().first()
            val style = KitStyle(activity)
            assertTrue("ripple", banner.background is RippleDrawable)
            onMain { banner.isPressed = true }
            Thread.sleep(SETTLE_MS)
            KitChecks.pixelIs(banner, 1f, 1f, style.background) // outside the radius 12: still the page
            assertTrue(
                "the ripple painted inside the card",
                KitChecks.pixel(banner, 40f, 6f) != style.surface,
            )
        }

    @Test
    fun aCriticalBannerTintsItsIconWithCritical() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val style = KitStyle(activity)
            val critical = opaqueColours(activity.rows()[1])
            assertTrue("critical icon ${hexes(critical)}", KitChecks.sameColour(critical, style.critical and RGB_MASK))
            val normal = opaqueColours(activity.rows()[0])
            assertTrue("normal icon ${hexes(normal)}", KitChecks.sameColour(normal, style.onSurface and RGB_MASK))
        }

    private fun hexes(colours: Set<Int>): List<String> = colours.map { "#%06X".format(it) }

    private fun opaqueColours(banner: KitRowBanner): Set<Int> {
        val drawable = banner.all<ImageView>().single().drawable
        val side = SAMPLE_PX
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, side, side)
        drawable.draw(Canvas(bitmap))
        val pixels = IntArray(side * side).also { bitmap.getPixels(it, 0, side, 0, 0, side, side) }
        return pixels.filter { (it ushr ALPHA_SHIFT) == OPAQUE }.map { it and RGB_MASK }.toSet()
    }

    @Test
    fun anActionBannerIsAtLeast164HighEvenWithAOneLineBody() =
        each(both) { activity, _ ->
            val short = activity.actions()[0].boundsDp()
            KitChecks.near("short body", short.height(), 164f)
        }

    @Test
    fun anActionBannerGrowsPast164WithALongBody() =
        each(listOf(Viewport.SMALL)) { activity, _ ->
            val long = activity.actions()[1].boundsDp()
            assertTrue("height ${long.height()}", long.height() > 164f + 1f)
        }

    @Test
    fun anActionBannerEndAlignsItsTwoButtons() =
        each(both) { activity, viewport ->
            val primary = activity.actions()[0].primaryButton.boundsDp()
            KitChecks.near("primary end", viewport.widthDp - primary.right, 32f)
        }

    @Test
    fun anActionBannerKeepsItsButtons8ApartAnd48High() =
        each(both) { activity, _ ->
            val banner = activity.actions()[0]
            val secondary = banner.secondaryButton.boundsDp()
            val primary = banner.primaryButton.boundsDp()
            KitChecks.near("gap", primary.left - secondary.right, 8f)
            KitChecks.near("button height", primary.height(), 48f)
        }

    @Test
    fun theActionBannerButtonsHaveRadius8() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val primary = activity.actions()[0].primaryButton
            val style = KitStyle(activity)
            KitChecks.pixelIs(primary, 3f, 3f, style.accent) // 3 dp in from the corner: inside a radius 8, outside 12
        }

    @Test
    fun theActionBannerCardIsNoTarget() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val banner = activity.actions()[0]
            assertFalse("clickable", banner.isClickable)
            assertTrue("title and body are read as one item", banner.header.isScreenReaderFocusable)
        }

    @Test
    fun anActionBannerStacksItsButtonsRightAlignedAtFontScaleTwo() =
        each(listOf(Viewport.REFERENCE_200, Viewport.SMALL_200)) { activity, _ ->
            val banner = activity.actions()[0]
            val secondary = banner.secondaryButton.boundsDp()
            val primary = banner.primaryButton.boundsDp()
            KitChecks.near("same right edge", primary.right, secondary.right)
            KitChecks.near("gap", secondary.top - primary.bottom, 8f)
        }

    @Test
    fun everyBannerControlHasAName() =
        each(listOf(Viewport.REFERENCE)) { activity, _ ->
            val controls = activity.findViewById<View>(android.R.id.content).all<View>().filter { it.isClickable }
            assertTrue("controls: ${controls.size}", controls.size >= BANNER_CONTROLS)
            val unnamed = controls.filter { KitChecks.spokenName(it).isBlank() }
            assertTrue("controls without a name: $unnamed", unnamed.isEmpty())
            assertEquals(
                "Hermes link is stopped Turn it on in Settings",
                KitChecks.spokenName(activity.rows().first()),
            )
        }

    private fun conforms(viewport: Viewport) {
        val report = ScreenConformance().inspect(rig.show(viewport), "kit-banners", viewport)
        val broken = KitChecks.unallowed(report, viewport)
        assertTrue("T1.380 rules broken: ${report.summary()}", broken.isEmpty())
        assertTrue("too few targets measured: ${report.summary()}", report.targets >= BANNER_CONTROLS)
    }

    @Test
    fun theBannersPageConformsAt412x915() = conforms(Viewport.REFERENCE)

    @Test
    fun theBannersPageConformsAt360x640() = conforms(Viewport.SMALL)

    @Test
    fun theBannersPageConformsAt412x915Font200() = conforms(Viewport.REFERENCE_200)

    @Test
    fun theBannersPageConformsAt360x640Font200() = conforms(Viewport.SMALL_200)

    private companion object {
        const val SETTLE_MS = 700L
        const val SAMPLE_PX = 48
        const val ALPHA_SHIFT = 24
        const val OPAQUE = 0xFF
        const val RGB_MASK = 0xFFFFFF

        /** Two row banners and the two buttons of each of two action banners. */
        const val BANNER_CONTROLS = 6
    }
}
