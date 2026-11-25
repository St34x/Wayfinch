// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

import android.app.Activity
import app.hudcompanion.conversation.ChatDownloads
import app.hudcompanion.conversation.ChatEntry
import app.hudcompanion.conversation.ChatFilter
import app.hudcompanion.conversation.ChatLog
import app.hudcompanion.conversation.ChatView
import app.hudcompanion.conversation.FileDownload
import app.hudcompanion.debug.proto.ProtoProcess
import app.hudcompanion.hermeslink.link.LinkEntry
import app.hudcompanion.hermeslink.link.files.DownloadFailure
import app.hudcompanion.hermeslink.link.files.DownloadResult
import app.hudcompanion.hermeslink.link.files.UploadSource
import app.hudcompanion.service.VoiceLog
import app.hudcompanion.ui.pages.AssistantFacts
import app.hudcompanion.ui.pages.AssistantHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Debug and prototype builds: the Assistant tab reads the process's chat log ([ChatEntry], the encrypted per-agent
 * store the conversation records into) and the ONE Prototype controller's link state, and sends through that
 * controller's conversation (the one collector of the link's `messages` and `refusals`; a second controller would
 * steal frames). It starts nothing and logs nothing. The release twin has no link session: its tab is the empty,
 * offline chat.
 */
internal object AssistantFeed {
    /** What the tab draws now; reads no store (the chat log only if this process already opened it). */
    fun read(screen: Activity): AssistantFacts {
        val log = ChatEntry.peek()?.log
        return facts(log?.view?.value ?: ChatView(), screen)
    }

    /** The tab's owner side: a typed text goes to the controller's send with the view's lane; the view on screen. */
    fun host(screen: Activity): AssistantHost =
        object : AssistantHost {
            override fun send(
                text: String,
                to: ChatFilter,
            ): Boolean = ProtoProcess.controller(screen).send(text, to)

            override fun sendFiles(
                text: String,
                files: List<UploadSource>,
                to: ChatFilter,
            ): Boolean = ProtoProcess.controller(screen).sendFiles(text, files, to)

            override fun retryFiles(id: String): Boolean = ProtoProcess.controller(screen).retryFiles(id)

            override fun keptFile(fileId: String): File? = ChatEntry.peek()?.received?.fileOf(fileId)

            override fun fetchFile(
                fileId: String,
                progress: (Long) -> Unit,
            ): DownloadResult {
                val app = screen.applicationContext
                val entry = runCatching { ChatEntry.get(app) }.getOrNull()
                val received = entry?.received
                if (entry == null || received == null) return DownloadResult.Failed(DownloadFailure.NO_CONNECTION)
                val link = { LinkEntry.get(app).downloader(received)?.let { FileDownload(it::download) } }
                return ChatDownloads(entry.log, received, link).fetch(fileId, progress)
            }

            override fun showing(filter: ChatFilter?) {
                ChatEntry.peek()?.log?.showing(filter)
            }

            override fun switched(
                lane: String,
                on: Boolean,
            ) {
                ChatEntry.peek()?.log?.switched(lane, on)
            }

            override fun pickerClosed() {
                ChatEntry.peek()?.log?.pickerClosed()
            }

            override fun trace(line: String) = VoiceLog.line(line) // the app log helper (masked, glasses-log.jsonl)
        }

    /**
     * Calls [changed] on the main thread with what the tab draws whenever it changed, until the answer is called. The
     * chat log is opened off the main thread (the store reads the disk); if it cannot be opened the tab still follows
     * the link and lists nothing.
     */
    fun watch(
        screen: Activity,
        changed: (AssistantFacts) -> Unit,
    ): () -> Unit {
        val controller = ProtoProcess.controller(screen)
        val app = screen.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            val log: ChatLog? = withContext(Dispatchers.IO) { runCatching { ChatEntry.get(app).log }.getOrNull() }
            val chat = log?.view ?: flowOf(ChatView())
            combine(chat, controller.ui) { view, ui -> AssistantFacts(view, ui.conversation(), ui.available) }
                .distinctUntilChanged()
                .collect { changed(it) }
        }
        return { scope.cancel() }
    }

    private fun facts(
        view: ChatView,
        screen: Activity,
    ): AssistantFacts {
        val ui = ProtoProcess.controller(screen).ui.value
        return AssistantFacts(view, ui.conversation(), ui.available)
    }
}
