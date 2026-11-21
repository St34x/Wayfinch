// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import app.hudcompanion.hermeslink.identity.Sealer
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import java.io.File
import java.security.GeneralSecurityException
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM under a software key, the same sealed shape as the Keystore sealer (12-byte IV, then ciphertext and
 * tag): what the chat store sees on the JVM. [failOpen] / [failSeal] make the next calls throw like a Keystore fault.
 */
internal class ChatSoftSealer : Sealer {
    private var key: SecretKey? = null
    val opens = AtomicInteger()
    val keysMade = AtomicInteger()

    @Volatile
    var destroyed = false
        private set

    @Volatile
    var failOpen = 0

    @Volatile
    var failSeal = 0

    /** Called inside [destroy] before the key goes: a test records what is on disk at that moment. */
    @Volatile
    var atDestroy: () -> Unit = {}

    @Synchronized
    override fun seal(plain: ByteArray): ByteArray {
        if (failSeal > 0) throw GeneralSecurityException("seal").also { failSeal-- }
        val k = key ?: KeyGenerator.getInstance("AES").apply { init(KEY_BITS) }.generateKey()
        if (key == null) keysMade.incrementAndGet()
        key = k
        destroyed = false
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
        return cipher.iv + cipher.doFinal(plain)
    }

    @Synchronized
    override fun open(sealed: ByteArray): ByteArray {
        opens.incrementAndGet()
        if (failOpen > 0) throw GeneralSecurityException("open").also { failOpen-- }
        val k = key ?: throw GeneralSecurityException("no key")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    @Synchronized
    override fun destroy() {
        atDestroy()
        key = null
        destroyed = true
    }

    val hasKey: Boolean @Synchronized get() = key != null

    private companion object {
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        const val IV_BYTES = 12
    }
}

/** A sealer that stores the plain bytes: the planted negative of the encryption checks. */
internal class PlainSealer : Sealer {
    override fun seal(plain: ByteArray): ByteArray = plain

    override fun open(sealed: ByteArray): ByteArray = sealed

    override fun destroy() = Unit
}

/** The chat over a store in [dir] with [sealer], a fixed clock and the store writes run at once (in order). */
internal class ChatRig(
    val dir: File,
    val sealer: Sealer = ChatSoftSealer(),
) {
    var now = NOW
    private val direct = Executor { it.run() }
    val store = ChatStore(File(dir, "files"), sealer)
    val log = ChatLog(store, { now }, direct).also { it.load() }

    val view: ChatView get() = log.view.value

    /** The [view]'s messages and agents (short chains for the lint). */
    val messages: List<ChatMessage> get() = view.messages
    val agents: List<ChatAgent> get() = view.agents

    /** The same files read by a new process: a new store and log over [dir] with the same key. */
    fun restarted(): ChatRig = ChatRig(dir, sealer)

    /** Every file of the store, recursively. */
    fun files(): List<File> = File(dir, "files").walkTopDown().filter { it.isFile }.toList()
}

internal const val NOW = 1_800_000_000_000L
internal const val TS = "2027-01-15T08:00:00Z"
private val ids = AtomicInteger()

/** A fresh envelope id in the ULID shape of the protocol. */
internal fun ulid(): String = "01J" + ids.incrementAndGet().toString().padStart(23, '0')

/** One `msg.out` part on [lane] as the link hands it on. */
@Suppress("LongParameterList") // reason: test builder; every field of a part has a default but lane and text
internal fun part(
    lane: String,
    text: String,
    corr: String? = null,
    final: Boolean = true,
    agent: String? = null,
    id: String = ulid(),
): LinkReply {
    val kind = if (final) MsgOutKind.ANSWER else MsgOutKind.DELTA
    return LinkReply(corr, MsgOutBody(kind, text, "glasses:$lane", final, agent = agent), id, TS)
}

/** A canary built at run time, so no source file holds it. */
internal fun canary(tag: String): String = listOf("canary", tag, "9c41e7").joinToString("-")
