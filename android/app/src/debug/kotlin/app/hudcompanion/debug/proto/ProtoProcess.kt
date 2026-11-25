// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug.proto

import android.content.Context
import app.hudcompanion.audio.stt.FillerFilter
import app.hudcompanion.audio.vad.SileroOnnx
import app.hudcompanion.conversation.ChatEntry
import app.hudcompanion.conversation.ChatLog
import app.hudcompanion.conversation.SpeechGate
import app.hudcompanion.conversation.VoiceFillers
import app.hudcompanion.conversation.nativeAiTiming
import app.hudcompanion.conversation.speechGateOf
import app.hudcompanion.core.settings.SettingKeys
import app.hudcompanion.core.settings.SettingsLog
import app.hudcompanion.core.settings.SettingsStore
import app.hudcompanion.glasses.port.NativeAiLink
import app.hudcompanion.glasses.text.G2GlassesText
import app.hudcompanion.hermeslink.link.LinkEntry
import app.hudcompanion.home.idleHook
import app.hudcompanion.service.GlassesController
import app.hudcompanion.service.GlassesOwner
import app.hudcompanion.service.VoiceLog
import app.hudcompanion.settings.PrefsSettingsStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Duration

/**
 * The one [ProtoController] of the process. Its link comes only from the app's link owner (T1.339): the controller
 * asks `LinkEntry.get(app).link()` on its worker (never here, on the main thread, under this lock) when the screen is
 * first opened, and wraps the answer in the one [HermesProtoLink]. Nothing can set another source: there is no
 * setter, so a foreign link cannot reach the screen (SEC R1, R3). While the owner has no link (not enrolled, revoked, a
 * debuggable build) the screen says the link is not available and asks again when it is opened again.
 */
internal object ProtoProcess {
    private var controller: ProtoController? = null

    val nearby: Array<String> = GlassesOwner.NEARBY

    @Synchronized
    fun controller(context: Context): ProtoController =
        controller ?: build(context.applicationContext).also { controller = it }

    /** The controller if the process has built one, else null (the About screen only reads; it never builds one). */
    @Synchronized
    fun peek(): ProtoController? = controller

    /**
     * T1.456: the native AI window of the newest glasses adapter, read by the About screen for the audio totals
     * ([NativeAiLink.micAccepted] / [NativeAiLink.micDropped]); set when an adapter is made, never written by a screen.
     */
    @Volatile
    var nativeAi: NativeAiLink? = null
        private set

    /**
     * Tests install their own controller (null: the next [controller] call builds the real one). Its glasses become
     * the process's one [GlassesController] too (T1.386a), so Settings > Glasses drives the same one.
     */
    @Synchronized
    fun install(replacement: ProtoController?) {
        controller = replacement
        GlassesOwner.install(replacement?.glasses)
    }

    private fun build(app: Context): ProtoController {
        val dispatchers = ProtoDispatchers(Dispatchers.Main, Dispatchers.IO)
        val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
        var made: ProtoController? = null // the adapter is made on first connect, after the controller below
        GlassesOwner.adapterMade = idleHook().withVoice { made } // T1.451 idle screen (no Home page), T1.452 Hey Even
        val glasses = GlassesOwner.controller(app) // T1.386a: the controller lives in the main source set
        val settings = SettingsStore(PrefsSettingsStorage(app), SettingsLog {}) // T1.460 key wait, T1.461 voice window
        val wait = { Duration.ofMillis(settings.get(SettingKeys.VOICE_KEY_WAIT_MS).toLong()) } // T1.460
        return ProtoController({ chatLink(app, wait) }, glasses, dispatchers)
            .also { c -> c.voiceTimings = { nativeAiTiming(settings) } }
            .also { c -> c.replyPage = { settings.get(SettingKeys.GLASSES_REPLY_PAGE) } } // LATE-REPLY-NOTIF-ONLY
            .also { c -> scope.launch(dispatchers.worker) { LinkEntry.get(app).onSwapped(c::restart) } }
            .also { c -> c.voice.fillers = fillersOf(app) } // T1.459: filler words out of what he says
            .also { c -> c.voice.chat = voiceChat() } // Q106-VOICE: his spoken questions into the chat
            .also { c -> c.voice.gate = gateOf(app, settings) } // VOICE-VAD-SILERO: Silero noise gate
            .also { made = it }
    }

    /**
     * The chat log of a spoken question (Q106-VOICE). The voice turn runs on the main thread, where `ChatEntry.get`
     * refuses to run (APK 6025: every voice question ended in the AI server error screen), so this only peeks: the
     * entry exists once the link is up (the link's start builds it on a worker, and the voice server exists only
     * after that); before that the question is simply not listed.
     */
    internal fun voiceChat(): () -> ChatLog? = { ChatEntry.peek()?.log }

    /** The Silero session loads once per process, on the first window that asks (the model is checked by sha256). */
    private fun gateOf(
        app: Context,
        settings: SettingsStore,
    ): () -> SpeechGate {
        val silero =
            lazy {
                runCatching { SileroOnnx.open(app.assets.open(SileroOnnx.MODEL_ASSET).use { it.readBytes() }) }
            }
        return { speechGateOf(settings, silero, VoiceLog::line) }
    }

    private fun fillersOf(app: Context): () -> FillerFilter? {
        val fillers = VoiceFillers(SettingsStore(PrefsSettingsStorage(app), SettingsLog {}), VoiceLog::line)
        return fillers::current
    }

    /**
     * The owner's link with the process's chat log and the voice key wait (T1.460). The chat entry is built first, so
     * its revocation hook is in step 5 before the link's first start and a revoked flag still set wipes the chat
     * before any read.
     */
    private fun chatLink(
        app: Context,
        wait: () -> Duration,
    ): ProtoLink? =
        ChatEntry.first(app) { LinkEntry.get(app).link() }?.let {
            HermesProtoLink(it, wait, ChatEntry.get(app).log) { LinkEntry.get(app).uploader() }
        }

    /** The idle hook first, then the new adapter's native AI window goes to the controller's voice chain. */
    private fun ((G2GlassesText) -> Unit).withVoice(controller: () -> ProtoController?): (G2GlassesText) -> Unit =
        { adapter ->
            this(adapter)
            nativeAi = adapter.nativeAi
            controller()?.voice?.attach(adapter.nativeAi)
        }
}
