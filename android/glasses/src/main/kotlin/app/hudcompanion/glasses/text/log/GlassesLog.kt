// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.glasses.text.log

/** The log port of `:glasses`: one line per call, already masked. The app logger implements it. */
public fun interface GlassesLog {
    public fun line(text: String)
}

/**
 * The only way `:glasses` logs: every line is masked ([LogMask]) before [port] sees it, and a port that throws loses
 * that line only (the driver and the frame gate go on).
 */
internal class MaskingLog(
    private val port: GlassesLog,
) {
    @Suppress("TooGenericExceptionCaught") // a log line is never worth a failed connect or frame; VM errors go on
    fun line(text: String) {
        try {
            port.line(LogMask.mask(text))
        } catch (e: VirtualMachineError) {
            throw e
        } catch (_: Throwable) {
            // the line is lost, the caller goes on
        }
    }
}

/**
 * Masking rules for driver lines and our own. A run of hex bytes (7 or more joined by `:` or `-`, or 8 or more with
 * any separator the driver prints) is replaced first, then a Bluetooth address: six bytes joined by `:`, `-` or a
 * space, or 12 hex digits without separators (a 12-digit number is masked too), anywhere in a line. A driver line
 * (`G2: label: detail`) keeps its label and loses everything after it: the driver puts names, addresses, serials and
 * exception messages there. The cut is the first colon after `G2: ` in the original line; a colon inside an address
 * or a hex run moves the cut to the end of that run (no cut when the run ends the line). Last, a labelled serial
 * (`SN:`, `serial=`, `device_name to`) and the serial after an arm marker (`_L_`, `_R_`) are replaced. Three driver
 * lines stay whole: `G2: Charging: true|false`, `G2: Authentication response: L|R secAuth=true|false|?` and `G2: Scan
 * failed with error code: <int>`. The case line (`glasses: case ...`, small numbers and flags) passes as is.
 */
internal object LogMask {
    private const val DRIVER = "G2: "

    /** Longer lines are cut first: the hex-run pattern recurses once per byte, so a long run overflowed the stack. */
    const val MAX_LINE = 1000
    private const val CUT_TAIL = "0123456789abcdefABCDEF:-, "
    private val ADDRESS =
        Regex(
            """(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}|(?<![0-9A-Za-z])(?:(?:[0-9A-Fa-f]{2} ){5}[0-9A-Fa-f]{2}|""" +
                """[0-9A-Fa-f]{12})(?![0-9A-Za-z])""",
        )
    private val HEX_RUN =
        Regex(
            """(?<![0-9A-Za-z])(?:[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){6,}|""" +
                """(?:[0-9A-Fa-f]{2}[ :,-]?){7}[0-9A-Fa-f]{2}(?:[ :,-]?[0-9A-Fa-f]{2})*)""",
        )
    private val SERIAL_FIELD =
        Regex(
            """(\b(?:sn|serial(?:number)?)\s*[:=]\s*|device_name(?:\s+to\s+|\s*[:=]\s*))[^\s,;)\]]+""",
            RegexOption.IGNORE_CASE,
        )
    private val ARM_SERIAL = Regex("""(_[LR]_)[A-Za-z0-9]+""")

    /**
     * The driver lines kept whole (spec B-75: status codes kept): each is a fixed label and one value that holds no
     * name, address, serial or text; cut to `<masked>` the export could not tell the values apart. The glasses'
     * charging flag (settings field 13, `G2.kt` `parseDeviceRequestResponse`, a bare boolean); the per-arm auth answer
     * (`G2.kt` AUTHENTICATION reply: arm `L`/`R`, `secAuth` true/false/`?`); the scan error code (an `Int`, so at most
     * 10 digits: a 12-digit number stays masked as an address). Any other text on such a line cuts it as before.
     */
    private val KEPT_DRIVER_LINES =
        listOf(
            Regex("""G2: Charging: (?:true|false)"""),
            Regex("""G2: Authentication response: [LR] secAuth=(?:true|false|\?)"""),
            Regex("""G2: Scan failed with error code: -?\d{1,10}"""),
        )

    fun mask(raw: String): String {
        val line = cap(raw)
        if (KEPT_DRIVER_LINES.any { it.matches(line) }) return line
        val cut = if (line.startsWith(DRIVER)) cutAt(line) else -1
        val kept = if (cut < 0) values(line) else values(line.substring(0, cut)) + ": <masked>"
        return kept
            .replace(SERIAL_FIELD) { it.groupValues[1] + "<serial>" }
            .replace(ARM_SERIAL) { it.groupValues[1] + "<serial>" }
    }

    /**
     * For our own widget lines that carry a whole frame payload as hex (spec widget-v1 section 8, operator order: not
     * masked): no hex-run rule, no driver-label cut, no length cap; addresses (B-75) and serials are still masked.
     */
    fun keepHex(raw: String): String =
        raw
            .replace(ADDRESS, "<address>")
            .replace(SERIAL_FIELD) { it.groupValues[1] + "<serial>" }
            .replace(ARM_SERIAL) { it.groupValues[1] + "<serial>" }

    /** At most [MAX_LINE] characters; hex digits and separators at the cut go too, so no part of an address stays. */
    private fun cap(line: String): String =
        if (line.length <= MAX_LINE) line else line.take(MAX_LINE).trimEnd { it in CUT_TAIL } + " <cut>"

    private fun values(text: String): String = text.replace(HEX_RUN, "<hex>").replace(ADDRESS, "<address>")

    /** Where a driver line is cut, in the original [line]; -1 = no cut. */
    private fun cutAt(line: String): Int {
        val colon = line.indexOf(':', DRIVER.length)
        if (colon < 0) return -1
        val run = sequenceOf(HEX_RUN, ADDRESS).flatMap { it.findAll(line) }.firstOrNull { colon in it.range }
        val cut = run?.let { it.range.last + 1 } ?: colon
        return if (cut < line.length) cut else -1
    }
}
