// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.view.View
import app.hudcompanion.shell.kit.KitStyle
import java.io.ByteArrayOutputStream

private const val SHOT_CHUNK = 3000
private const val SHOT_PNG_QUALITY = 100

/**
 * [view] (laid out) over the page's `background`, scaled by [scale], as a PNG printed in base64 lines
 * `<tag>: <state> <i>/<n> <chunk>` on stdout (it lands in logcat as the dict3-shot shots do; the UI-5 sheet script
 * joins the lines of one state). One helper for the attachment classes' shots.
 */
internal fun logShot(
    view: View,
    tag: String,
    state: String,
    scale: Float,
) {
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(KitStyle(view.context).background)
    view.draw(Canvas(bitmap))
    val out = Bitmap.createScaledBitmap(bitmap, (view.width * scale).toInt(), (view.height * scale).toInt(), true)
    val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, SHOT_PNG_QUALITY, it) }
    val text = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    val parts = text.chunked(SHOT_CHUNK)
    parts.forEachIndexed { i, part -> println("$tag: $state ${i + 1}/${parts.size} $part") }
}
