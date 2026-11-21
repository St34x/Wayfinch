// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.moduleapi

/** [text] with every character outside printable ASCII written as `\uXXXX`, so a table row name shows what it tests. */
internal fun visible(text: String): String =
    text.map { if (it.code in 0x20..0x7E) it.toString() else "\\u%04x".format(it.code) }.joinToString("")
