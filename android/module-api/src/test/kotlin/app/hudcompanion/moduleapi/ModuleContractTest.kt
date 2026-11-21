// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

import app.hudcompanion.moduleapi.glance.GlancePort
import app.hudcompanion.moduleapi.glance.GlanceValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

private object FixedCanvas : RegionCanvas {
    override val region: Region = Region.FACE

    override fun show(text: String) = Unit

    override fun clear() = Unit
}

private object FixedRegions : RegionsPort {
    override fun canvas(region: Region): RegionCanvas = FixedCanvas
}

private object FixedInput : InputPort {
    override fun listen(listener: InputListener) = listener.onInput("tap")
}

private object FixedData : DataPort {
    override fun read(id: String): String? = "data:$id"
}

private object RefusingHttp : HttpPort {
    override fun get(
        host: String,
        path: String,
    ): HttpResponse = throw HostRefusedException(host)
}

private object FixedServer : ServerPort {
    override fun send(message: String) = Unit

    override fun onMessage(handler: (String) -> Unit) = handler("hello")
}

private object FixedSettings : SettingsPort {
    override fun get(key: String): String? = "setting:$key"

    override fun set(
        key: String,
        value: String,
    ) = Unit
}

private object FixedScheduler : SchedulerPort {
    override fun schedule(tick: () -> Unit) = tick()
}

private object FixedStrings : StringsPort {
    override fun get(key: String): String = "text:$key"
}

private object IgnoringGlances : GlancePort {
    override fun publish(
        kind: String,
        value: GlanceValue?,
    ) = Unit
}

/** A context whose ports answer with fixed text; enough to prove a module sees every port the contract names. */
private class FixedContext : ModuleContext {
    override val regions: RegionsPort = FixedRegions
    override val input: InputPort = FixedInput
    override val data: DataPort = FixedData
    override val http: HttpPort = RefusingHttp
    override val server: ServerPort = FixedServer
    override val settings: SettingsPort = FixedSettings
    override val scheduler: SchedulerPort = FixedScheduler
    override val strings: StringsPort = FixedStrings
    override val glances: GlancePort = IgnoringGlances
}

private class RecordingModule : Module {
    override val manifest: ModuleManifest = VALID
    val seen = mutableListOf<String>()
    var started: ModuleContext? = null

    override fun start(ctx: ModuleContext) {
        started = ctx
        val canvas = ctx.regions.canvas(Region.FACE)
        ctx.input.listen { seen += "input:$it" }
        ctx.server.onMessage { seen += "server:$it" }
        ctx.scheduler.schedule { seen += "tick" }
        seen += ctx.data.read("clock").orEmpty()
        seen += ctx.settings.get("units").orEmpty()
        seen += ctx.strings.get(manifest.nameKey)
        seen += canvas.region.name
    }

    override fun stop() = Unit
}

class ModuleContractTest {
    @Test
    fun `a module gets the context in start and reaches the eight ports`() {
        val ctx = FixedContext()
        val module = RecordingModule()
        module.start(ctx)
        assertSame(ctx, module.started)
        val expected =
            listOf(
                "input:tap",
                "server:hello",
                "tick",
                "data:clock",
                "setting:units",
                "text:module_weather_name",
                "FACE",
            )
        assertEquals(expected, module.seen)
    }
}
