// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

import app.hudcompanion.notifications.NotificationRig.Companion.meta
import app.hudcompanion.notifications.NotificationRig.Companion.text
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationFieldsTest {
    private fun build(
        text: PostedText,
        mask: Boolean = true,
    ) = NotificationFields.build(meta(), text, mask)

    private fun bytes(value: String) = value.toByteArray(Charsets.UTF_8).size

    @Test
    fun `title is the newest message's sender, else the title extra`() {
        val messaging = text().copy(sender = "Sample person", latest = "Sample newest")
        assertEquals("Sample person", build(messaging).title)
        assertEquals("Sample sender", build(text()).title)
        assertEquals("Sample sender", build(messaging.copy(sender = null)).title)
    }

    @Test
    fun `subtitle is the conversation title or empty`() {
        assertEquals("Sample group", build(text().copy(conversation = "Sample group")).subtitle)
        assertEquals("", build(text()).subtitle)
    }

    @Test
    fun `title is the app label when there is no sender and no title extra`() {
        assertEquals("Sample app", build(text(title = null)).title)
        assertEquals("Sample app", build(text(title = "")).title)
        assertEquals("Sample app", build(text(title = null).copy(sender = "")).title)
        assertEquals("Sample person", build(text(title = null).copy(sender = "Sample person")).title)
        assertEquals("Sample sender", build(text()).title)
    }

    @Test
    fun `subtitle is the conversation title, else the sub text, else empty`() {
        val both = text().copy(conversation = "Sample group", subText = "Sample sub")
        assertEquals("Sample group", build(both).subtitle)
        assertEquals("Sample sub", build(both.copy(conversation = null)).subtitle)
        assertEquals("Sample sub", build(both.copy(conversation = "")).subtitle)
        assertEquals("", build(both.copy(conversation = null, subText = null)).subtitle)
        assertEquals("", build(both.copy(conversation = null, subText = "")).subtitle)
    }

    @Test
    fun `the app label used as title is not code-masked, the sub text is`() {
        val out = build(text(title = null).copy(appLabel = "App 1234", subText = "Room 5512"))
        assertEquals("App 1234", out.title)
        assertEquals("Room ••••", out.subtitle)
        assertEquals(1, out.masked)
        assertEquals("App 1234", out.displayName)
    }

    @Test
    fun `message is the newest message, else the big text, else the text`() {
        val all = text().copy(latest = "Sample newest", bigText = "Sample big")
        assertEquals("Sample newest", build(all).message)
        assertEquals("Sample big", build(all.copy(latest = null)).message)
        assertEquals("Sample text", build(all.copy(latest = null, bigText = null)).message)
        assertEquals("", build(text(text = null)).message)
    }

    @Test
    fun `display name is the app label, app identifier the package, time the post time`() {
        val out = build(text())
        assertEquals("Sample app", out.displayName)
        assertEquals(NotificationRig.APP, out.packageName)
        assertEquals(1_790_000_000_000L, out.postTimeMs)
        assertEquals(meta().key, out.key)
    }

    @Test
    fun `fields are passed on uncleaned and uncut, the driver cleans and cuts`() {
        val long = "\uD83D\uDE00".repeat(200)
        val raw = "x\u0001y\u202Ez" + "ж".repeat(400)
        val out = build(text(title = long, text = raw).copy(conversation = long, appLabel = "a\u200Fpp"))
        assertEquals(long, out.title)
        assertEquals(long, out.subtitle)
        assertEquals(raw, out.message)
        assertEquals("a\u200Fpp", out.displayName)
        assertEquals(800, bytes(out.title), "over the 63-byte cap and still whole")
    }

    @Test
    fun `the mask runs over the whole text, before the driver's cut`() {
        val exact = "x".repeat(505) + " 1234567890"
        assertTrue(bytes(exact) > 511)
        val out = build(text(text = exact))
        assertEquals("x".repeat(505) + " ••••", out.message)
        assertEquals(1, out.masked)
    }

    @Test
    fun `the mask applies to title, subtitle and message only and only when the setting is on`() {
        val digits =
            text(title = "From 48291", text = "Code 482913").copy(conversation = "Room 5512", appLabel = "App 1234")
        val masked = build(digits)
        assertEquals("From ••••", masked.title)
        assertEquals("Room ••••", masked.subtitle)
        assertEquals("Code ••••", masked.message)
        assertEquals("App 1234", masked.displayName)
        assertEquals(3, masked.masked)
        val plain = build(digits, mask = false)
        assertEquals("Code 482913", plain.message)
        assertEquals(0, plain.masked)
    }
}
