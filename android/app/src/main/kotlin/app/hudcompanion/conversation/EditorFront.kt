// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.conversation

/**
 * Whether the message editor (the full-screen layer of the chat composer, COMPOSER-EXPAND) is open. The chat list is
 * under it and cannot be seen, so [ReplyNotifier] counts the app as not in front while it is open: an answer that
 * arrives then still raises the system notification (operator 2026-11-22 13:13, question 4). One process-wide flag,
 * set by the page that owns the editor and read by the notifier; it holds no text and is never stored.
 */
internal object EditorFront {
    /** True from the moment the editor opens until it closes (collapse, Back, Send, revoke, rebuild). */
    @Volatile
    var open: Boolean = false

    /** [visible] (an activity of the app is visible) as the notifier reads it: false while the editor is open. */
    fun front(visible: Boolean): Boolean = visible && !open
}
