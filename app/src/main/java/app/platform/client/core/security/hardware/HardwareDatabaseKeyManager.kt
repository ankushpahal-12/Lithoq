package app.platform.client.core.security.hardware

import android.content.Context
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.antiforensic.SecureZeroizer

/**
 * Legacy wrapper preserved strictly as a forwarding facade to [UnifiedDatabaseKeyManager].
 *
 * Eliminates split custody (`sovereign_sqlcipher_master_key` vs `lithoq_sqlcipher_master_key_v1`)
 * so every database consumer shares one canonical StrongBox/TEE User-Auth-bound master key.
 */
@Deprecated(
    message = "Use UnifiedDatabaseKeyManager directly",
    replaceWith = ReplaceWith(
        "UnifiedDatabaseKeyManager",
        "app.platform.client.core.database.security.UnifiedDatabaseKeyManager"
    )
)
class HardwareDatabaseKeyManager(
    @Suppress("UNUSED_PARAMETER")
    private val masterKeyAlias: String = DEFAULT_MASTER_KEY_ALIAS,
    @Suppress("UNUSED_PARAMETER")
    private val requireUserAuth: Boolean = true,
    @Suppress("UNUSED_PARAMETER")
    private val authValiditySeconds: Int = UnifiedDatabaseKeyManager.AUTH_VALIDITY_SECONDS
) {

    companion object {
        const val DEFAULT_MASTER_KEY_ALIAS = UnifiedDatabaseKeyManager.KEY_ALIAS

        /** Overwrites any sensitive byte array in memory via [SecureZeroizer]. */
        fun zeroize(bytes: ByteArray?) {
            SecureZeroizer.wipe(bytes)
        }
    }

    fun <T> withDatabasePassphrase(context: Context, block: (ByteArray) -> T): T =
        UnifiedDatabaseKeyManager.withPassphrase(context, block)

    @Synchronized
    fun getOrCreateDatabasePassphrase(context: Context): ByteArray =
        UnifiedDatabaseKeyManager.getOrCreatePassphrase(context)

    @Synchronized
    fun purgeMasterKey(context: Context) {
        UnifiedDatabaseKeyManager.purgeMasterKey(context)
    }
}
