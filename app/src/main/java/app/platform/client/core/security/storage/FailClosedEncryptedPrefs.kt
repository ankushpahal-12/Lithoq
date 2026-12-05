package app.platform.client.core.security.storage

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File

/**
 * Fail-closed helper for hardware-backed [EncryptedSharedPreferences].
 *
 * Never falls back to unencrypted [Context.getSharedPreferences]. If KeyStore rotation or
 * restore artifacts leave undecryptable ciphertext on disk, the corrupted preferences file
 * is deleted once and re-created encrypted; if encrypted initialization still fails, a
 * [SecurityException] is thrown so sensitive material is never written in plaintext XML.
 */
object FailClosedEncryptedPrefs {
    private const val TAG = "FailClosedPrefs"

    internal interface Provider {
        fun create(context: Context, fileName: String): SharedPreferences
        fun purgeCorruptFile(context: Context, fileName: String): Boolean
    }

    private val defaultProvider = object : Provider {
        override fun create(context: Context, fileName: String): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                fileName,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        override fun purgeCorruptFile(context: Context, fileName: String): Boolean {
            var purged = false
            try {
                purged = context.deleteSharedPreferences(fileName)
            } catch (_: Throwable) {
                // Fallback to direct file deletion below if platform call throws.
            }
            val dataDir = context.dataDir ?: context.filesDir?.parentFile
            if (dataDir != null) {
                val xmlFile = File(File(dataDir, "shared_prefs"), "$fileName.xml")
                if (xmlFile.exists() && xmlFile.delete()) {
                    purged = true
                }
            }
            return purged
        }
    }

    @Volatile
    internal var providerOverride: Provider? = null

    fun open(context: Context, fileName: String): SharedPreferences {
        require(fileName.isNotBlank()) { "EncryptedSharedPreferences file name must not be blank" }
        val appCtx = context.applicationContext ?: context
        val activeProvider = providerOverride ?: defaultProvider
        return try {
            activeProvider.create(appCtx, fileName)
        } catch (firstError: Exception) {
            logWarning("EncryptedSharedPreferences failed for '$fileName'; purging stale ciphertexts", firstError)
            try {
                activeProvider.purgeCorruptFile(appCtx, fileName)
            } catch (purgeError: Exception) {
                firstError.addSuppressed(purgeError)
            }
            try {
                activeProvider.create(appCtx, fileName)
            } catch (secondError: Exception) {
                secondError.addSuppressed(firstError)
                throw SecurityException(
                    "Fail-closed: unable to open hardware-encrypted SharedPreferences '$fileName'",
                    secondError
                )
            }
        }
    }

    private fun logWarning(message: String, error: Throwable) {
        try {
            Log.w(TAG, "$message (${error.javaClass.simpleName})")
        } catch (_: Throwable) {
            // Safe no-op in unmocked local JVM unit tests.
        }
    }
}
