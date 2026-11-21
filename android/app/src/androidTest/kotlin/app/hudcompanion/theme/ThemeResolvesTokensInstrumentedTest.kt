// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.theme

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.uitokens.generated.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA of T1.378, acceptance row "window = background, text = on_surface in light and dark" (the S0-1 pixel check):
 * the theme resolved on the device in each night mode, a rendered pixel of the window background and the default
 * TextView text colour equal the generated tokens.
 */
class ThemeResolvesTokensInstrumentedTest {
    private fun themed(night: Boolean): Context {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration)
        val mode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
        return ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_Wayfinch)
    }

    private fun resolved(
        ctx: Context,
        attr: Int,
    ): Int {
        val value = TypedValue()
        assertTrue("attribute $attr does not resolve", ctx.theme.resolveAttribute(attr, value, true))
        assertTrue(
            "attribute $attr is not a colour (type ${value.type})",
            value.type >= TypedValue.TYPE_FIRST_COLOR_INT,
        )
        return value.data
    }

    private fun windowPixel(ctx: Context): Int {
        val styled = ctx.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        val drawable = checkNotNull(styled.getDrawable(0)) { "no window background" }
        styled.recycle()
        val bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, SIDE, SIDE)
        drawable.draw(Canvas(bitmap))
        return bitmap.getPixel(1, 1)
    }

    @Test
    fun lightModeResolvesTheLightTokens() {
        val ctx = themed(night = false)
        assertEquals(Color.Phone.BACKGROUND.toInt(), resolved(ctx, android.R.attr.windowBackground))
        assertEquals(Color.Phone.BACKGROUND.toInt(), resolved(ctx, android.R.attr.colorBackground))
        assertEquals(Color.Phone.ON_SURFACE.toInt(), resolved(ctx, android.R.attr.textColorPrimary))
        assertEquals(Color.Phone.MUTED.toInt(), resolved(ctx, android.R.attr.textColorSecondary))
        assertEquals(Color.Phone.ACCENT.toInt(), resolved(ctx, android.R.attr.colorAccent))
    }

    @Test
    fun darkModeResolvesTheDarkTokens() {
        val ctx = themed(night = true)
        assertEquals(Color.PhoneDark.BACKGROUND.toInt(), resolved(ctx, android.R.attr.windowBackground))
        assertEquals(Color.PhoneDark.BACKGROUND.toInt(), resolved(ctx, android.R.attr.colorBackground))
        assertEquals(Color.PhoneDark.ON_SURFACE.toInt(), resolved(ctx, android.R.attr.textColorPrimary))
        assertEquals(Color.PhoneDark.MUTED.toInt(), resolved(ctx, android.R.attr.textColorSecondary))
        assertEquals(Color.PhoneDark.ACCENT.toInt(), resolved(ctx, android.R.attr.colorAccent))
    }

    @Test
    fun theRenderedWindowBackgroundPixelIsTheBackgroundToken() {
        assertEquals(Color.Phone.BACKGROUND.toInt(), windowPixel(themed(night = false)))
        assertEquals(Color.PhoneDark.BACKGROUND.toInt(), windowPixel(themed(night = true)))
    }

    @Test
    fun aDefaultTextViewDrawsInOnSurfaceInBothModes() {
        assertEquals(Color.Phone.ON_SURFACE.toInt(), TextView(themed(night = false)).currentTextColor)
        assertEquals(Color.PhoneDark.ON_SURFACE.toInt(), TextView(themed(night = true)).currentTextColor)
    }

    @Test
    fun negativeLightAndDarkDiffer() {
        assertTrue(windowPixel(themed(night = false)) != windowPixel(themed(night = true)))
    }

    private companion object {
        const val SIDE = 4
    }
}
