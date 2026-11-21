// SPDX-License-Identifier: Apache-2.0
package app.hudcompanion.hermeslink.identity

import android.content.Context
import java.io.File

/**
 * Opens the token store and the server-trust store under the app's credential-encrypted files dir (`identity/`). A
 * device-protected context is refused: the secrets are readable only after the first unlock.
 */
public class IdentityStores(
    context: Context,
    log: IdentityLog,
) {
    init {
        require(!context.isDeviceProtectedStorage) { "identity stores need credential-encrypted storage" }
    }

    /** The directory both store files live in. */
    public val directory: File = File(context.filesDir, "identity")

    public val tokens: TokenStore = TokenStore(sealedFile("token", log))

    public val serverTrust: ServerTrustStore = ServerTrustStore(sealedFile("trust", log), log)

    private fun sealedFile(
        kind: String,
        log: IdentityLog,
    ) = SealedFile(File(directory, "$kind.bin"), KeystoreSealer("hermeslink-$kind-key"), log, kind)
}
