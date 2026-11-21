// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text

import app.hudcompanion.glasses.page.GlassesPicture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The picture of the text path (T1.417). [show] stores only while [connected] says so, and [drop] runs after every
 * state change away from CONNECTED (and at a new auth); both take one lock, so a [show] that raced a link loss cannot
 * outlive the [drop] that follows the loss.
 */
internal class PictureSlot(
    private val connected: () -> Boolean,
) {
    private val lock = Any()
    private val mutable = MutableStateFlow<GlassesPicture?>(null)
    val flow: StateFlow<GlassesPicture?> = mutable.asStateFlow()

    fun show(next: GlassesPicture) {
        synchronized(lock) { if (connected()) mutable.value = next }
    }

    fun drop() {
        synchronized(lock) { mutable.value = null }
    }
}
