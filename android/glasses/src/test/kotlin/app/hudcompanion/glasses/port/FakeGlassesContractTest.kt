// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.port

/** The contract against [FakeGlasses]. */
class FakeGlassesContractTest : GlassesPortContract() {
    private val fake = FakeGlasses(clock = { 1L })
    override val port: GlassesPort = fake

    override fun linkUp() = fake.linkUp()

    override fun linkDown() = fake.linkDown()

    override fun driverBattery(
        level: Int,
        charging: Boolean,
    ) = fake.emit(EventMapping.battery(level, charging))

    override fun driverTouch(
        gesture: String,
        source: Int?,
    ) {
        EventMapping.gesture(gesture, source)?.let(fake::emit)
    }
}
