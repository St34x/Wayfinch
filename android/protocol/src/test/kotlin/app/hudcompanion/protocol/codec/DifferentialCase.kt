// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.protocol.codec

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One frame of `codec-differential/corpus.json` with the verdict of the Python reference codec (`generate_corpus.py`):
 * [device] for a frame the device sends (`glasses.envelope.decode`), [server] for a frame the server sends. A verdict
 * is `ok` or a refusal code.
 */
internal class DifferentialCase(
    val name: String,
    val text: String,
    val device: String,
    val server: String,
)

private fun JsonObject.text(): String {
    this["t"]?.let { return it.jsonPrimitive.content }
    val builder = StringBuilder()
    for (part in getValue("r").jsonArray) {
        val (text, unit, count) = part.jsonArray
        builder.append(text.jsonPrimitive.content)
        repeat(count.jsonPrimitive.int) { builder.append(unit.jsonPrimitive.content) }
    }
    return builder.toString()
}

/** The corpus, read from the test resources (written by the Python script, committed as it is). */
internal val differentialCorpus: List<DifferentialCase> by lazy {
    val stream = requireNotNull(DifferentialCase::class.java.getResourceAsStream("/codec-differential/corpus.json"))
    val root = Json.parseToJsonElement(stream.readBytes().decodeToString()).jsonObject
    root.getValue("cases").jsonArray.map { element ->
        val case = element.jsonObject
        DifferentialCase(
            case.getValue("n").jsonPrimitive.content,
            case.text(),
            case.getValue("d").jsonPrimitive.content,
            case.getValue("s").jsonPrimitive.content,
        )
    }
}

/**
 * What the codec says about [text]: `ok`, the wire name of the refusal, or `THROWN:<class>` for anything that escapes.
 * The `Throwable` is caught on purpose: a thrown `Error` (a stack overflow) is a verdict this test reports.
 */
@Suppress("TooGenericExceptionCaught") // an escaping Error is the finding under test, so it is turned into a verdict
internal fun verdictOf(
    text: String,
    direction: Direction,
): String =
    try {
        when (val result = inspect(text, direction)) {
            is CodecResult.Ok -> "ok"
            is CodecResult.Refused -> result.code.wire
        }
    } catch (thrown: Throwable) {
        "THROWN:" + thrown.javaClass.simpleName
    }

private const val KIB = 1024L

/** The default stack of a Java thread on Android (the main thread has more); the JUnit worker's own is not fixed. */
internal const val THREAD_STACK_KB = 1024L

/** Runs [block] on a new thread with a [kb] KiB stack and returns its value (or throws what it threw). */
internal fun <T> onStack(
    kb: Long,
    block: () -> T,
): T {
    var value: Result<T>? = null
    val thread = Thread(null, { value = runCatching(block) }, "stack-$kb", kb * KIB)
    thread.start()
    thread.join()
    return requireNotNull(value).getOrThrow()
}
