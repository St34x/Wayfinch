// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui.pages

import app.hudcompanion.conversation.DictationRecorder
import app.hudcompanion.weather.AskPort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * The dictation fakes the device tests of the Assistant composer share (moved as they were from
 * AssistantComposerMicInstrumentedTest, COMPOSER-EXPAND): a microphone that gives 10 ms of silence until it is
 * cancelled, and a permission port that answers [granted] and asks nothing.
 */
internal class FakeRecorder : DictationRecorder {
    override fun packets(): Flow<ByteArray> =
        flow {
            while (true) {
                delay(FRAME_MS)
                emit(ByteArray(FRAME_BYTES))
            }
        }

    override fun release() = Unit
}

/** The microphone permission as the test wants it: [granted], and whether it was [asked] before. */
internal class FakeAsk(
    private val granted: Boolean,
    override var asked: Boolean,
) : AskPort {
    override val packageName: String = "app.example"

    override fun granted() = granted

    override fun rationale() = false

    override fun request(code: Int) = Unit

    override fun start(
        action: String,
        data: String,
    ) = Unit
}

private const val FRAME_MS = 10L
private const val FRAME_BYTES = 320
