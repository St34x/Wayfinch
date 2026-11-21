// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.page

/** A rectangle on the 576 x 288 glasses canvas, in pixels; [x], [y] is the top-left corner. */
public data class PageRect(
    public val x: Int,
    public val y: Int,
    public val width: Int,
    public val height: Int,
)

/**
 * A text container of the page. Where the firmware draws [borderWidth] (inside or around the box) is not verified, so
 * the image overlap check widens the box by it on every side.
 */
public data class TextBox(
    public val id: String,
    public val rect: PageRect,
    public val borderWidth: Int = 0,
    public val borderRadius: Int = 0,
)

/** An image container of the page (one driver container, so at most 200 x 100). */
public data class ImageBox(
    public val id: String,
    public val rect: PageRect,
)

/** What [G2Page] declares: every container of the page at once. Ids are unique over both lists. */
public data class PageLayout(
    public val texts: List<TextBox>,
    public val images: List<ImageBox> = emptyList(),
)

/** Why [G2Page] sent nothing. */
public enum class Refusal {
    EMPTY,
    TOO_MANY_TEXT_BOXES,
    TOO_MANY_IMAGE_BOXES,
    BAD_ID,
    DUPLICATE_ID,
    OUTSIDE_CANVAS,
    TOO_LOW,
    IMAGE_TOO_LARGE,
    BAD_BORDER,
    SAME_TEXT_RECT,
    IMAGE_OVER_IMAGE,
    IMAGE_OVER_TEXT,

    /** A relayout that would make the driver evict a box the page keeps; drop boxes first, then add. */
    POOL_FULL,
    ALREADY_DECLARED,
    NOT_DECLARED,
    MIC_ON,

    /** A content call for an id that is not a box of the matching type in the current declaration. */
    UNKNOWN_ID,

    /** [G2Page.setImage] with a picture whose size is not the declared box size. */
    WRONG_SIZE,

    /** [G2Page.setImage] with a lit-pixel array that does not match the picture's own size. */
    BAD_IMAGE,
    TEXT_TOO_LONG,

    /** The glasses port has no live link (never connected, dropped, released): nothing was sent. */
    LINK_DOWN,
}

/** The result of [G2Page.declare], [G2Page.relayout], [G2Page.setText] and [G2Page.setImage]. */
public sealed interface PageOutcome {
    /** One scene frame went to the driver. */
    public data object Sent : PageOutcome

    /** The layout, text or picture is already on the page: nothing to rebuild or rewrite, nothing sent. */
    public data object Unchanged : PageOutcome

    /** Nothing was sent. */
    public data class Refused(
        public val reason: Refusal,
    ) : PageOutcome
}
