package app.platform.client.core.database.security

import android.content.Context
import java.io.File

/**
 * Legacy entry point preserved strictly as a forwarding facade to [UnifiedDatabaseKeyManager].
 *
 * Retained only so older callers remain source-compatible while all SQLCipher key custody,
 * StrongBox + User-Auth binding, and anti-tamper reset logic run through one canonical implementation.
 */
@Deprecated(
    message = "Use UnifiedDatabaseKeyManager directly",
    replaceWith = ReplaceWith(
        "UnifiedDatabaseKeyManager",
        "app.platform.client.core.database.security.UnifiedDatabaseKeyManager"
    )
)
object DatabaseKeyManager {

    @Synchronized
    fun getOrCreatePassphrase(context: Context): ByteArray =
        UnifiedDatabaseKeyManager.getOrCreatePassphrase(context)

    @Synchronized
    fun autoResetDatabase(baseDir: File, reason: String) {
        UnifiedDatabaseKeyManager.autoResetDatabase(baseDir, reason)
    }
}
