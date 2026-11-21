// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.debug

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// QA of T1.420, acceptance ids AC-1 and AC-2 (trace shape, canaries). Fixtures: AnrExportQaRig.
internal class AnrExportQaTest : AnrExportQaRig() {
    // ---- AC-1: realistic fixture -> main frames in order, lock held-by, holder frames, nothing else ----

    @Test
    fun `ac1 a multi-thread dump gives the main frames in order, the lock holder and its frames only`() {
        val expected = qaMainFrames + "lock held-by=23" + qaHolderFrames
        assertEquals(expected, AnrTrace.reduce(qaDump().asSequence()))
        val bundle =
            qaBundle(listOf(ExitRecord(1L, 6, 100, "user request after error: Input dispatching timed out", expected)))
        val frameLines = bundle.lines().filter { it.startsWith("exit.0.frame.") }
        assertEquals(expected.mapIndexed { j, f -> "exit.0.frame.$j=$f" }, frameLines)
        assertEquals(1, bundle.lines().count { it.startsWith("exit.0=") })
    }

    @Test
    fun `ac1 the decoy threads before and after main are never read, a holder before main is found`() {
        val text = AnrTrace.reduce(qaDump().asSequence()).joinToString("\n")
        assertFalse("Decoy" in text, text)
        // holder block first, main second
        val holderFirst =
            listOf("\"w\" prio=5 tid=23 Sleeping", "  at java.lang.Thread.sleep(Thread.java:450)", "") +
                qaDump().dropWhile { !it.startsWith("\"main\"") }.takeWhile { !it.startsWith("\"Binder") }
        val out = AnrTrace.reduce(holderFirst.asSequence())
        assertTrue("lock held-by=23" in out, out.toString())
        assertEquals("java.lang.Thread.sleep(Thread.java:450)", out.last())
    }

    @Test
    fun `ac1 a lock holder that is not in the dump gives the lock line and no holder frames`() {
        val noHolder = qaDump().takeWhile { !it.startsWith("\"Binder") }
        assertEquals(qaMainFrames + "lock held-by=23", AnrTrace.reduce(noHolder.asSequence()))
    }

    @Test
    fun `ac1 facts about frames of the platform shape that are reduced to a question mark`() {
        val lines =
            listOf(
                "\"main\" prio=5 tid=1 Blocked",
                "  at java.lang.Object.wait(Native method)",
                "  at app.hudcompanion.ui.Home\$\$ExternalSyntheticLambda0.run(D8\$\$SyntheticClass:0)",
                "  at app.hudcompanion.ui.Home.go(Home.kt:5)",
            )
        assertEquals(listOf("?", "?", "app.hudcompanion.ui.Home.go(Home.kt:5)"), AnrTrace.reduce(lines.asSequence()))
    }

    // ---- AC-2: canaries never reach the bundle ----

    @Test
    fun `ac2 no canary of any kind reaches the bundle through the trace or a description that carries all of them`() {
        val frames = AnrTrace.reduce(qaDump().asSequence())
        val all = qaSecrets.joinToString(" ")
        val bundle = qaBundle(listOf(ExitRecord(1L, 6, 100, all, frames)))
        qaSecrets.forEach { assertFalse(it in bundle, "the bundle holds '$it'") }
        assertFalse(
            "OkHttp" in bundle || "Cmd line" in bundle || "0x0a1b" in bundle || "Decoy" in bundle ||
                "Signal Catcher" in bundle,
        )
    }

    @Test
    fun `ac2 hostile frame lines in every position are dropped or reduced`() {
        val hostile =
            listOf("\"main\" prio=5 tid=1 Blocked") +
                qaSecrets.flatMap {
                    listOf(
                        "  at $it",
                        "  at $it.run(Run.kt:1)",
                        "  at com.example.$it.run(Run.kt:1)",
                        "  at app.hudcompanion.X.run(X.kt:1) $it",
                        "  $it",
                        "  native: #00 pc 0000000000a3b4c4  /data/$it/libx.so (a+1)",
                        "  native: #01 pc 0000000000a3b4c4  /apex/x/$it (a+1)",
                    )
                } +
                listOf("  - waiting to lock <0x1> (a b) held by thread 23 $qaToken")
        val bundle = qaBundle(listOf(ExitRecord(1L, 6, 100, null, AnrTrace.reduce(hostile.asSequence()))))
        qaSecrets.forEach { assertFalse(it in bundle, "the bundle holds '$it'") }
    }

    @Test
    fun `ac2 a frame list handed to the bundle that is not in reduced shape is rewritten to a question mark`() {
        val bundle =
            qaBundle(
                listOf(
                    ExitRecord(
                        1L,
                        6,
                        100,
                        null,
                        qaSecrets + "OkHttp $qaUrl" + "com.example.Hook.run(Hook.java:5)",
                    ),
                ),
            )
        qaSecrets.forEach { assertFalse(it in bundle, "the bundle holds '$it'") }
        assertFalse("OkHttp" in bundle || "com.example" in bundle)
    }

    @Test
    fun `ac2 descriptions with a url, an e-mail, a host name or a question never pass`() {
        listOf(qaUrl, qaMail, qaHost, "see $qaHost now", "mail $qaMail", QA_QUESTION, QA_PRINT, "x $qaUrl y").forEach {
            assertEquals("exit.0.desc=?", qaDesc(it), "for '$it'")
        }
    }

    @Test
    fun `ac2 a description made of a token, 6-digit code, 16-hex id or IPv4 plus words`() {
        // Facts (not a ruling): the shape check has no rule for these forms, so they pass when they are the whole text.
        val words = "stop app.hudcompanion due to"
        val results =
            listOf(
                qaToken,
                qaCode,
                qaDevice,
                qaIp,
                "$words $qaToken",
                "$words $qaCode",
                "$words $qaDevice",
                "$words $qaIp",
            )
        results.forEach { println("QA-420 desc fact: '$it' -> ${qaDesc(it)}") }
        // The 8+ digit run, the dotted name and the url/mail rules still hold next to them.
        assertEquals("exit.0.desc=?", qaDesc("code 12345678"))
        assertEquals("exit.0.desc=?", qaDesc("$words $qaHost"))
        // What the shape lets through today: a lone token-shaped word, a 6-digit code, a 16-hex id, an IPv4 address.
        assertEquals("exit.0.desc=$qaToken", qaDesc(qaToken))
        assertEquals("exit.0.desc=$qaCode", qaDesc(qaCode))
        assertEquals("exit.0.desc=$qaDevice", qaDesc(qaDevice))
        assertEquals("exit.0.desc=$qaIp", qaDesc(qaIp))
    }

    @Test
    fun `ac2 plausible system descriptions of an ANR exit and what the shape does with them`() {
        val keep =
            "Input dispatching timed out (a1b2c3d app.hudcompanion/app.hudcompanion.MainActivity (server) " +
                "is not responding. Waited 5001ms)"
        val windowed =
            "Input dispatching timed out (Window{a1b2c3d u0 app.hudcompanion/app.hudcompanion.MainActivity} " +
                "is not responding. Waited 5001ms)"
        val longReal =
            "user request after error: Input dispatching timed out " +
                "(a1b2c3d app.hudcompanion/app.hudcompanion.MainActivity " +
                "(server) is not responding. Waited 5001ms for MotionEvent(action=DOWN, x=1.0, y=2.0, deviceId=3))"
        listOf(keep, windowed, longReal).forEach { println("QA-420 desc fact (len ${it.length}): -> ${qaDesc(it)}") }
        assertEquals("exit.0.desc=$keep", qaDesc(keep))
        assertEquals("exit.0.desc=?", qaDesc(windowed)) // '{' and '}' are outside the character set
        assertEquals(if (longReal.length > 160) "exit.0.desc=?" else "exit.0.desc=$longReal", qaDesc(longReal))
    }
}
