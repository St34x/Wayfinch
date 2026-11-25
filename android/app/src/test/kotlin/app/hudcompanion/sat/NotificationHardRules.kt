// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.sat

/**
 * The hard rule N-H1 (spec notification-forwarding §1; no setting) as checks over class files, matched by owner
 * and member: no class of ours cancels, snoozes or marks shown a notification, reads its actions or its content,
 * delete or full-screen intent, touches an action, a reply (`RemoteInput`), the wearable or car extender actions or
 * the bubble intents, or calls any `PendingIntent.send*`. Building our own notification stays allowed (the builders
 * are not banned). Each check returns one line per finding (empty = pass).
 */
internal object NotificationHardRules {
    private const val LISTENER_API = "android/service/notification/NotificationListenerService"
    private const val NOTIFICATION = "android/app/Notification"
    private const val SBN = "android/service/notification/StatusBarNotification"
    private const val COMPAT = "androidx/core/app/NotificationCompat"

    private val LISTENER_MEMBERS =
        setOf(
            "cancelNotification",
            "cancelNotifications",
            "cancelAllNotifications",
            "setNotificationsShown",
            "snoozeNotification",
        )
    private val NOTIFICATION_FIELDS = setOf("actions", "contentIntent", "deleteIntent", "fullScreenIntent")
    private val EXTENDER_ACTIONS = setOf("getActions", "addAction", "addActions", "clearActions")
    private val BUBBLE_INTENTS = setOf("getIntent", "getDeleteIntent")

    /** Classes (and their nested classes) any reference to is banned. */
    private val BANNED_TYPES =
        listOf(
            "$NOTIFICATION\$Action",
            "$COMPAT\$Action",
            "android/app/RemoteInput",
            "androidx/core/app/RemoteInput",
            "$NOTIFICATION\$CarExtender\$UnreadConversation",
            "$COMPAT\$CarExtender\$UnreadConversation",
        )

    /** Member rules: owner, then whether a member name of it is banned. */
    private val BANNED_MEMBERS: List<Pair<String, (String) -> Boolean>> =
        listOf(
            NOTIFICATION to { n: String -> n in NOTIFICATION_FIELDS },
            COMPAT to { n: String -> n.startsWith("getAction") || n == "getInvisibleActions" },
            "$NOTIFICATION\$WearableExtender" to { n: String -> n in EXTENDER_ACTIONS },
            "$COMPAT\$WearableExtender" to { n: String -> n in EXTENDER_ACTIONS },
            "$NOTIFICATION\$BubbleMetadata" to { n: String -> n in BUBBLE_INTENTS },
            "$COMPAT\$BubbleMetadata" to { n: String -> n in BUBBLE_INTENTS },
            "android/app/PendingIntent" to { n: String -> n.startsWith("send") },
            "androidx/core/app/PendingIntentCompat" to { n: String -> n.startsWith("send") },
        )

    /** Banned class names for the string-constant check, in `.` form; `/` and `$`-as-`.` forms are derived. */
    private val BANNED_CLASS_NAMES =
        BANNED_TYPES.map { it.replace('/', '.') } +
            listOf(
                "android.app.PendingIntent",
                "androidx.core.app.PendingIntentCompat",
                "android.app.Notification\$BubbleMetadata",
                "android.app.Notification\$WearableExtender",
                "androidx.core.app.NotificationCompat\$WearableExtender",
            )

    /** Banned member names for the string-constant check (the generic `send` and `actions`: bytecode check only). */
    val BANNED_MEMBER_NAMES: Set<String> =
        LISTENER_MEMBERS + setOf("contentIntent", "deleteIntent", "fullScreenIntent") +
            setOf("getAction", "getActionCount", "getActions", "getInvisibleActions", "addAction", "clearActions") +
            setOf("getDeleteIntent", "getRemoteInputs", "getResultsFromIntent", "addResultsToIntent") +
            setOf("getReplyPendingIntent", "getReadPendingIntent", "getRemoteInput")

    /** Every banned class name in its `.`, `/` and `$`-as-`.` forms. */
    val BANNED_NAME_FORMS: Set<String> =
        BANNED_CLASS_NAMES.flatMap { listOf(it, it.replace('.', '/'), it.replace('$', '.')) }.toSet()

    /** The members of the listener API, the post and the notification that `:notifications` may read (E2). */
    private val READABLE =
        mapOf(
            SBN to setOf("getKey", "getPackageName", "getPostTime", "getNotification"),
            NOTIFICATION to
                setOf("flags", "visibility", "extras", "category", "getGroup", "getChannelId") +
                setOf("EXTRA_TITLE", "EXTRA_TEXT", "EXTRA_BIG_TEXT", "EXTRA_CONVERSATION_TITLE", "EXTRA_MESSAGES") +
                setOf("FLAG_GROUP_SUMMARY", "FLAG_ONGOING_EVENT", "FLAG_FOREGROUND_SERVICE", "FLAG_LOCAL_ONLY") +
                setOf("VISIBILITY_SECRET"),
        )

    /** Owners that would put content on disk, in a preference, a database, a backup, the log or the network. */
    private val STORAGE_OWNERS =
        listOf(
            "java/io/File",
            "java/io/RandomAccessFile",
            "java/io/ObjectOutputStream",
            "java/nio/file/",
            "java/nio/channels/",
            "java/net/",
            "android/content/SharedPreferences",
            "android/content/ContentResolver",
            "android/content/ContentProvider",
            "android/database/",
            "android/app/backup/",
            "android/os/ParcelFileDescriptor",
            "android/util/Log",
            "okhttp3/",
        )

    /** N-H1 calls, field reads and type references in [classes] (listener subclasses included as owners). */
    fun acting(classes: List<ClassRefs>): List<String> {
        val listeners = listenerTypes(classes)
        return classes.flatMap { c ->
            val members =
                c.members.filter { m -> banned(m) || (m.owner in listeners && m.name in LISTENER_MEMBERS) }
            members.map { "${c.name} uses ${it.owner}.${it.name}" } + bannedTypes(c).map { "${c.name} refers to $it" }
        }
    }

    /** String constants of [classes] equal to a banned class or member name (reflection). */
    fun constants(classes: List<ClassRefs>): List<String> =
        classes.flatMap { c ->
            c.strings.filter { it in BANNED_NAME_FORMS || it in BANNED_MEMBER_NAMES }.map { "${c.name} holds \"$it\"" }
        }

    /** E2: references of [classes] to a post or notification member outside [READABLE], or to a nested class. */
    fun unlistedReads(classes: List<ClassRefs>): List<String> =
        classes.flatMap { c ->
            val members = c.members.filter { m -> m.owner in READABLE && m.name !in READABLE.getValue(m.owner) }
            val nested = c.classes.filter { it.startsWith("$NOTIFICATION\$") }
            members.map { "${c.name} reads ${it.owner}.${it.name}" } + nested.map { "${c.name} refers to $it" }
        }

    /** RAM only: references of [classes] to a file, preference, database, backup, log or network owner. */
    fun storage(classes: List<ClassRefs>): List<String> =
        classes.flatMap { c ->
            (c.classes + c.members.map { it.owner })
                .filter { owner -> STORAGE_OWNERS.any { owner.startsWith(it) } }
                .distinct()
                .map { "${c.name} refers to $it" }
        }

    private fun banned(m: MemberRef): Boolean =
        BANNED_MEMBERS.any { (owner, name) -> m.owner == owner && name(m.name) } ||
            (m.owner == LISTENER_API && m.name in LISTENER_MEMBERS) || BANNED_TYPES.any { inType(m.owner, it) }

    private fun bannedTypes(c: ClassRefs): List<String> =
        BANNED_TYPES.filter { type ->
            c.classes.any { inType(it, type) } || c.utf8.any { "L$type;" in it || "L$type\$" in it }
        }

    private fun inType(
        name: String,
        type: String,
    ): Boolean = name == type || name.startsWith("$type\$") || name.trimStart('[').removePrefix("L") == "$type;"

    /** The listener API and every class of [classes] whose super chain reaches it. */
    private fun listenerTypes(classes: List<ClassRefs>): Set<String> {
        val supers = classes.associate { it.name to it.superName }
        val found = mutableSetOf(LISTENER_API)
        var grew = true
        while (grew) {
            val more = supers.filter { (name, sup) -> name !in found && sup in found }.keys
            grew = found.addAll(more)
        }
        return found
    }
}
