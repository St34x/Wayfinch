// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * N-H1 (spec notification-forwarding §1; SAT-PL-E1, -E2) and the RAM-only rule of `:notifications`,
 * over the class files of every class in our packages that the test class path carries (the classes the dex is built
 * from: `:app`, `:notifications`, every module, the vendored driver), this test source set excluded. Each rule also
 * runs on its planted negatives (`NotificationHardRulePlants.kt`), which must fail it name by name.
 */
class NotificationHardRuleTest {
    private val own =
        File(
            javaClass.protectionDomain.codeSource.location
                .toURI(),
        ).canonicalFile

    private val classPath: List<File> =
        System
            .getProperty("java.class.path")
            .split(File.pathSeparator)
            .filter { it.isNotEmpty() }
            .map { File(it).canonicalFile }
            .filter { it != own }
            .distinct()

    private val ours: List<ClassRefs> by lazy { ClassPool.scan(classPath, OURS) }

    private val notifications: List<ClassRefs> by lazy { ours.filter { it.name.startsWith(NOTIFICATIONS) } }

    private fun plant(type: Class<*>): ClassRefs =
        ClassPool.read(checkNotNull(type.getResourceAsStream(type.simpleName + ".class")).use { it.readBytes() })

    @Test
    fun `the scan reads the app, the vendored driver and the notifications classes, not the tests`() {
        val names = ours.map { it.name }.toSet()
        assertTrue(names.any { it.startsWith("app/hudcompanion/g2driver/") }, "no driver class read")
        assertTrue("${NOTIFICATIONS}PhoneNotificationListener" in names, "no listener class read")
        assertTrue("app/hudcompanion/service/LinkService" in names, "no app class read")
        assertTrue(names.none { it.startsWith("app/hudcompanion/sat/") }, "test classes were read")
    }

    @Test
    fun `no class of ours cancels, snoozes, acts on, replies to or opens a notification`() {
        assertEquals(emptyList<String>(), NotificationHardRules.acting(ours))
    }

    @Test
    fun `no string constant of ours names a banned class or member`() {
        assertEquals(emptyList<String>(), NotificationHardRules.constants(ours))
    }

    @Test
    fun `every planted call, field read and type reference fails the rule`() {
        val found = NotificationHardRules.acting(listOf(plant(PlantedNotificationActor::class.java)))
        val listener =
            listOf("cancelNotification", "cancelNotifications", "cancelAllNotifications", "setNotificationsShown")
                .plus("snoozeNotification")
        for (name in listener) assertTrue(found.any { it.endsWith(".$name") }, "$name passed:\n$found")
        val members =
            listOf(
                "android/app/Notification.actions",
                "android/app/Notification.contentIntent",
                "android/app/Notification.deleteIntent",
                "android/app/Notification.fullScreenIntent",
                "androidx/core/app/NotificationCompat.getAction",
                "androidx/core/app/NotificationCompat.getActionCount",
                "android/app/Notification\$WearableExtender.getActions",
                "androidx/core/app/NotificationCompat\$WearableExtender.getActions",
                "android/app/Notification\$BubbleMetadata.getIntent",
                "android/app/Notification\$BubbleMetadata.getDeleteIntent",
                "androidx/core/app/NotificationCompat\$BubbleMetadata.getIntent",
                "android/app/PendingIntent.send",
            )
        val types =
            listOf(
                "android/app/Notification\$Action",
                "androidx/core/app/NotificationCompat\$Action",
                "android/app/RemoteInput",
                "androidx/core/app/RemoteInput",
                "android/app/Notification\$CarExtender\$UnreadConversation",
                "androidx/core/app/NotificationCompat\$CarExtender\$UnreadConversation",
            ).map { "refers to $it" }
        for (expected in members + types) {
            assertTrue(found.any { it.endsWith(expected) }, "$expected passed:\n$found")
        }
    }

    @Test
    fun `every planted banned name as a string constant fails the rule`() {
        val planted = PlantedNotificationNames.names
        val found = NotificationHardRules.constants(listOf(plant(PlantedNotificationNames::class.java)))
        for (name in planted) assertTrue(found.any { it.endsWith("holds \"$name\"") }, "$name passed: $found")
        val missing = NotificationHardRules.BANNED_MEMBER_NAMES - planted.toSet()
        assertEquals(emptySet<String>(), missing, "banned member names without a planted constant")
        val classForms = planted.filter { '.' in it || '/' in it }
        assertTrue(classForms.all { it in NotificationHardRules.BANNED_NAME_FORMS }, "$classForms")
    }

    @Test
    fun `notifications reads only the listed members of the post and the notification`() {
        assertTrue(notifications.isNotEmpty(), "no notifications class read")
        assertEquals(emptyList<String>(), NotificationHardRules.unlistedReads(notifications))
        val planted = NotificationHardRules.unlistedReads(listOf(plant(PlantedNotificationActor::class.java)))
        assertTrue(planted.any { it.endsWith("reads android/app/Notification.contentIntent") }, "$planted")
    }

    @Test
    fun `notifications reaches no file, preference, database, backup, log or network`() {
        assertTrue(notifications.isNotEmpty(), "no notifications class read")
        assertEquals(emptyList<String>(), NotificationHardRules.storage(notifications))
        val planted = NotificationHardRules.storage(listOf(plant(PlantedNotificationStore::class.java)))
        for (owner in listOf("java/io/File", "android/content/SharedPreferences", "java/net/URI")) {
            assertTrue(planted.any { it.endsWith("refers to $owner") }, "$owner passed: $planted")
        }
    }
}

private const val OURS = "app/hudcompanion/"
private const val NOTIFICATIONS = "app/hudcompanion/notifications/"
