// SPDX-License-Identifier: Apache-2.0
@file:Suppress("MatchingDeclarationName", "ktlint:standard:filename") // reason: file name kept (DS-24 baseline)

package app.hudcompanion.debug

import app.hudcompanion.uitokens.generated.Space
import app.hudcompanion.uitokens.generated.Type

/**
 * The numbers of the debug / diagnostic screens (T1.456, Q23), all read from the generated design tokens and nowhere
 * else, with no `android.*` type, so a JVM test pins them. dp and sp are converted by the screen code with the density
 * and the font scale.
 */
internal object DiagnosticLayout {
    /** Text and full-width buttons sit this far from both screen edges. */
    const val SIDE_DP: Int = Space.Phone.MARGIN_DP

    /** Between the sections of the About screen (the mirror, the build, the log). */
    const val SECTION_GAP_DP: Int = Space.SECTION_DP

    /** Between two rows of one list (the prototype's conversation history). */
    const val PROBE_GAP_DP: Int = Space.Phone.S_DP

    /** Between two controls of a settings screen. */
    const val BLOCK_GAP_DP: Int = Space.Phone.M_DP

    const val BODY_SP: Int = Type.Phone.BODY_SP
    const val BODY_LINE_SP: Int = Type.Phone.BODY_LINE_SP

    /** The read-out blocks: smaller than the body, in the muted colour. */
    const val STATUS_SP: Int = Type.Phone.CAPTION_SP
    const val STATUS_LINE_SP: Int = Type.Phone.CAPTION_LINE_SP
}
