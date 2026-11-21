// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.protocol.enroll.EnrolAnswer
import app.hudcompanion.protocol.enroll.EnrolAnswerBody
import app.hudcompanion.protocol.enroll.EnrolFailure
import okhttp3.tls.HeldCertificate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Duration

private const val DEVICE_ID = "0123456789abcdef"
private const val BUSY_S = 60L

/** The exhaustive outcome match of the result handling: which result each outcome gives and when it abandons. */
class EnrolOutcomeMatchTest {
    private var abandoned = 0
    private var stores = 0

    private fun settled(
        outcome: EnrolOutcome,
        stored: EnrolResult = EnrolResult.Stored(DEVICE_ID),
    ): EnrolResult =
        settle(outcome, { abandoned++ }) {
            stores++
            stored
        }

    private fun issued(): EnrolOutcome {
        val pem =
            HeldCertificate
                .Builder()
                .commonName("device")
                .build()
                .certificatePem()
        val body = """{"cert":"${pem.replace("\n", "\\n")}","token":"throwaway","deviceId":"$DEVICE_ID"}"""
        val answer = EnrolAnswer.of(200, EnrolAnswerBody { body.toByteArray() }) { }
        check(answer is EnrolAnswer.Issued)
        return EnrolOutcome.Answered(answer)
    }

    @Test
    fun notSentMeansTheCodeIsNotSpentAndAbandonsThePendingKey() {
        assertEquals(EnrolResult.NotUsable, settled(EnrolOutcome.NotSent("BAD_PINS")))
        assertEquals(1, abandoned)
        assertEquals(0, stores)
    }

    @Test
    fun noAnswerAfterTheWaitAsksForANewLinkAndAbandonsThePendingKey() {
        assertEquals(EnrolResult.AskNewLink, settled(EnrolOutcome.NoAnswer("SocketTimeoutException", timedOut = true)))
        assertEquals(EnrolResult.Lost, settled(EnrolOutcome.NoAnswer("SocketException")))
        assertEquals(2, abandoned)
        assertEquals(0, stores)
    }

    @Test
    fun everyAnsweredFailureKindGivesItsResultAndAbandonsWithoutStoring() {
        val wait = Duration.ofSeconds(BUSY_S)
        val expected =
            mapOf(
                EnrolFailure.BAD_ANSWER to EnrolResult.Failed,
                EnrolFailure.BAD_REQUEST to EnrolResult.Failed,
                EnrolFailure.REFUSED to EnrolResult.CodeGone,
                EnrolFailure.TOO_LARGE to EnrolResult.Failed,
                EnrolFailure.RATE_LIMITED to EnrolResult.Busy(wait),
                EnrolFailure.UNAVAILABLE to EnrolResult.Busy(wait),
                EnrolFailure.UNEXPECTED_STATUS to EnrolResult.Failed,
            )
        assertEquals(EnrolFailure.entries.toSet(), expected.keys, "every kind has a row")
        EnrolFailure.entries.forEach { kind ->
            val outcome = EnrolOutcome.Answered(EnrolAnswer.Failed(kind), wait)
            assertEquals(expected.getValue(kind), settled(outcome), kind.name)
        }
        assertEquals(EnrolFailure.entries.size, abandoned)
        assertEquals(0, stores)
    }

    @Test
    fun aCancelledSendAndAnUnsentRequestBeforeItLeftAbandonWithoutStoring() {
        assertEquals(EnrolResult.Cancelled, settled(EnrolOutcome.Cancelled))
        assertEquals(EnrolResult.Offline, settled(EnrolOutcome.NotSent(NOT_SENT_OFFLINE)))
        assertEquals(EnrolResult.Unverified, settled(EnrolOutcome.NotSent(NOT_SENT_UNVERIFIED)))
        assertEquals(EnrolResult.NotUsable, settled(EnrolOutcome.NotSent("BAD_ORIGIN")))
        assertEquals(4, abandoned)
        assertEquals(0, stores)
    }

    @Test
    fun anIssuedAnswerIsStoredOnceAndKeepsTheKeyOnlyWhenStored() {
        assertEquals(EnrolResult.Stored(DEVICE_ID), settled(issued()))
        assertEquals(0, abandoned)
        assertEquals(EnrolResult.Failed, settled(issued(), stored = EnrolResult.Failed))
        assertEquals(1, abandoned)
        assertEquals(2, stores)
    }
}
