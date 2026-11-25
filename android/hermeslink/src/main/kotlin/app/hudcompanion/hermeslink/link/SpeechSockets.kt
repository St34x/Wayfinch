// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.link

import app.hudcompanion.hermeslink.link.tls.speechClient
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** What one speech-provider socket reports, on OkHttp's thread: a text frame, or its end (close code or failure). */
public interface SpeechSocketListener {
    public fun frame(text: String)

    /** [code] is the close code, or the HTTP status of a refused upgrade, or 1006 for a transport failure. */
    public fun closed(code: Int)
}

/** One open speech socket: the start text, PCM as binary frames, the empty frame that ends the audio, cancel. */
public class SpeechSocket internal constructor(
    private val socket: WebSocket,
) {
    public fun text(frame: String): Boolean = socket.send(frame)

    public fun audio(pcm: ByteArray): Boolean = socket.send(pcm.toByteString())

    /** Soniox: an empty binary frame ends the audio; the provider sends the last finals and closes. */
    public fun finish(): Boolean = socket.send(ByteString.EMPTY)

    public fun cancel(): Unit = socket.cancel()
}

/**
 * The phone's WebSocket to the speech provider (T1.452), opened with the temporary key of a `voice.token` grant. The
 * key goes in the `Authorization` upgrade header and, because the Soniox real-time API reads the key of a stream from
 * its start message, also as `api_key` in that message ([withKey]); neither the header nor the message is ever logged.
 * The endpoint comes from the grant, so the server picks the provider region without a new APK; it is opened only
 * when it is exactly `wss://<host>/transcribe-websocket` (port 443, implicit or written) for a host of [speechHosts]
 * (T1.455, B-51). Any other endpoint makes no request, leaves one trace line `speech: endpoint rejected host=<host>`
 * and returns null (the turn shows PROMPT 7). The public constructor takes only the trace sink: the client, the host
 * set and the port that bound where audio may go are fixed in this module (the internal constructor is the test hook),
 * so no caller outside it can widen them or hand in a client that follows redirects.
 */
public class SpeechSockets internal constructor(
    private val client: OkHttpClient,
    private val speechHosts: Set<String> = SPEECH_HOSTS,
    private val speechPort: Int = SPEECH_PORT,
    private val trace: (String) -> Unit = {},
) {
    public constructor(trace: (String) -> Unit = {}) : this(speechClient(), trace = trace)

    /**
     * OkHttp's own WebSocket ping interval in ms for each socket opened from now on, read at each [open]: a ping with
     * no pong fails the socket (a close with 1006, [SpeechSocketListener.closed]), so a silent drop of the network
     * ends it. 0 = off.
     */
    public var pingMs: () -> Long = { 0 }

    public fun open(
        endpoint: String,
        key: String,
        start: String,
        listener: SpeechSocketListener,
    ): SpeechSocket? {
        val request = if (allowed(endpoint)) request(endpoint, key) else rejected(endpoint)
        val http = speechClient(pingMs(), client)
        val socket = request?.let { http.newWebSocket(it, Relay(listener)) }
        return socket?.let { if (it.send(withKey(start, key))) SpeechSocket(it) else null.also { _ -> it.cancel() } }
    }

    private fun request(
        endpoint: String,
        key: String,
    ): Request? =
        runCatching {
            Request
                .Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $key")
                .build()
        }.getOrNull()

    /**
     * The whole endpoint string equals `wss://<host>[:<port>]/transcribe-websocket` for a host of [speechHosts]: no
     * suffix, pattern or case folding, no user info, query or fragment, no other scheme, port or path. A whole-string
     * match leaves no room for two URL parsers to read one string two ways.
     */
    private fun allowed(endpoint: String): Boolean =
        speechHosts.any { host ->
            endpoint == "wss://$host:$speechPort$SPEECH_PATH" ||
                (speechPort == SPEECH_PORT && endpoint == "wss://$host$SPEECH_PATH")
        }

    /**
     * One trace line with the host only (never the key). The host is read by OkHttp's own parser, the one that builds
     * every request here, so the line names the host a request would dial; it gives a canonical host of name
     * characters (lower case, IDN as punycode) or none.
     */
    private fun rejected(endpoint: String): Request? {
        val parsed =
            runCatching {
                Request
                    .Builder()
                    .url(endpoint)
                    .build()
            }.getOrNull()
        trace("speech: endpoint rejected host=${parsed?.url?.host ?: "none"}")
        return null
    }

    private class Relay(
        private val listener: SpeechSocketListener,
    ) : WebSocketListener() {
        override fun onMessage(
            webSocket: WebSocket,
            text: String,
        ) = listener.frame(text)

        override fun onClosing(
            webSocket: WebSocket,
            code: Int,
            reason: String,
        ) {
            webSocket.close(code, null)
            listener.closed(code)
        }

        override fun onFailure(
            webSocket: WebSocket,
            t: Throwable,
            response: Response?,
        ) = listener.closed(response?.code ?: TRANSPORT_FAILURE)
    }

    public companion object {
        private const val TRANSPORT_FAILURE = 1006

        /**
         * The speech provider hosts the app declares (T1.455, B-51): the Soniox real-time stream hosts of its four
         * regions (United States, European Union, Japan, India). A closed set of exact names: the server's grant
         * names one of them, so a switch between these regions needs no new APK; a fifth region needs a new APK,
         * because this set is the security boundary for where the audio may go.
         */
        public val SPEECH_HOSTS: Set<String> =
            setOf(
                "stt-rt.soniox.com",
                "stt-rt.eu.soniox.com",
                "stt-rt.jp.soniox.com",
                "stt-rt.in.soniox.com",
            )

        /** The one port and path of the Soniox real-time endpoint (the `wss` default port, written or implicit). */
        private const val SPEECH_PORT = 443
        private const val SPEECH_PATH = "/transcribe-websocket"

        /** [start] (a JSON object) with `"api_key"` as its first member; the key is JSON-escaped. */
        public fun withKey(
            start: String,
            key: String,
        ): String {
            require(start.startsWith("{")) { "the start message is a JSON object" }
            val escaped = key.replace("\\", "\\\\").replace("\"", "\\\"")
            val rest = start.substring(1)
            return "{\"api_key\":\"$escaped\"" + (if (rest.trimStart().startsWith("}")) "" else ",") + rest
        }
    }
}
