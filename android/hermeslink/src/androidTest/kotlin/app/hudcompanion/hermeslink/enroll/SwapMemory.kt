// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.enroll

import app.hudcompanion.hermeslink.identity.Token
import app.hudcompanion.hermeslink.identity.TrustLoad

/** T1.376a: in-memory staged records for the instrumented rows that build [EnrolStores] themselves. */
internal class MemoryStaged : StagedRecords {
    private var held: Staged.Present? = null

    override fun save(
        token: Token,
        trust: TrustLoad.Trusted,
    ): Boolean {
        held = Staged.Present(token, trust)
        return true
    }

    override fun load(): Staged = held ?: Staged.Absent

    override fun wipe(): Boolean {
        held = null
        return true
    }
}

/** T1.376a: an in-memory swap record for the same rows. */
internal class MemorySwapRecord : SwapRecord {
    private var held: SwapCommit? = null

    override fun write(commit: SwapCommit): Boolean {
        held = commit
        return true
    }

    override fun read(): SwapCommit? = held

    override fun clear(): Boolean {
        held = null
        return true
    }
}
