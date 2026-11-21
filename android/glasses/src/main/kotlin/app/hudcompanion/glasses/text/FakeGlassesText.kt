// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.page.GlassesPicture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [GlassesText] that records every call with a timestamp; the state is the test's to set. [picture] follows the real
 * adapter: written by [showText] and [clear] while CONNECTED, null in every other state and after [release], [forget].
 */
public class FakeGlassesText(
    private val clock: () -> Long = System::currentTimeMillis,
) : GlassesText {
    /** One recorded call: [text] is set for [Kind.SHOW_TEXT] only. */
    public data class Call(
        val atMillis: Long,
        val kind: Kind,
        val text: String? = null,
    )

    public enum class Kind { CONNECT, SHOW_TEXT, CLEAR, RELEASE, FORGET }

    private val recorded = CopyOnWriteArrayList<Call>()
    private val mutableState = MutableStateFlow(GlassesTextState.DISCONNECTED)
    override val state: StateFlow<GlassesTextState> = mutableState.asStateFlow()
    private val mutablePicture = MutableStateFlow<GlassesPicture?>(null)
    override val picture: StateFlow<GlassesPicture?> = mutablePicture.asStateFlow()

    /** Every call so far, oldest first. */
    public val calls: List<Call> get() = recorded.toList()

    public fun setState(next: GlassesTextState) {
        mutableState.value = next
        if (next != GlassesTextState.CONNECTED) mutablePicture.value = null
    }

    override fun connect() {
        recorded += Call(clock(), Kind.CONNECT)
    }

    override fun showText(text: String) {
        recorded += Call(clock(), Kind.SHOW_TEXT, text)
        show(GlassesPicture.textWall(text))
    }

    override fun clear() {
        recorded += Call(clock(), Kind.CLEAR)
        show(GlassesPicture.empty())
    }

    override fun release() {
        recorded += Call(clock(), Kind.RELEASE)
        setState(GlassesTextState.RELEASED)
    }

    override fun forget(): Boolean {
        recorded += Call(clock(), Kind.FORGET)
        mutablePicture.value = null
        return true
    }

    private fun show(next: GlassesPicture) {
        if (state.value == GlassesTextState.CONNECTED) mutablePicture.value = next
    }
}
