// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/**
 * The `/enroll` body as `application/json` (no charset parameter: the T1.23c body is ASCII). One-shot (SAT-PL-45):
 * OkHttp never writes it twice, so even a retry the client does not allow could not resend the single-use code.
 */
internal class OneShotJsonBody(
    private val json: String,
) : RequestBody() {
    override fun contentType(): MediaType = JSON

    override fun contentLength(): Long = json.toByteArray(Charsets.UTF_8).size.toLong()

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8(json)
    }

    /** Leaves the body (and its one-time code) out of every log line. */
    override fun toString(): String = "OneShotJsonBody"

    private companion object {
        val JSON: MediaType = "application/json".toMediaType()
    }
}
