// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.BrokerIds
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.VALID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeModuleHostTest {
    private val host = FakeModuleHost(VALID.copy(regions = listOf(Region.FACE, Region.SYSTEM)))

    @Test
    fun `the context hands out the fakes of the host`() {
        assertSame(host.regions, host.context.regions)
        assertSame(host.input, host.context.input)
        assertSame(host.data, host.context.data)
        assertSame(host.http, host.context.http)
        assertSame(host.server, host.context.server)
        assertSame(host.settings, host.context.settings)
        assertSame(host.scheduler, host.context.scheduler)
        assertSame(host.strings, host.context.strings)
        assertSame(host.glances, host.context.glances)
    }

    @Test
    fun `a declared region gives one canvas that keeps what was shown until clear`() {
        val canvas = host.regions.canvas(Region.FACE)
        canvas.show("12:00")
        canvas.show("12:01")
        assertEquals(listOf("12:00", "12:01"), canvas.texts)
        canvas.clear()
        assertEquals(emptyList<String>(), canvas.texts)
        assertSame(canvas, host.regions.canvas(Region.FACE))
    }

    @Test
    fun `an undeclared region and the system region are refused even when the manifest lists system`() {
        val main = assertThrows(UndeclaredUseException::class.java) { host.regions.canvas(Region.MAIN) }
        assertEquals("MAIN", main.name)
        assertThrows(UndeclaredUseException::class.java) { host.regions.canvas(Region.SYSTEM) }
    }

    @Test
    fun `a broker read is answered only for a declared id`() {
        host.data.values[BrokerIds.CLOCK] = "12:00"
        assertEquals("12:00", host.data.read(BrokerIds.CLOCK))
        assertNull(host.data.read(BrokerIds.LOCATION_ROUNDED))
        assertThrows(UndeclaredUseException::class.java) { host.data.read(BrokerIds.BATTERY_PHONE) }
    }

    @Test
    fun `an input reaches the listeners only when the manifest declares it`() {
        val seen = mutableListOf<String>()
        host.input.listen { seen += it }
        assertTrue(host.input.emit("tap"))
        assertFalse(host.input.emit("double-tap"))
        assertEquals(listOf("tap"), seen)
    }

    @Test
    fun `the server port is refused without a counterpart and works with one`() {
        assertThrows(UndeclaredUseException::class.java) { host.server.send("hello") }
        assertEquals(emptyList<String>(), host.server.sent)
        val paired = FakeModuleHost(VALID.copy(serverCounterpart = VALID.id))
        val got = mutableListOf<String>()
        paired.server.onMessage { got += it }
        paired.server.send("ping")
        assertTrue(paired.server.deliver("pong"))
        assertEquals(listOf("ping"), paired.server.sent)
        assertEquals(listOf("pong"), got)
    }

    @Test
    fun `settings, scheduler and strings behave like their ports and every call is recorded`() {
        host.settings.set("units", "c")
        assertEquals("c", host.settings.get("units"))
        var ticks = 0
        host.scheduler.schedule { ticks++ }
        host.scheduler.fire()
        host.strings.catalog["hello"] = "Hallo"
        assertEquals("Hallo", host.strings.get("hello"))
        assertEquals("missing_key", host.strings.get("missing_key"))
        assertEquals(1, ticks)
        assertEquals(
            listOf(
                "settings.set units",
                "settings.get units",
                "scheduler.schedule",
                "strings.get hello",
                "strings.get missing_key",
            ),
            host.calls,
        )
    }
}
