// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.g2driver

/**
 * Whole-file rules of the `G2.kt` structure tests (review T1.315 r3 R3-S1 and r4 SF1/SF2, security gates r3 S1 and
 * r4 S1/S2). What they check, and nothing more:
 * - [strayUses]: in each member that calls `sendManager.buildPackets` (the 12 `sendToGlasses` callers, the file loop,
 *   the notification loop) the names `packets`, `packet` and `targetChar` occur only in the uses listed in [ALLOWED]:
 *   bind, loop, pass to `sendToGlasses` and write.
 * - [characteristicUses]: in the same members the write characteristics (`rightWriteChar`, `leftWriteChar`,
 *   `rightFileWriteChar`, `leftFileWriteChar`) occur only in a `val targetChar = <name> ?:` binding or a
 *   `<name> != null` test, and `.value` only as `targetChar.value = packet` (no continued line) or as a
 *   `ServiceID.<NAME>.value` constant.
 * - [shadowing] and [aliases]: no main source of the module declares an extension (`fun`, `val`, `var`, any receiver
 *   spelling, backticks stripped) whose name is a word of a pinned write body, and none has a `typealias` or an
 *   `import ... as`, so a call there (`packets.indices`) resolves to the standard library.
 *
 * Not covered: a change in a member that does not call `buildPackets`, and the transport's own builder
 * (`EvenBLETransport.buildPackets`).
 */
internal object PacketUses {
    private val ALLOWED =
        Regex(
            """val packets =\s*sendManager\.buildPackets\(|sendToGlasses\(packets(?=[,)])|""" +
                """for \(packet in packets\) \{|targetChar\.value = packet\n(?!\s*[.?])|val targetChar =|""" +
                """\.writeCharacteristic\(targetChar\)|""" +
                """targetChar\.writeType = BluetoothGattCharacteristic\.WRITE_TYPE_NO_RESPONSE\n""",
        )
    private val NAMES = Regex("""\b(?:packets?|targetChar)\b""")
    private const val WRITE_CHAR = """\b(?:right|left)(?:File)?WriteChar\b"""
    private val CHAR_ALLOWED =
        Regex(
            """val targetChar = $WRITE_CHAR \?:|$WRITE_CHAR != null\b|""" +
                """targetChar\.value = packet\n(?!\s*[.?])|\bServiceID\.[A-Z][A-Z0-9_]*\.value\b""",
        )
    private val CHAR_NAMES = Regex("""$WRITE_CHAR|\.value\b""")
    private val DECLARATION = Regex("""\b(?:fun|val|var)\b""")
    private val NAME = Regex("""^\s*(`[^`\n]+`|\w+)""")
    private val ALIAS = Regex("""\btypealias\b|^\s*import\s+[\w.`]+\s+as\b""", RegexOption.MULTILINE)
    private val WORD = Regex("""\b[a-z]\w*\b""")

    /** The uses left in [member] once the allowed ones are taken out: empty when it only binds, loops and writes. */
    fun strayUses(member: String): List<String> =
        ALLOWED.replace(member, "").let { rest -> NAMES.findAll(rest).map { it.value }.toList() }

    /** Write-characteristic names and `.value` uses left in [member] once the binding and the one write are out. */
    fun characteristicUses(member: String): List<String> =
        CHAR_ALLOWED.replace(member, "").let { rest -> CHAR_NAMES.findAll(rest).map { it.value }.toList() }

    /** Extension names declared in the comment-free [sources] that are also a word of a [pinned] body. */
    fun shadowing(
        sources: Collection<String>,
        pinned: Collection<String>,
    ): Set<String> {
        val words = pinned.flatMap { body -> WORD.findAll(body).map { it.value } }.toSet()
        return sources.flatMap { extensionNames(it) }.filter { it in words }.toSet()
    }

    /** Every `typealias` and `import ... as` of the comment-free [sources]. */
    fun aliases(sources: Collection<String>): List<String> =
        sources.flatMap { text -> ALIAS.findAll(text).map { it.value.trim() } }

    /** The name after the receiver of each `fun`/`val`/`var` extension declared in [text], backticks stripped. */
    fun extensionNames(text: String): List<String> =
        DECLARATION.findAll(text).mapNotNull { extensionName(text, it.range.last + 1) }.toList()

    /**
     * The identifier after the last `.` outside brackets in the declaration head that starts at [from], or null when
     * the head has none (no receiver). The head ends at `=`, `:`, `{` or a line end outside brackets, or at the `(`
     * that opens the parameters; so a receiver in parentheses, with generics, a typealias or a package is all read.
     */
    private fun extensionName(
        text: String,
        from: Int,
    ): String? {
        var depth = 0
        var dot = -1
        var at = from
        while (at < text.length && !(depth == 0 && endsHead(text, at))) {
            if (depth == 0 && text[at] == '.') dot = at
            depth = maxOf(0, depth + nesting(text, at))
            at++
        }
        val name = if (dot < 0) null else NAME.find(text.substring(dot + 1, at))
        return name?.let { it.groupValues[1].trim('`') }
    }

    private fun endsHead(
        text: String,
        at: Int,
    ): Boolean {
        val ch = text[at]
        val opensParameters = ch == '(' && at > 0 && (text[at - 1].isLetterOrDigit() || text[at - 1] in "_`")
        return ch in "=:{\n" || opensParameters
    }

    private fun nesting(
        text: String,
        at: Int,
    ): Int =
        when (text[at]) {
            '(', '<' -> 1
            ')' -> -1
            '>' -> if (at > 0 && text[at - 1] == '-') 0 else -1
            else -> 0
        }
}
