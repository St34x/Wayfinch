// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.home

import android.content.Context
import android.widget.FrameLayout
import app.hudcompanion.shell.kit.GlassesPreview
import app.hudcompanion.shell.kit.KitStyle
import app.hudcompanion.shell.kit.MirrorZone

/**
 * The Home glasses mirror (T1.412, `10-phone-screens.md` section 7.2 preview): a drop-in for the [GlassesPreview]
 * placeholder of the shell kit (same [show] and [on], same 2:1 height rule = 576:288). It sits in the Home mirror zone
 * (T1.263b round 2, operator 2026-11-09 evening: the band one step darker than the page, [MirrorZone]) and draws NO
 * frame of any kind (operator 2026-11-14/15: the mirrored screen sits flat on the zone; no outline, stroke, fill,
 * radius or shadow). It hosts [GlassesPictureView] over the placeholder and paints the phone's own copy of the
 * glasses screen (GS-4, [MirrorScreen]): green ink while the glasses display is active, the off ink otherwise
 * ([mirrorLook]). No chip, no caption (round 6); the picture is one image for screen readers (the placeholder carries
 * the description, the picture view is hidden from accessibility).
 */
internal class MirrorCard(
    context: Context,
    style: KitStyle,
) : FrameLayout(context) {
    private val base = GlassesPreview(context, style)
    private val picture = GlassesPictureView(context, style)

    /** True while the copy is green (the glasses display is active, [mirrorGreen]). */
    var on: Boolean = false
        private set

    init {
        listOf(base, picture).forEach { addView(it, LayoutParams(MATCH, MATCH)) }
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
    ) {
        val height = MeasureSpec.getSize(widthMeasureSpec) / ASPECT
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    /** The placeholder's call, so HomePage can swap the class alone: the screen [on] or off, named [description]. */
    fun show(
        on: Boolean,
        description: CharSequence,
    ) {
        this.on = on
        base.show(on, description)
    }

    /**
     * Paints [model]'s panel: the copy of the glasses [screen], green at the brightness [level] (0..100) while the
     * display is active, named [description]. A hidden panel hides the card.
     */
    fun show(
        model: MirrorCardModel,
        screen: MirrorScreen,
        level: Int,
        description: CharSequence,
    ) {
        val look = mirrorLook(model.panel, screen.green, level)
        visibility = if (look == null) GONE else VISIBLE
        if (look == null) return
        show(look.displayOn, description)
        picture.show(screen.picture, look.gain, look.displayOn, screen.dim)
    }

    private companion object {
        const val MATCH = LayoutParams.MATCH_PARENT

        /** 576 : 288, the glasses' screen. */
        const val ASPECT = 2
    }
}
