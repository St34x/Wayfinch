// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

/**
 * The fields of one admitted notification (spec notification-forwarding §1, §6): `title` = the newest message's
 * sender, else `EXTRA_TITLE`; `subtitle` = the conversation title or empty; `message` = the newest message, else
 * `EXTRA_BIG_TEXT`, else `EXTRA_TEXT`; `display_name` = the app label; `app_identifier` = the package; the post time.
 * The code mask runs here on title, subtitle and message, over the whole text. The control and bidi clean and the cut
 * to the firmware byte caps are the driver's (NF-1 `NotificationText`, one place), so the mask comes before the cut
 * as the spec asks. Pure.
 */
internal object NotificationFields {
    fun build(
        meta: NotificationMeta,
        text: PostedText,
        maskCodes: Boolean,
    ): OutgoingNotification {
        var masked = 0

        fun masked(raw: String?): String {
            val value = raw.orEmpty()
            if (!maskCodes) return value
            return CodeMask.mask(value).also { masked += it.second }.first
        }
        val message = listOf(text.latest, text.bigText, text.text).firstOrNull { !it.isNullOrEmpty() }
        return OutgoingNotification(
            key = meta.key,
            packageName = meta.packageName,
            title = masked(text.sender.takeUnless { it.isNullOrEmpty() } ?: text.title),
            subtitle = masked(text.conversation),
            message = masked(message),
            postTimeMs = text.postTimeMs,
            displayName = text.appLabel,
            masked = masked,
        )
    }
}
