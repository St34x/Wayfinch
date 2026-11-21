// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.uitokens

import app.hudcompanion.uitokens.generated.Color
import app.hudcompanion.uitokens.generated.Component
import app.hudcompanion.uitokens.generated.Elevation
import app.hudcompanion.uitokens.generated.Hud
import app.hudcompanion.uitokens.generated.IconSet
import app.hudcompanion.uitokens.generated.Motion
import app.hudcompanion.uitokens.generated.Opacity
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Reserved
import app.hudcompanion.uitokens.generated.Shape
import app.hudcompanion.uitokens.generated.Size
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Stroke
import app.hudcompanion.uitokens.generated.TOKENS_STATUS
import app.hudcompanion.uitokens.generated.ThemeTokens
import app.hudcompanion.uitokens.generated.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The generated constants of tokens.json compile and carry its values: a colour, a size, the layers and the status. */
class TokensTest {
    @Test
    fun `a colour is a Long ARGB constant`() {
        assertEquals(0xFF00FF00, Color.Hud.FG)
        assertEquals(0xFF111111, Color.Phone.ON_SURFACE)
    }

    @Test
    fun `a size is an Int constant that carries its unit in the name`() {
        assertEquals(16, Space.Phone.M_DP)
    }

    @Test
    fun `a count carries no unit while a length keeps it`() {
        assertEquals(8, Hud.Text.LINES)
        assertEquals(27, Hud.Text.LINE_PITCH_PX)
    }

    @Test
    fun `the tokens are marked as placeholders`() {
        assertEquals("placeholder", TOKENS_STATUS)
    }

    @Test
    fun `the radius default is 12 with a nested step of 8 and the overlay follows the container`() {
        assertEquals(12, Radius.CONTAINER_DP)
        assertEquals(8, Radius.NESTED_DP)
        assertEquals(Radius.CONTAINER_DP, Radius.OVERLAY_DP)
        assertEquals(Radius.CONTAINER_DP, Radius.CONTROL_DP)
        assertEquals(Shape.Phone.SAFE_DP, Radius.SAFE_DP)
    }

    @Test
    fun `edge inset touch minimum bottom bar and elevation levels are the decided numbers`() {
        assertEquals(16, Space.SCREEN_MARGIN_DP)
        assertEquals(48, Size.TOUCH_MIN_DP)
        assertEquals(64, Component.Bar.BOTTOM_HEIGHT_DP)
        val levels = listOf(Elevation.FLAT_DP, Elevation.SHEET_DP, Elevation.MENU_DP, Elevation.DIALOG_DP)
        assertEquals(listOf(0, 1, 3, 6), levels)
    }

    @Test
    fun `phone spacing steps are multiples of 4 and HUD steps multiples of 2`() {
        val phone = listOf(Space.Phone.XS_DP, Space.Phone.S_DP, Space.Phone.SM_DP, Space.Phone.M_DP)
        val phoneBig = listOf(Space.Phone.L_DP, Space.Phone.XL_DP, Space.Phone.XXL_DP)
        val phoneEdge = listOf(Space.Phone.MARGIN_DP, Space.Phone.MARGIN_MEDIUM_DP)
        val hud = listOf(Space.Hud.XS_PX, Space.Hud.S_PX, Space.Hud.M_PX, Space.Hud.L_PX, Space.Hud.XL_PX)
        val hudBig = listOf(Space.Hud.XXL_PX, Space.Hud.TILE_GAP_PX, Space.Hud.GUTTER_GAP_PX, Space.Hud.GLANCE_GAP_PX)
        assertTrue((phone + phoneBig + phoneEdge).all { it % 4 == 0 }, "phone steps")
        assertTrue((hud + hudBig).all { it % 2 == 0 }, "HUD steps")
    }

    @Test
    fun `a semantic alias carries the value of its primitive and a component the value of its role`() {
        assertEquals(Space.Phone.M_DP, Space.CARD_DP)
        assertEquals(Space.CARD_DP, Component.Card.PADDING_DP)
        assertEquals(Radius.CONTAINER_DP, Component.Card.RADIUS_DP)
        assertEquals(Radius.NESTED_DP, Component.Button.RADIUS_IN_CONTAINER_DP)
        assertEquals(Size.Phone.BUTTON_H_DP, Component.Button.HEIGHT_DP)
    }

    @Test
    fun `ThemeTokens defaults are the built-in light theme and carry no reserved role`() {
        assertEquals(Color.Phone.SURFACE, ThemeTokens().surface)
        assertEquals(Radius.CONTAINER_DP, ThemeTokens().radiusDp)
        val reserved = Regex("critical|warning|^ok$|safe|status|cue|listening|link", RegexOption.IGNORE_CASE)
        val fields = ThemeTokens::class.java.declaredFields.map { it.name }
        assertTrue(fields.none { reserved.containsMatchIn(it) }, "ThemeTokens fields $fields")
    }

    @Test
    fun `a reserved role has a light and a dark value outside ThemeTokens`() {
        assertEquals(0xFFB3261E, Reserved.Status.CRITICAL_LIGHT)
        assertEquals(0xFFFF8A80, Reserved.Status.CRITICAL_DARK)
        assertEquals(Reserved.Status.CRITICAL_LIGHT, Reserved.Cue.LISTENING_LIGHT)
    }

    @Test
    fun `the literals that became tokens keep their values`() {
        assertEquals(156, Size.Phone.COLUMN_MIN_DP)
        assertEquals(Size.Phone.COLUMN_MIN_DP, Component.Tile.COLUMN_MIN_DP)
        assertEquals(80, Size.Phone.BUBBLE_MAX_SHARE_PERCENT)
        assertEquals(Size.Phone.BUBBLE_MAX_SHARE_PERCENT, Component.Bubble.MAX_SHARE_PERCENT)
        val switch = listOf(Component.Switch.TRACK_W_DP, Component.Switch.TRACK_H_DP)
        assertEquals(listOf(52, 32), switch)
        assertEquals(listOf(24, 16), listOf(Component.Switch.THUMB_ON_DP, Component.Switch.THUMB_OFF_DP))
        assertEquals(listOf(400, 500), listOf(Type.WEIGHT_REGULAR, Type.WEIGHT_MEDIUM))
        assertEquals("pixel_v6", IconSet.ID)
    }

    @Test
    fun `every themeable group has a ThemeTokens field whose default is the token constant`() {
        val theme = ThemeTokens()
        assertEquals(Color.Phone.SLIDER_FILL, theme.sliderFill)
        assertEquals(Color.Phone.SURFACE_WELL, theme.surfaceWell)
        assertEquals(Space.CARD_DP, theme.spaceCardDp)
        assertEquals(Size.ICON_DP, theme.sizeIconDp)
        assertEquals(Radius.NESTED_DP, theme.radiusNestedDp)
        assertEquals(Stroke.FOCUS_DP, theme.strokeFocusDp)
        assertEquals(Elevation.DIALOG_DP, theme.elevationDialogDp)
        assertEquals(Type.TITLE_SP, theme.typeTitleSp)
        assertEquals(Type.BODY_LINE_SP, theme.typeBodyLineSp)
        assertEquals(Type.WEIGHT_MEDIUM, theme.typeWeightMedium)
        assertEquals(Type.FAMILY, theme.typeFamily)
        assertEquals(Opacity.DISABLED_PERCENT, theme.opacityDisabledPercent)
        assertEquals(Motion.SNACKBAR_MS, theme.motionSnackbarMs)
        assertEquals(IconSet.ID, theme.iconSetId)
        assertEquals(Component.Button.HEIGHT_DP, theme.componentButtonHeightDp)
        assertEquals(Component.Tile.COLUMN_MIN_DP, theme.componentTileColumnMinDp)
        assertEquals(Component.Bubble.MAX_SHARE_PERCENT, theme.componentBubbleMaxSharePercent)
        assertEquals(Component.Switch.TRACK_W_DP, theme.componentSwitchTrackWDp)
    }

    @Test
    fun `ThemeTokens has no field for a HUD token or the touch target floor`() {
        val fixed = Regex("touch|hud|^ink|safe", RegexOption.IGNORE_CASE)
        val fields =
            ThemeTokens::class.java.declaredFields
                .map { it.name }
                .filterNot { it == "Companion" }
        assertTrue(fields.size > 80, "ThemeTokens fields ${fields.size}")
        assertTrue(fields.none { fixed.containsMatchIn(it) }, "ThemeTokens fields $fields")
        assertEquals(48, Size.TOUCH_MIN_DP)
    }
}
