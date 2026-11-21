// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.page.GlassesPicture
import kotlinx.coroutines.flow.StateFlow

/** The one glasses API of the text screen: connect to the bonded glasses, show text, clear, give the link up. */
public interface GlassesText {
    public val state: StateFlow<GlassesTextState>

    /**
     * What the text path shows now (T1.417): [GlassesPicture.textWall] after [showText], [GlassesPicture.empty] after
     * [clear]; null on a new connection until its first write, and after [release], [forget] and any state but
     * CONNECTED. RAM only and agent text: never log it.
     */
    public val picture: StateFlow<GlassesPicture?>

    /** Starts the connect; the result shows in [state]. A released adapter stays [GlassesTextState.RELEASED]. */
    public fun connect()

    /** Shows [text] unchanged; ignored unless [state] is [GlassesTextState.CONNECTED]. */
    public fun showText(text: String)

    /** Clears the text; ignored unless [state] is [GlassesTextState.CONNECTED]. */
    public fun clear()

    /** Shuts the page down and disconnects; later connects of this instance are refused. */
    public fun release()

    /**
     * Drops the pinned glasses pair ("Forget glasses"); the next connect pins the bonded pair it reaches. False when
     * the store did not take the change: the pin may still be in place, so the caller shows that the forget failed.
     */
    public fun forget(): Boolean

    /** T1.450: one plain hint for the user (e.g. close the Even app); null = none. */
    public val hint: StateFlow<app.hudcompanion.glasses.text.link.LinkHint?> get() = NO_HINT

    /**
     * T1.450: a voice turn or an answer is being sent ([on] = true) or is done: the link asks for HIGH connection
     * priority only meanwhile, BALANCED otherwise.
     */
    public fun linkBusy(on: Boolean) {}
}

private val NO_HINT: StateFlow<app.hudcompanion.glasses.text.link.LinkHint?> =
    kotlinx.coroutines.flow.MutableStateFlow(null)

public enum class GlassesTextState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RELEASED,
    ERROR,
}
