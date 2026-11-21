// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The only place that turns a token constant of `:ui-tokens` into a Compose value (T1.368a): an `Int` of unit `dp` or
 * `sp` becomes a [Dp] or a [TextUnit], a `Long` ARGB colour a [Color]. A screen reads a semantic or component constant
 * and passes it here; it writes no number of its own.
 */
internal object TokenAdapter {
    fun dp(value: Int): Dp = value.dp

    fun sp(value: Int): TextUnit = value.sp

    fun color(argb: Long): Color = Color(argb)
}
