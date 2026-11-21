// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hudcompanion.uitokens.generated.Radius
import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import app.hudcompanion.uitokens.generated.Color as TokenColor

/** A token constant becomes the same Compose value the adapter promises, once. */
class TokenAdapterTest {
    @Test
    fun `a dp token becomes a Dp`() {
        assertEquals(16.dp, TokenAdapter.dp(Space.SCREEN_MARGIN_DP))
        assertEquals(12.dp, TokenAdapter.dp(Radius.CONTAINER_DP))
    }

    @Test
    fun `an sp token becomes a TextUnit`() {
        assertEquals(14.sp, TokenAdapter.sp(Type.LABEL_SP))
    }

    @Test
    fun `an ARGB token becomes a Color`() {
        assertEquals(Color(0xFF616161), TokenAdapter.color(TokenColor.Phone.MUTED))
    }
}
