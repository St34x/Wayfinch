// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi.fake

import app.hudcompanion.moduleapi.DataPort
import app.hudcompanion.moduleapi.InputListener
import app.hudcompanion.moduleapi.InputPort
import app.hudcompanion.moduleapi.Region
import app.hudcompanion.moduleapi.RegionCanvas
import app.hudcompanion.moduleapi.RegionsPort

/** What a fake port raises for a region, broker read or server use that the manifest does not declare. */
public class UndeclaredUseException(
    public val port: String,
    public val name: String,
) : RuntimeException("not declared: $port $name")

/** A canvas that keeps what the module showed since its last [clear]. */
public class FakeRegionCanvas(
    override val region: Region,
    private val calls: MutableList<String>,
) : RegionCanvas {
    private val shown = mutableListOf<String>()

    public val texts: List<String> get() = shown.toList()

    override fun show(text: String) {
        calls += "canvas.show $region $text"
        shown += text
    }

    override fun clear() {
        calls += "canvas.clear $region"
        shown.clear()
    }
}

/** Canvases for the declared [regions] only; [Region.SYSTEM] is refused whatever the manifest says. */
public class FakeRegionsPort(
    private val regions: List<Region>,
    private val calls: MutableList<String>,
) : RegionsPort {
    private val canvases = mutableMapOf<Region, FakeRegionCanvas>()

    override fun canvas(region: Region): FakeRegionCanvas {
        calls += "regions.canvas $region"
        if (region == Region.SYSTEM || region !in regions) throw UndeclaredUseException("regions", region.name)
        return canvases.getOrPut(region) { FakeRegionCanvas(region, calls) }
    }
}

/** Keeps the listeners; [emit] plays an input as the core would, for a declared input only. */
public class FakeInputPort(
    private val inputs: List<String>,
    private val calls: MutableList<String>,
) : InputPort {
    private val listeners = mutableListOf<InputListener>()

    override fun listen(listener: InputListener) {
        calls += "input.listen"
        listeners += listener
    }

    /** True when the input is declared and was handed to every listener. */
    public fun emit(input: String): Boolean {
        if (input !in inputs) return false
        listeners.toList().forEach { it.onInput(input) }
        return true
    }
}

/** Broker reads for the declared ids; [values] is what the fake broker holds (absent = not available). */
public class FakeDataPort(
    private val reads: List<String>,
    private val calls: MutableList<String>,
    public val values: MutableMap<String, String> = mutableMapOf(),
) : DataPort {
    override fun read(id: String): String? {
        calls += "data.read $id"
        if (id !in reads) throw UndeclaredUseException("data", id)
        return values[id]
    }
}
