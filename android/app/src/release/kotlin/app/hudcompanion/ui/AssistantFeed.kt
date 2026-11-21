// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.ui.pages.AssistantFacts
import app.hudcompanion.ui.pages.AssistantHost

/**
 * Release: no link session yet (`LinkSessions` has none), so the Assistant tab is the empty, offline chat: nothing is
 * read, nothing can leave, nothing changes. The debug twin reads the chat log and sends through the link.
 */
internal object AssistantFeed {
    @Suppress("UnusedParameter") // reason: the debug twin's signature; release reads no link and no store
    fun read(screen: Activity): AssistantFacts = AssistantFacts()

    @Suppress("UnusedParameter") // reason: the debug twin's signature; release has no link to send through
    fun host(screen: Activity): AssistantHost =
        object : AssistantHost {
            override fun send(
                text: String,
                to: ChatFilter,
            ): Boolean = false

            override fun showing(filter: ChatFilter?) = Unit

            override fun switched(
                lane: String,
                on: Boolean,
            ) = Unit

            override fun pickerClosed() = Unit
        }

    @Suppress("UnusedParameter") // reason: the debug twin's signature; release has nothing that changes
    fun watch(
        screen: Activity,
        changed: (AssistantFacts) -> Unit,
    ): () -> Unit = {}
}
