// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.notifications

/**
 * The fields of one admitted notification (spec notification-forwarding §1, §6): `title` = the newest message's
 * sender, else `EXTRA_TITLE`, else the app label; `subtitle` = the conversation title, else `EXTRA_SUB_TEXT`, else
 * empty; `message` = the newest message, else `EXTRA_BIG_TEXT`, else `EXTRA_TEXT`; `display_name` = the app label;
 * `app_identifier` = the package; the post time. The code mask runs here on title, subtitle and message, over the
 * whole text (not on the app label used as a title: `display_name` is not masked either). The control and bidi clean
 * and the cut to the firmware byte caps are the driver's (NF-1 `NotificationText`, one place), so the mask comes
 * before the cut as the spec asks. Pure.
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
        return OutgoingNotification(
            key = meta.key,
            packageName = meta.packageName,
            title = first(text.sender, text.title)?.let { masked(it) } ?: text.appLabel,
            subtitle = masked(first(text.conversation, text.subText)),
            message = masked(first(text.latest, text.bigText, text.text)),
            postTimeMs = text.postTimeMs,
            displayName = text.appLabel,
            masked = masked,
        )
    }

    /** The first value that is not null or empty. */
    private fun first(vararg values: String?): String? = values.firstOrNull { !it.isNullOrEmpty() }
}
