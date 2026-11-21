// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.weather

/**
 * The registration of the place updates as a lease (WEATHER-PHONE, security review I-6): [start] takes it once with
 * [acquire] (true = the platform accepted the registration), [stop] gives it back once with [release]; a second
 * [start] while it is held, or a second [stop] while it is not, does nothing. [CoarseLocator] binds the two to
 * `requestLocationUpdates` and `removeUpdates`, so the app is a location user only while its screen is on.
 */
internal class UpdatesLease(
    private val acquire: () -> Boolean,
    private val release: () -> Unit,
) {
    private var held = false

    /** True while the registration is in place. */
    @get:Synchronized
    val active: Boolean
        get() = held

    /** Takes the lease unless it is held; true when it is held afterwards. */
    @Synchronized
    fun start(): Boolean {
        if (!held) held = acquire()
        return held
    }

    /** Gives the lease back when it is held. */
    @Synchronized
    fun stop() {
        if (!held) return
        held = false
        release()
    }
}
