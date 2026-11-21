// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.shell.kit

import android.content.Context
import android.view.View
import android.widget.TextView

/**
 * The icon of one plugin tile: a glyph of the kit's pixel icon set. Each plugin names its own; there is no default
 * (operator 2026-11-15: every plugin has its own icon in the style of the app's set, never a shared plug glyph).
 */
public class PluginIcon internal constructor(
    internal val glyph: KitGlyph,
)

/**
 * The plugin icons of Home, each a glyph of the kit's pixel set: the To-do list's two ticks with a line each (the
 * operator picked variant B of the three on 2026-11-15; no reference showed one).
 */
public object PluginIcons {
    public val TODO: PluginIcon = PluginIcon(KitGlyph.TODO)
}

/**
 * The data of ONE plugin tile of Home, the single template of every plugin (operator 2026-11-15): the [title] (the
 * plugin's name) and its own [icon] (null: the icon slot stays empty). Nothing else: no kind label, no state line. A
 * later plugin adds an entry of data, never a layout.
 */
public class PluginTileSpec(
    public val title: CharSequence,
    public val icon: PluginIcon?,
)

/** What a [PluginTileSpec] puts on the tile: the [title], the [icon] (if any) and the end [chevron]. */
public class PluginTileContent internal constructor(
    public val title: CharSequence,
    public val icon: PluginIcon?,
    public val chevron: Boolean,
)

/** The content of [spec]: its title and its icon, and always the chevron at the end. */
public fun pluginTileContent(spec: PluginTileSpec): PluginTileContent =
    PluginTileContent(spec.title, spec.icon, chevron = true)

/**
 * A plugin tile of Home (operator 2026-11-15): a [HomeTile] filled from a [PluginTileSpec] and nothing else, so it has
 * the glasses tile's card and block geometry by construction (operator 2026-11-15, "all plugin tiles are one template
 * and look like the glasses tile"): the plugin's glyph where the glasses glyph stands, the title (`label`,
 * `on_surface`) where the glasses state line stands, and at the end of the glyph's row the chevron of the row banner,
 * centred on the glyph. The whole tile is one button named by its title; a long title wraps and grows the tile. A new
 * plugin is one more [PluginTileSpec]; there is no layout code per plugin.
 */
public class PluginTile(
    context: Context,
    style: KitStyle,
    spec: PluginTileSpec,
) : HomeTile(context, style, spec.icon?.let { GlyphView(context, style, it.glyph) }, true) {
    public val content: PluginTileContent = pluginTileContent(spec)

    /** The title line (the tile's one text line). */
    public val titleView: TextView
        get() = lineView

    /** The chevron at the end of the icon's row. */
    public val chevronView: View
        get() = checkNotNull(trailingView)

    init {
        lineView.text = content.title
        contentDescription = content.title
    }
}
