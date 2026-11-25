// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import app.hudcompanion.conversation.ChatLog
import app.hudcompanion.conversation.ConversationLink
import app.hudcompanion.conversation.FileUpload
import app.hudcompanion.conversation.HermesVoiceServer
import app.hudcompanion.conversation.VoiceServer
import app.hudcompanion.hermeslink.link.HermesLink
import app.hudcompanion.hermeslink.link.LaneRefusal
import app.hudcompanion.hermeslink.link.LinkAgents
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.hermeslink.link.LinkStatus
import app.hudcompanion.hermeslink.link.VOICE_GRANT_TIMEOUT
import app.hudcompanion.hermeslink.link.files.FileUploader
import app.hudcompanion.hermeslink.link.session.LinkSend
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.service.VoiceLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.time.Duration

/**
 * What the Prototype screen uses of the link: exactly the facade's members `start`, `stop` (T1.343), `send`, `state`,
 * `messages` and `refusals` (T1.24h), nothing of the planner, the session, the sequence floor or the device keys. The
 * last four are the main source set's [ConversationLink] (T1.384a). A port so that the tests drive the screen without
 * a TLS server; [HermesProtoLink] is the one implementation over [HermesLink].
 */
internal interface ProtoLink : ConversationLink {
    /** Reads the stores and may run the revocation: call it off the main thread. */
    fun start()

    /** T1.343 `Stop`: closes the session; a later [start] reads again. */
    fun stop()

    /** T1.374: `HermesLink.retryNow()` (T1.375): one attempt now; reads the stores, off the main thread. */
    fun retryNow(): Boolean = false

    /** T1.376b: `HermesLink.tryAgain()`, the one attempt of a tap in `REENROL`; reads the stores, off main. */
    fun tryAgain(): Boolean = false

    /** T1.452: the server side of a spoken turn (keys, spoken `msg.in`); null = this link has none. */
    fun voiceServer(): VoiceServer? = null

    /** The facade itself, for the phone dictation's own `ptt` voice server and keys; null = this link has none. */
    fun hermes(): HermesLink? = null
}

internal class HermesProtoLink(
    private val link: HermesLink,
    keyWait: () -> Duration = { VOICE_GRANT_TIMEOUT },
    override val chat: ChatLog? = null,
    private val files: () -> FileUploader? = { null },
) : ProtoLink {
    override val state: StateFlow<LinkStatus> get() = link.state
    override val messages: Flow<MsgOutBody> get() = link.messages
    override val replies: Flow<LinkReply> get() = link.replies
    override val refusals: Flow<LaneRefusal> get() = link.refusals
    override val agents: StateFlow<LinkAgents> get() = link.agents

    override fun start() = link.start()

    override fun stop() = link.stop()

    override fun retryNow(): Boolean = link.retryNow()

    override fun tryAgain(): Boolean = link.tryAgain()

    override fun send(text: String): String? = link.send(text)

    override fun sendTo(
        text: String,
        lane: String?,
    ): LinkSend = link.send(text, lane)

    override fun sendTo(
        text: String,
        lane: String?,
        fileIds: List<String>,
    ): LinkSend = link.send(text, lane, fileIds)

    /** The link's own `/files/` uploader (`LinkEntry.uploader`, its mTLS plan now); reads the stores: off main. */
    override fun uploader(): FileUpload? = files()?.let { uploader -> FileUpload(uploader::uploadAll) }

    /** T1.460: the voice key wait is the setting `voice.key_wait_ms` (default 10 s), read at each key request. */
    private val voice = HermesVoiceServer(link, VoiceLog::line, keyWait)

    override fun voiceServer(): VoiceServer = voice

    override fun hermes(): HermesLink = link
}
