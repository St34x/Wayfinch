// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

import app.hudcompanion.hermeslink.link.LinkFault
import app.hudcompanion.hermeslink.link.state.LinkState
import app.hudcompanion.hermeslink.link.tls.RefuseReason
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T1.381a: the keys of every Hermes row (`20-flows-link.md` section 3 lines, `10-phone-screens.md` section 7 card
 * words) and rule L9: no raw close code, status or enum name of the link in any key.
 */
class LinkRowKeysTest {
    @Test
    fun `every row carries the spec's id, card word and lines`() {
        val table =
            mapOf(
                LinkRowState.UP to listOf("HR-up", "app_home_link_connected", "app_link_row_connected", null),
                LinkRowState.CONNECTING to
                    listOf("HR-connecting", "app_home_link_connecting", "app_link_row_connecting", null),
                LinkRowState.NO_NETWORK to
                    listOf("HR-no-network", NOT_CONNECTED, "app_link_row_no_network", WAITS_NETWORK),
                LinkRowState.PORTAL to listOf("HR-portal", NOT_CONNECTED, "app_link_row_portal", WAITS_NETWORK),
                LinkRowState.DNS to listOf("HR-dns", NOT_CONNECTED, "app_link_row_dns", NEXT_TRY),
                LinkRowState.UNREACHABLE to
                    listOf("HR-unreachable", NOT_CONNECTED, "app_link_row_unreachable", NEXT_TRY),
                LinkRowState.BUSY to listOf("HR-busy", NOT_CONNECTED, "app_link_row_busy", NEXT_TRY),
                LinkRowState.UNVERIFIED to
                    listOf("HR-unverified", NOT_CONNECTED, "app_link_row_unverified", NEXT_TRY),
                LinkRowState.ELSEWHERE to
                    listOf("HR-elsewhere", "app_home_link_not_connected", "app_link_row_elsewhere", NEXT_TRY),
                LinkRowState.REFUSED to
                    listOf(
                        "HR-refused",
                        "app_home_link_not_accepted",
                        "app_link_row_refused",
                        "app_link_row_tap_retry",
                    ),
                LinkRowState.UPDATE to listOf("HR-update", "app_home_link_not_connected", "app_link_row_update", null),
                LinkRowState.FAULT to listOf("HR-fault", "app_home_link_not_connected", "app_link_row_fault", null),
                LinkRowState.STOPPED to listOf("HR-stopped", "app_home_link_off", "app_link_row_off", null),
                LinkRowState.NOT_RUNNING to
                    listOf("HR-not-running", "app_home_link_stopped", "app_link_row_stopped", null),
                LinkRowState.NOT_ENROLLED to
                    listOf("HR-not-enrolled", "app_home_link_not_connected", "app_link_switch_needs_enrolment", null),
            )
        assertEquals(LinkRowState.entries.toSet(), table.keys)
        table.forEach { (row, keys) -> assertEquals(keys, listOf(row.id, row.word, row.line1, row.line2), "$row") }
    }

    @Test
    fun `no key holds a digit, a close code or an enum name of the link`() {
        val raw = (LinkState.entries + RefuseReason.entries + LinkFault.entries).map { it.name.lowercase() }
        LinkRowState.entries.forEach { row ->
            assertTrue(Regex("HR-[a-z-]+").matches(row.id), row.id)
            row.keys().forEach { key ->
                assertTrue(Regex("app_[a-z_]+").matches(key), "$row: $key")
                raw.forEach { name -> assertFalse(key.contains(name), "$row: $key holds $name") }
            }
        }
        assertEquals(
            LinkRowState.entries.size,
            LinkRowState.entries
                .map { it.id }
                .toSet()
                .size,
        )
    }

    @Test
    fun `only the connecting row says connecting`() {
        LinkRowState.entries.filter { row -> row.keys().any { it.contains("connecting") } }.also {
            assertEquals(listOf(LinkRowState.CONNECTING), it)
        }
    }

    private fun LinkRowState.keys() = listOfNotNull(word, line1, line2)

    private companion object {
        const val NEXT_TRY = "app_link_row_next_try"
        const val NOT_CONNECTED = "app_home_link_not_connected"
        const val WAITS_NETWORK = "app_link_row_waits_network"
    }
}
