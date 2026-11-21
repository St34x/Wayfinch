// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.state

/**
 * The process's one [GlassesMirrorHolder] (GS-4): the Home mirror and the debug diagnostics read it, the glasses
 * controller feeds it (GS-3, not wired yet: until then every field is UNKNOWN and the Home copy is grey).
 */
internal object GlassesMirrorProcess {
    val holder: GlassesMirrorHolder = GlassesMirrorHolder()
}
