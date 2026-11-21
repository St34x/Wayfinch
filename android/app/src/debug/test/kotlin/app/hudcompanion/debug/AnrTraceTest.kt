// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InputStream

// The canaries are joined at run time, so that the secret scanners of the export do not read them as literal keys.
internal val canaryHost = listOf("canary", "7f3a", "example", "net").joinToString(".")
internal val canaryToken = listOf("tok", "9f8e7d6c", "5b4a3928", "1706").joinToString("_")
internal val canaryDevice = listOf("a1b2c3d4", "e5f60718").joinToString("")
internal const val CANARY_PRINT = "google/sdk_gphone64_arm64/emu64a:16/BP22.250325.006/13344233:userdebug/dev-keys"
internal const val CANARY_CODE = "482913"
internal const val CANARY_QUESTION = "What is the weather in Lyon tomorrow?"

/** An ANR dump in the platform's shape: "main" blocked on a lock that thread 23 (named after a URL) holds. */
internal fun anrDump(): List<String> =
    listOf(
        "----- pid 4242 at 2026-11-04 11:59:02.123456789+0100 -----",
        "Cmd line: app.hudcompanion $canaryDevice",
        "Build fingerprint: '$CANARY_PRINT'",
        "ABI: 'arm64'",
        "DALVIK THREADS (27):",
        "\"main\" prio=5 tid=1 Blocked",
        "  | group=\"main\" sCount=1 ucsCount=0 flags=1 obj=0x72a1b2c8 self=0xb400007a0f210380",
        "  | sysTid=4242 nice=-10 cgrp=top-app sched=0/0 handle=0x7b4f5b14f8 code=$CANARY_CODE",
        "  at app.hudcompanion.service.LinkSession.status(LinkSession.kt:88)",
        "  - waiting to lock <0x0e3f0b5c> (a java.lang.Object) held by thread 23",
        "  at app.hudcompanion.debug.proto.ProtoController.refresh(ProtoController.kt:120)",
        "  at com.${canaryHost.substringBefore('.')}.Hook.run(Hook.java:5)",
        "  at android.os.Handler.handleCallback(Handler.java:959) $canaryToken",
        "  at android.os.Looper.loop(Looper.java:317)",
        "  at okhttp3.Evil.connect($canaryHost:443)",
        "  at java.lang.reflect.Method.invoke(Native method)",
        "  at com.android.internal.os.ZygoteInit.main(ZygoteInit.java:886)",
        "",
        "\"OkHttp https://$canaryHost/v1/$canaryToken\" daemon prio=5 tid=23 Sleeping",
        "  | group=\"main\" sCount=1 ucsCount=0 flags=1 obj=0x13c40000 self=0xb400007a0f2d1e00",
        "  native: #00 pc 000000000009a5e8  /apex/com.android.runtime/lib64/bionic/libc.so (nanosleep+8) (BuildId: 1a)",
        "  native: #01 pc 0000000000012340  /data/app/~~x==/app.hudcompanion-y/base.apk!libevil.so (z+4)",
        "  at java.lang.Thread.sleep(Thread.java:450)",
        "  - locked <0x0e3f0b5c> (a java.lang.Object)",
        "  - question: $CANARY_QUESTION",
        "  at app.hudcompanion.service.LinkSession.connect(LinkSession.kt:140)",
        "",
        "\"Signal Catcher\" daemon prio=10 tid=4 Runnable",
        "  at app.hudcompanion.Other.other(Other.kt:1)",
        "",
        "----- end 4242 -----",
    )

internal val anrExpected =
    listOf(
        "app.hudcompanion.service.LinkSession.status(LinkSession.kt:88)",
        "app.hudcompanion.debug.proto.ProtoController.refresh(ProtoController.kt:120)",
        "?",
        "?",
        "android.os.Looper.loop(Looper.java:317)",
        "?",
        "?",
        "com.android.internal.os.ZygoteInit.main(ZygoteInit.java:886)",
        "lock held-by=23",
        "native libc.so",
        "?",
        "java.lang.Thread.sleep(Thread.java:450)",
        "app.hudcompanion.service.LinkSession.connect(LinkSession.kt:140)",
    )

internal val canaries
    get() = listOf(canaryHost, canaryToken, canaryDevice, CANARY_PRINT, CANARY_CODE, CANARY_QUESTION, "OkHttp", "evil")

/** A stream of [size] bytes that starts with [head], counts the bytes handed out and records its close. */
internal class CountingStream(
    head: String,
    private val size: Int,
) : InputStream() {
    private val prefix = head.toByteArray(Charsets.UTF_8)
    var served = 0
    var closed = false

    override fun read(): Int =
        when {
            served >= size -> -1
            served < prefix.size -> prefix[served++].toInt() and 0xff
            else -> 'x'.code.also { served++ }
        }

    override fun close() {
        closed = true
    }
}

/** T1.420: the reduced main-thread trace of an ANR dump and the exit description shape. */
class AnrTraceTest {
    @Test
    fun `the main frames in order, the lock holder and its frames are kept, nothing else`() {
        assertEquals(anrExpected, AnrTrace.reduce(anrDump().asSequence()))
    }

    @Test
    fun `no thread name, canary host, token, device id, fingerprint, code or question reaches the frames`() {
        val text = AnrTrace.reduce(anrDump().asSequence()).joinToString("\n")
        canaries.forEach { assertFalse(it in text, "the frames hold '$it'") }
        assertFalse("0x" in text || "Cmd line" in text || "/apex/" in text, text)
    }

    @Test
    fun `a 5 MiB stream is read up to 256 KiB, closed, and gives at most 48 + 1 + 24 lines`() {
        val main = List(100) { "  at app.hudcompanion.Deep.f$it(Deep.kt:$it)" }
        val holder = List(100) { "  at java.lang.Thread.g$it(Thread.java:$it)" }
        val lines =
            listOf("\"main\" prio=5 tid=1 Blocked", "  - waiting to lock <0x1> (a a) held by thread 7") +
                main + "" + "\"w\" prio=5 tid=7 Runnable" + holder + ""
        val stream = CountingStream(lines.joinToString("\n", postfix = "\n"), 5 * 1024 * 1024)
        val frames = AnrTrace.framesOf { stream }
        assertTrue(stream.served <= TRACE_READ_LIMIT, "read ${stream.served} bytes")
        assertTrue(stream.closed)
        assertEquals(48 + 1 + 24, frames.size)
        assertEquals("lock held-by=7", frames[48])
        assertEquals("java.lang.Thread.g23(Thread.java:23)", frames.last())
    }

    @Test
    fun `a missing or failing stream gives no frames and is closed`() {
        assertEquals(emptyList<String>(), AnrTrace.framesOf { null })
        assertEquals(emptyList<String>(), AnrTrace.framesOf { throw IOException("no trace") })
        val failing =
            object : InputStream() {
                var closed = false

                override fun read(): Int = throw IOException("broken")

                override fun close() {
                    closed = true
                }
            }
        assertEquals(emptyList<String>(), AnrTrace.framesOf { failing })
        assertTrue(failing.closed)
    }

    @Test
    fun `a dump without a main thread gives no frames, a main without a lock no holder`() {
        val noMain = anrDump().filterNot { it.startsWith("\"main\"") }
        assertEquals(emptyList<String>(), AnrTrace.reduce(noMain.asSequence()))
        val noLock = anrDump().filterNot { "waiting to lock" in it }
        assertEquals(anrExpected.take(8), AnrTrace.reduce(noLock.asSequence()))
    }

    @Test
    fun `a description in its shape is kept whole`() {
        listOf(
            "user request after error: Input dispatching timed out",
            "stop app.hudcompanion due to from pid 1234",
            "app.hudcompanion/app.hudcompanion.HomeActivity (server) is not responding. Waited 5001ms",
            "crash: java.lang.IllegalStateException",
        ).forEach { assertEquals(it, AnrTrace.description(it)) }
    }

    @Test
    fun `a description out of its shape becomes a question mark`() {
        listOf(
            null,
            "",
            "x".repeat(161),
            "sent to https://host",
            "user@host",
            "pid 123456789",
            "loaded com.example.Host",
            "line one\nline two",
            CANARY_PRINT,
            CANARY_QUESTION,
            "to $canaryHost token=$canaryToken id=$canaryDevice fp=$CANARY_PRINT code=$CANARY_CODE $CANARY_QUESTION",
        ).forEach { assertEquals("?", AnrTrace.description(it), "for '$it'") }
    }

    @Test
    fun `only the shapes reduce writes count as reduced`() {
        (anrExpected + "native libc.so").forEach { assertTrue(AnrTrace.isReduced(it), it) }
        listOf("OkHttp https://x/y", "com.example.Hook.run(Hook.java:5)", "native ../x.so", "lock held-by=x", "")
            .forEach { assertFalse(AnrTrace.isReduced(it), it) }
    }
}
