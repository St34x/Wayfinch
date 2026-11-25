// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

/**
 * What the filter reads of one posted notification, before any text is read: its key and package, the flags of the
 * skips and its [channel] (the one channel of our own app that is a source, `NotificationIntake`'s `ownChannels`).
 * [ongoing] is an ongoing event or a foreground-service notification. RAM only; [toString] holds no key.
 */
internal data class NotificationMeta(
    val key: String,
    val packageName: String,
    val summary: Boolean,
    val ongoing: Boolean,
    val localOnly: Boolean,
    val secret: Boolean,
    val channel: String? = null,
) {
    override fun toString(): String = "NotificationMeta(summary=$summary ongoing=$ongoing local=$localOnly)"
}

/**
 * The texts of an admitted notification, read only after the filter let it through: [sender] and [latest] of the
 * newest MessagingStyle message, the extras `EXTRA_TITLE` ([title]), `EXTRA_CONVERSATION_TITLE` ([conversation]),
 * `EXTRA_SUB_TEXT` ([subText]), `EXTRA_BIG_TEXT` ([bigText]) and `EXTRA_TEXT` ([text]), the app label and the post
 * time. RAM only; [toString] holds a length, never a text.
 */
internal data class PostedText(
    val sender: String?,
    val title: String?,
    val conversation: String?,
    val subText: String?,
    val latest: String?,
    val bigText: String?,
    val text: String?,
    val appLabel: String,
    val postTimeMs: Long,
) {
    override fun toString(): String {
        val chars = listOfNotNull(sender, title, conversation, subText, latest, bigText, text).sumOf { it.length }
        return "PostedText(chars=$chars)"
    }
}

/**
 * Why a notification is not sent; the log token is the lower-case name (`notif drop reason=<token>`).
 * [PACKAGE_TOO_LONG]: a package name over the firmware's 63-byte `app_identifier` cap (Lead steer 2026-11-15: never
 * sent, the FrameGuard gate would reject a cut package).
 */
internal enum class DropReason {
    MASTER_OFF,
    APP_OFF,
    PACKAGE_TOO_LONG,
    SUMMARY,
    OWN,
    ONGOING,
    LOCAL_ONLY,
    SECRET,
    QUEUE_FULL,
}

/**
 * One notification ready for the driver: the extracted fields after the code mask, keyed by the Android notification
 * [key] (the driver maps it to the `msg_id`). Not cleaned and not cut: the driver does both (NF-1). [masked] is the
 * number of code runs replaced. RAM only, released after the write or the drop; [toString] holds the byte count only,
 * never a field.
 */
public data class OutgoingNotification(
    public val key: String,
    public val packageName: String,
    public val title: String,
    public val subtitle: String,
    public val message: String,
    public val postTimeMs: Long,
    public val displayName: String,
    public val masked: Int,
) {
    /** UTF-8 bytes of the five text fields before the driver's cut (the `bytes=` of the send log line). */
    internal val bytes: Int
        get() =
            listOf(title, subtitle, message, displayName, packageName)
                .sumOf { it.toByteArray(Charsets.UTF_8).size }

    override fun toString(): String = "OutgoingNotification(bytes=$bytes masked=$masked)"
}
