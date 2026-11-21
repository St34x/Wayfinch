// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.ui

/**
 * Debug and prototype builds only (SEC T1.382a S-2): the class a [Route.HOME] opens instead of the build's
 * `router_home_screen`, so a debug-variant device test can walk the release configuration (the shell). Nothing in an
 * intent reaches it. The release source set has the same object with a constant null and no setter.
 */
internal object RouterTestHome {
    @Volatile
    var name: String? = null
}
