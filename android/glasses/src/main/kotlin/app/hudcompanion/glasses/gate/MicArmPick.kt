// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.gate

import app.hudcompanion.g2driver.DriverHooks

/**
 * Which arm's audio one mic collector hears (T1.461): the LEFT arm as soon as it sends, the RIGHT arm only after it
 * sent for [fallbackMs] with no left packet; then that arm stays the source for the whole collect, so the decoder never
 * gets the two arms mixed. A packet with no known arm ([DriverHooks.UNKNOWN_ARM], fakes and old hooks) is taken like a
 * left one. References (T1.461 survey): open-g2-hub `even_ai.dart:488-520` (left first, right after 20 right-only
 * packets = 1 s), even-g2-protocol `even_ai_assistant.py:195-200` (left is cleaner), Faceclaw counts non-left packets
 * as wrong-arm packets. Thread-safe: each arm may come on its own Bluetooth thread.
 */
internal class MicArmPick(
    private val fallbackMs: Long,
) {
    private var source: String? = null
    private var otherSince = NONE

    /** True when the packet of [arm] that arrived at [now] (ms) belongs to the chosen arm (choosing it if due). */
    @Synchronized
    fun takes(
        arm: String,
        now: Long,
    ): Boolean {
        val chosen = source ?: choose(arm, now)
        return chosen == arm
    }

    private fun choose(
        arm: String,
        now: Long,
    ): String? {
        if (arm == LEFT || arm == DriverHooks.UNKNOWN_ARM) source = arm
        if (source == null && otherSince == NONE) otherSince = now
        if (source == null && now - otherSince >= fallbackMs) source = arm
        return source
    }

    private companion object {
        private const val LEFT = "L"
        private const val NONE = -1L
    }
}
