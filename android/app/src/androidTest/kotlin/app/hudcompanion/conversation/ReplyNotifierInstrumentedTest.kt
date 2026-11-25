// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationManager
import android.os.ParcelFileDescriptor
import android.service.notification.StatusBarNotification
import androidx.test.platform.app.InstrumentationRegistry
import app.hudcompanion.R
import app.hudcompanion.conformance.ScreenConformance
import app.hudcompanion.hermeslink.identity.KeystoreSealer
import app.hudcompanion.hermeslink.link.LinkReply
import app.hudcompanion.kit.NotificationsOn
import app.hudcompanion.protocol.generated.MsgOutBody
import app.hudcompanion.protocol.generated.MsgOutKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executor

/**
 * The reply notification on the device (operator 2026-11-21): a completed agent reply that nobody looks at becomes
 * one notification of ours on the channel `Assistant replies` with the agent's label as the title and the reply as the
 * text, through the real [ChatLog] and the real [NotificationManager]; a reply whose chat is on screen while the app is
 * in front posts none. The forwarding to the glasses reads the same notification (JVM tests of `:notifications`).
 */
class ReplyNotifierInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = target.getSystemService(NotificationManager::class.java)
    private val dir = File(target.cacheDir, "reply-notifier-test")
    private val sealer = KeystoreSealer("reply-notifier-test")
    private var next = 0

    private fun log(front: Boolean): ChatLog =
        ChatLog(ChatStore(dir, sealer), writer = Executor { it.run() }, notice = ReplyNotifier(target) { front })
            .also { it.load() }

    private fun reply(
        lane: String,
        text: String,
    ): LinkReply {
        val id = "01J" + (++next).toString().padStart(23, '0')
        return LinkReply(null, MsgOutBody(MsgOutKind.ANSWER, text, "glasses:$lane", true, agent = lane), id, null)
    }

    /** Our reply notifications, without the group summary the system adds once an app shows several. */
    private fun ours(): List<StatusBarNotification> =
        manager.activeNotifications.filter {
            it.notification.channelId == ReplyNotifier.CHANNEL_ID &&
                it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
        }

    private fun StatusBarNotification.title(): String? =
        notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun waitFor(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000L
        while (!done() && System.currentTimeMillis() < end) Thread.sleep(50L)
        assertTrue("the notifications did not appear in time", done())
    }

    private fun shell(command: String) {
        val out = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes() }
    }

    /** Each test starts with notifications allowed, none of ours shown and an empty chat store. */
    private fun fresh() {
        NotificationsOn().enable()
        manager.cancelAll()
        dir.deleteRecursively()
    }

    private fun cleanUp() {
        manager.cancelAll()
        dir.deleteRecursively()
        sealer.destroy()
        // fresh() allowed the notifications for this class; put the app's appops back to what a run starts with, as the
        // classes that hide the notification do (they set `ignore` and reset), and wait for the command to end
        shell("cmd appops reset ${target.packageName}")
    }

    private fun clean(body: () -> Unit) {
        fresh()
        try {
            body()
        } finally {
            cleanUp()
        }
    }

    @Test
    fun aReplyNobodyLooksAtIsOneNotificationOnTheAssistantRepliesChannel() =
        clean {
            log(front = false).replied(reply("work", "The build is green and the tests passed."))
            waitFor { ours().size == 1 }
            val shown = ours().single()
            assertEquals("work", shown.title())
            val extras = shown.notification.extras
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            assertEquals("The build is green and the tests passed.", text)
            assertEquals(Notification.CATEGORY_MESSAGE, shown.notification.category)
            val channel = manager.getNotificationChannel(ReplyNotifier.CHANNEL_ID)
            assertEquals(target.getString(R.string.app_assistant_replies_channel), channel?.name?.toString())
            assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel?.importance)
            InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
            )
            Thread.sleep(2_000L)
            ScreenConformance().shoot("rcn-reply-shade", logcat = true)
            shell("cmd statusbar collapse")
        }

    @Test
    fun twoRepliesAreTwoNotificationsAndAReplayAddsNone() =
        clean {
            val chat = log(front = false)
            val first = reply("work", "first")
            chat.replied(first)
            chat.replied(reply("assistant", "second"))
            chat.replied(first)
            waitFor { ours().size >= 2 }
            Thread.sleep(300L)
            assertEquals(listOf("assistant", "work"), ours().map { it.title() }.sortedBy { it })
        }

    @Test
    fun aReplyWhoseChatIsOnScreenWhileTheAppIsInFrontPostsNone() =
        clean {
            val chat = log(front = true)
            chat.showing(ChatFilter.Agent("work"))
            chat.replied(reply("work", "seen in the chat"))
            chat.replied(reply("other", "another agent"))
            waitFor { ours().isNotEmpty() }
            Thread.sleep(300L)
            assertEquals(listOf("other"), ours().map { it.title() })
        }
}
