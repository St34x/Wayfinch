// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.home

import app.hudcompanion.conversation.ConversationEvents
import app.hudcompanion.glasses.page.PageOutcome
import app.hudcompanion.glasses.port.GestureKind
import app.hudcompanion.glasses.port.GlassesEvent
import app.hudcompanion.glasses.port.GlassesPort
import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceValue
import app.hudcompanion.service.CaseWatch
import app.hudcompanion.service.LinkChange

/** What the conversation hooks reach: the screen of the current adapter (a test may put a recorder there). */
internal interface HomeTarget {
    fun answerShown()

    fun revoked()

    fun linkChanged(change: LinkChange)

    fun end()
}

/**
 * The glasses screen of one adapter (T1.441, T1.451; operator 2026-11-14): idle is ALWAYS the vendor firmware
 * dashboard (his Matrix clock, date, battery, auto-off). We never draw a Home page, an image or a clock: on `LinkUp`
 * nothing is sent (the adapter's screen latch starts released: no page create, no page heartbeat). Only an answer on
 * the text path takes the screen; it stays on the lens with no time limit (operator 2026-11-14: no timeout ends
 * an answer) until a double tap gives it back ([GlassesPort.releaseScreen]: `0xE0:9`, the page heartbeat held
 * again); a link drop takes the page with it. Main thread only. Battery events feed the link notification. Log lines
 * carry ids and numbers only.
 */
internal class IdleScreen(
    private val port: GlassesPort,
    private val log: (String) -> Unit,
    private val case: CaseWatch = CaseWatch(),
    battery: (Int?, Int?) -> Unit = DeviceBatteries.NOTIFICATION,
) : HomeTarget {
    private val batteries = DeviceBatteries(NO_GLANCES, battery)
    private var live = true
    private var answerUp = false

    fun onEvent(event: GlassesEvent) {
        if (!live) return
        // LinkUp: nothing to send, the firmware dashboard is the screen; a link drop takes the answer's page with it
        if (event == GlassesEvent.LinkDown) answerUp = false
        if (event is GlassesEvent.Battery) batteries.onBattery(event)
        case.onEvent(event) // the in-case facts: the notification's In case words and the glasses state
        val doubleTap = event is GlassesEvent.Gesture && event.kind == GestureKind.DOUBLE_TAP
        if (answerUp && doubleTap) answerEnded()
    }

    /** An answer went up on the text path (it takes the screen); it stays until a double tap, never by time. */
    override fun answerShown() {
        if (!live) return
        answerUp = true
    }

    override fun revoked() = end() // nothing of ours to blank: the text path clears its own answer

    override fun linkChanged(change: LinkChange) = Unit

    override fun end() {
        live = false
    }

    private fun answerEnded() {
        answerUp = false
        when (port.releaseScreen()) {
            is PageOutcome.Refused -> log("idle: release refused")
            else -> log("idle: release reason=answer")
        }
    }

    companion object {
        private val NO_GLANCES =
            object : GlancePort {
                override fun publish(
                    kind: String,
                    value: GlanceValue?,
                ) = Unit
            }

        @Volatile
        private var current: HomeTarget? = null

        /** The screen of a new adapter (or a test's recorder) takes the place of the one before, which ends. */
        fun replace(next: HomeTarget?) {
            current?.end()
            current = next
        }

        /**
         * The conversation's [inner] events with the screen first (the `ProtoController` hook): an answer arms the
         * hand-back before the text path shows it, Revoked ends the screen before the inner clear.
         */
        fun events(inner: ConversationEvents): ConversationEvents =
            object : ConversationEvents {
                override fun answered(text: String) {
                    current?.answerShown()
                    inner.answered(text)
                }

                override fun revoked() {
                    current?.revoked()
                    inner.revoked()
                }

                override fun linkChanged(change: LinkChange) {
                    current?.linkChanged(change)
                    inner.linkChanged(change)
                }
            }
    }
}
