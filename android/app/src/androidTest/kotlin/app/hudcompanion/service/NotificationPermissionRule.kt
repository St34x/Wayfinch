// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.service

import android.app.Activity
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.util.concurrent.atomic.AtomicInteger

/** A stand-in for the system's notification permission: the state is [held], every ask is only counted. */
class FakeNotificationPermission(
    @Volatile var held: Boolean = false,
) : NotificationPermission {
    val asks = AtomicInteger()

    override fun granted(context: Context): Boolean = held

    override fun request(
        activity: Activity,
        code: Int,
    ) {
        asks.incrementAndGet()
    }
}

/**
 * Isolation for a row that reaches an enrolment success screen or the Settings -> Link page (T1.345): the permission is
 * [fake] for the row and the platform again afterwards, and the page's "asked once" flag is reset around the row, so no
 * row raises the system dialog (a dialog left on top blocks the next row's launch) and none leaks state to the next.
 */
class NotificationPermissionRule(
    val fake: FakeNotificationPermission = FakeNotificationPermission(),
) : TestRule {
    override fun apply(
        base: Statement,
        description: Description,
    ): Statement =
        object : Statement() {
            override fun evaluate() {
                val target = InstrumentationRegistry.getInstrumentation().targetContext
                LinkWish(target).notificationAsked = false
                NotificationPermission.test = fake
                try {
                    base.evaluate()
                } finally {
                    NotificationPermission.test = null
                    LinkWish(target).notificationAsked = false
                }
            }
        }
}
