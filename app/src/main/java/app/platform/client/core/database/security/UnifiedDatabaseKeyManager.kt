package app.platform.client.core.database.security

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.privacy.DeviceEnvironmentGuard
import app.platform.client.core.security.tamper.TamperDetector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

internal class KeyInvalidatedException(
    message: String,
    cause: Throwable? = null
) : SecurityException(message, cause)

/**
 * Thrown when the hardware master key requires fresh user authentication
 * ([UserNotAuthenticatedException], e.g. outside the 300-second biometric /
 * device-credential validity window). Callers must trigger or await biometric /
 * device-credential authentication rather than treating this as flash tampering.
 */
class DatabaseAuthRequiredException(
    message: String,
    cause: Throwable? = null
) : SecurityException(message, cause)

/**
 * Canonical SQLCipher Passphrase Manager — single source of truth for all DB key custody.
 *
 * Unifies the former split between [DatabaseKeyManager] (`v1`) and
 * [app.platform.client.core.security.hardware.HardwareDatabaseKeyManager] (`sovereign`).
 *
 * Security pillars:
 * 1. Single canonical AndroidKeyStore alias [KEY_ALIAS] (`lithoq_db_master_key_v2`) and
 *    single sealed passphrase vault [VAULT_FILE] (`lithoq_db_key_v2.enc`).
 * 2. StrongBox + User-Authentication Binding preferred on API 28+ secure devices
 *    ([AUTH_BIOMETRIC_STRONG] | [AUTH_DEVICE_CREDENTIAL] with [AUTH_VALIDITY_SECONDS]-second
 *    validity window), falling back cleanly through:
 *      a) StrongBox + User-Auth
 *      b) TEE       + User-Auth
 *      c) StrongBox without User-Auth (devices without screen lock / user-auth unsupported)
 *      d) TEE       without User-Auth
 * 3. Non-destructive [UserNotAuthenticatedException] handling via [DatabaseAuthRequiredException]
 *    and [authenticationRequired] state flow so transient lockouts never wipe DB or legacy vaults.
 * 4. Atomic first-open migration from both legacy key stores (`v1` and `sovereign`); legacy key
 *    material is shredded ONLY after the new `v2` vault is durably written.
 * 5. Immediate RAM zeroization of all key/IV/passphrase buffers via [SecureZeroizer].
 */
object UnifiedDatabaseKeyManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    /** Current canonical key alias. */
    const val KEY_ALIAS = "lithoq_db_master_key_v2"

    /** Legacy alias used by deprecated DatabaseKeyManager. */
    internal const val LEGACY_ALIAS_V1 = "lithoq_sqlcipher_master_key_v1"

    /** Legacy alias used by deprecated HardwareDatabaseKeyManager. */
    internal const val LEGACY_ALIAS_SOVEREIGN = "sovereign_sqlcipher_master_key"

    /** Current canonical vault file in `context.filesDir`. */
    const val VAULT_FILE = "lithoq_db_key_v2.enc"

    /** Legacy vault file from DatabaseKeyManager (`context.filesDir`). */
    internal const val LEGACY_VAULT_V1 = "lithoq_db_vault.enc"

    /** Legacy vault file from HardwareDatabaseKeyManager (`context.filesDir/security/`). */
    internal const val LEGACY_VAULT_SOVEREIGN = ".sqlcipher_key_envelope"

    internal const val AUTH_VALIDITY_SECONDS = 300
    private const val PASSPHRASE_SIZE_BYTES = 32
    private const val GCM_IV_SIZE_BYTES = 12
    private const val GCM_TAG_SIZE_BITS = 128
    private const val GCM_TAG_SIZE_BYTES = GCM_TAG_SIZE_BITS / 8

    private val KNOWN_DATABASE_NAMES = listOf(
        "lithoq_sovereign_identity.db",
        "lithoq_sovereign.db"
    )

    data class KeyCustodyStatus(
        val keyAlias: String,
        val isKeyPresent: Boolean,
        val isInsideSecureHardware: Boolean,
        val isStrongBoxBacked: Boolean,
        val isUserAuthenticationRequired: Boolean
    )

    internal interface KeyCustodyBackend {
        fun isDebuggable(context: Context): Boolean
        fun isDebuggerAttached(): Boolean
        fun isDeviceSecure(context: Context): Boolean
        fun sdkInt(): Int
        fun containsAlias(alias: String): Boolean
        fun deleteAlias(alias: String)
        fun generateAesKey(alias: String, useStrongBox: Boolean, useUserAuth: Boolean)
        fun encrypt(alias: String, plaintext: ByteArray): ByteArray
        fun decrypt(alias: String, payload: ByteArray): ByteArray
        fun inspectKey(alias: String): KeyCustodyStatus
        fun filesDir(context: Context): File
    }

    private val defaultBackend = object : KeyCustodyBackend {
        private fun loadKeyStore(): KeyStore =
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

        override fun isDebuggable(context: Context): Boolean =
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        override fun isDebuggerAttached(): Boolean =
            DeviceEnvironmentGuard.isDebuggerOrTracerAttached()

        override fun isDeviceSecure(context: Context): Boolean {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            return km?.isDeviceSecure == true
        }

        override fun sdkInt(): Int = Build.VERSION.SDK_INT

        override fun containsAlias(alias: String): Boolean =
            loadKeyStore().containsAlias(alias)

        override fun deleteAlias(alias: String) {
            val ks = loadKeyStore()
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias)
            }
        }

        override fun generateAesKey(alias: String, useStrongBox: Boolean, useUserAuth: Boolean) {
            try {
                val builder = KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)

                if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    builder.setIsStrongBoxBacked(true)
                }

                if (useUserAuth) {
                    builder.setUserAuthenticationRequired(true)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        builder.setUserAuthenticationParameters(
                            AUTH_VALIDITY_SECONDS,
                            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        builder.setUserAuthenticationValidityDurationSeconds(AUTH_VALIDITY_SECONDS)
                    }
                }

                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                kg.init(builder.build())
                kg.generateKey()
            } catch (e: StrongBoxUnavailableException) {
                throw IllegalStateException("StrongBox unavailable", e)
            }
        }

        override fun encrypt(alias: String, plaintext: ByteArray): ByteArray {
            val key = loadKeyStore().getKey(alias, null) as? SecretKey
                ?: throw IllegalStateException("Key '$alias' missing from KeyStore")
            return encryptWithKeyStoreSecretKey(key, plaintext)
        }

        override fun decrypt(alias: String, payload: ByteArray): ByteArray {
            val key = loadKeyStore().getKey(alias, null) as? SecretKey
                ?: throw IllegalStateException("Key '$alias' missing from KeyStore")
            return decryptWithKeyStoreSecretKey(key, payload)
        }

        override fun inspectKey(alias: String): KeyCustodyStatus {
            val ks = loadKeyStore()
            val secretKey = runCatching { ks.getKey(alias, null) as? SecretKey }.getOrNull()
                ?: return KeyCustodyStatus(
                    keyAlias = alias,
                    isKeyPresent = false,
                    isInsideSecureHardware = false,
                    isStrongBoxBacked = false,
                    isUserAuthenticationRequired = false
                )
            return runCatching {
                val factory = SecretKeyFactory.getInstance(secretKey.algorithm, ANDROID_KEYSTORE)
                val info = factory.getKeySpec(secretKey, KeyInfo::class.java) as KeyInfo
                val isStrongBox = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
                } else {
                    false
                }
                val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX ||
                        info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
                } else {
                    @Suppress("DEPRECATION")
                    info.isInsideSecureHardware
                }
                KeyCustodyStatus(
                    keyAlias = alias,
                    isKeyPresent = true,
                    isInsideSecureHardware = isHw,
                    isStrongBoxBacked = isStrongBox,
                    isUserAuthenticationRequired = info.isUserAuthenticationRequired
                )
            }.getOrElse {
                KeyCustodyStatus(
                    keyAlias = alias,
                    isKeyPresent = true,
                    isInsideSecureHardware = false,
                    isStrongBoxBacked = false,
                    isUserAuthenticationRequired = false
                )
            }
        }

        override fun filesDir(context: Context): File = context.filesDir
    }

    @Volatile
    internal var backendOverride: KeyCustodyBackend? = null

    private fun backend(): KeyCustodyBackend = backendOverride ?: defaultBackend

    private val _authenticationRequired = MutableStateFlow(false)

    /** Observable flag raised whenever StrongBox/TEE requires biometric or PIN unlock. */
    val authenticationRequired: StateFlow<Boolean> = _authenticationRequired.asStateFlow()

    /** Called by UI biometric/device-credential prompt once user authentication succeeds. */
    fun markAuthenticationSucceeded() {
        _authenticationRequired.value = false
    }

    /** Reports hardware custody status of the canonical DB master key. */
    fun inspectKeyCustody(): KeyCustodyStatus = backend().inspectKey(KEY_ALIAS)

    /**
     * Executes [block] with the unwrapped 32-byte SQLCipher passphrase and guarantees
     * immediate zeroization in [SecureZeroizer] afterward.
     */
    fun <T> withPassphrase(context: Context, block: (ByteArray) -> T): T {
        val passphrase = getOrCreatePassphrase(context)
        return try {
            block(passphrase)
        } finally {
            SecureZeroizer.wipe(passphrase)
        }
    }

    internal fun encryptWithKeyStoreSecretKey(key: SecretKey, plaintext: ByteArray): ByteArray {
        var iv: ByteArray? = null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            // Key is generated with setRandomizedEncryptionRequired(true), so AndroidKeyStore
            // must generate the 12-byte GCM IV internally on ENCRYPT_MODE.
            cipher.init(Cipher.ENCRYPT_MODE, key)
            iv = cipher.iv
            require(iv != null && iv.size == GCM_IV_SIZE_BYTES) {
                "AndroidKeyStore failed to generate a $GCM_IV_SIZE_BYTES-byte GCM IV"
            }
            val cipherText = cipher.doFinal(plaintext)
            try {
                ByteBuffer.allocate(iv.size + cipherText.size)
                    .put(iv)
                    .put(cipherText)
                    .array()
            } finally {
                SecureZeroizer.wipe(cipherText)
            }
        } catch (e: UserNotAuthenticatedException) {
            throw DatabaseAuthRequiredException(
                "Hardware database master key requires user authentication (biometric or device credential).",
                e
            )
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyInvalidatedException("Hardware database master key permanently invalidated.", e)
        } catch (e: InvalidAlgorithmParameterException) {
            throw KeyInvalidatedException("Hardware database master key IV parameters rejected by KeyStore.", e)
        } catch (e: InvalidKeyException) {
            throw KeyInvalidatedException("Hardware database master key rejected by KeyStore.", e)
        } finally {
            SecureZeroizer.wipe(iv)
        }
    }

    internal fun decryptWithKeyStoreSecretKey(key: SecretKey, payload: ByteArray): ByteArray {
        require(payload.size > GCM_IV_SIZE_BYTES + GCM_TAG_SIZE_BYTES) { "Corrupted vault payload" }
        val buf = ByteBuffer.wrap(payload)
        val iv = ByteArray(GCM_IV_SIZE_BYTES).also { buf.get(it) }
        val cipherText = ByteArray(buf.remaining()).also { buf.get(it) }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_SIZE_BITS, iv))
            cipher.doFinal(cipherText)
        } catch (e: UserNotAuthenticatedException) {
            throw DatabaseAuthRequiredException(
                "Hardware database master key locked pending biometric or device-credential authentication.",
                e
            )
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw KeyInvalidatedException("Hardware master key permanently invalidated.", e)
        } catch (e: InvalidAlgorithmParameterException) {
            throw KeyInvalidatedException("Hardware master key IV parameters rejected during decryption.", e)
        } catch (e: InvalidKeyException) {
            throw KeyInvalidatedException("Hardware master key rejected during decryption.", e)
        } finally {
            SecureZeroizer.wipe(iv)
            SecureZeroizer.wipe(cipherText)
        }
    }

    /**
     * Retrieves or generates the 32-byte raw binary passphrase for SQLCipher.
     *
     * **Caller must zeroize the returned array via [SecureZeroizer.wipe] immediately after use**
     * (prefer [withPassphrase]).
     */
    @Synchronized
    fun getOrCreatePassphrase(context: Context): ByteArray {
        val b = backend()
        return getOrCreatePassphraseFromDir(
            filesDir = b.filesDir(context),
            isDebuggable = b.isDebuggable(context),
            isDeviceSecure = b.isDeviceSecure(context)
        )
    }

    @Synchronized
    internal fun getOrCreatePassphraseFromDir(
        filesDir: File,
        isDebuggable: Boolean,
        isDeviceSecure: Boolean
    ): ByteArray {
        val b = backend()
        if (!NetworkEnvironmentConfig.isDebugBuild || !isDebuggable) {
            if (b.isDebuggerAttached()) {
                throw SecurityException(
                    "Active debugger / native ptrace hook detected – refusing to decrypt database key."
                )
            }
            TamperDetector.assertPristineEnvironment()
        }

        val vaultFile = File(filesDir, VAULT_FILE)

        // Path 1: Canonical v2 vault already exists
        if (vaultFile.exists()) {
            return decryptVault(filesDir, vaultFile, KEY_ALIAS)
        }

        // Path 2: Migrate from legacy DatabaseKeyManager (v1)
        val legacyV1 = File(filesDir, LEGACY_VAULT_V1)
        if (legacyV1.exists() && legacyV1.length() > GCM_IV_SIZE_BYTES + GCM_TAG_SIZE_BYTES && b.containsAlias(LEGACY_ALIAS_V1)) {
            return migrateLegacyVault(
                isDeviceSecure = isDeviceSecure,
                filesDir = filesDir,
                legacyFile = legacyV1,
                legacyAlias = LEGACY_ALIAS_V1,
                targetVaultFile = vaultFile
            )
        }

        // Path 3: Migrate from legacy HardwareDatabaseKeyManager (sovereign)
        val legacySovereign = File(File(filesDir, "security"), LEGACY_VAULT_SOVEREIGN)
        if (legacySovereign.exists() && legacySovereign.length() > GCM_IV_SIZE_BYTES + GCM_TAG_SIZE_BYTES && b.containsAlias(LEGACY_ALIAS_SOVEREIGN)) {
            return migrateLegacyVault(
                isDeviceSecure = isDeviceSecure,
                filesDir = filesDir,
                legacyFile = legacySovereign,
                legacyAlias = LEGACY_ALIAS_SOVEREIGN,
                targetVaultFile = vaultFile
            )
        }

        // Path 4: First run — create canonical key (StrongBox + User-Auth preferred) & seal fresh passphrase
        ensureMasterKey(isDeviceSecure)
        val newPassphrase = ByteArray(PASSPHRASE_SIZE_BYTES).also { SecureRandom().nextBytes(it) }
        return try {
            encryptAndSave(isDeviceSecure, newPassphrase, vaultFile, allowKeyRegenIfFreshInvalidated = true)
            _authenticationRequired.value = false
            newPassphrase.copyOf()
        } finally {
            SecureZeroizer.wipe(newPassphrase)
        }
    }

    /**
     * Shreds SQLCipher databases, encrypted key vaults, and purges KeyStore aliases.
     */
    @Synchronized
    fun purgeMasterKey(context: Context) {
        autoResetDatabase(backend().filesDir(context), "purgeMasterKey")
    }

    /**
     * Nuclear anti-tamper auto-reset.
     * Shreds database files, vaults, and purges all canonical + legacy KeyStore aliases.
     */
    @Synchronized
    fun autoResetDatabase(baseDir: File, reason: String) {
        val b = backend()
        try {
            val dbDir = baseDir.parentFile?.let { File(it, "databases") }
            if (dbDir != null) {
                for (dbName in KNOWN_DATABASE_NAMES) {
                    shredFile(File(dbDir, dbName))
                    shredFile(File(dbDir, "$dbName-wal"))
                    shredFile(File(dbDir, "$dbName-shm"))
                    shredFile(File(dbDir, "$dbName-journal"))
                }
            }

            // Vaults (canonical + both legacy paths)
            shredFile(File(baseDir, VAULT_FILE))
            shredFile(File(baseDir, "$VAULT_FILE.tmp"))
            shredFile(File(baseDir, LEGACY_VAULT_V1))
            shredFile(File(File(baseDir, "security"), LEGACY_VAULT_SOVEREIGN))

            // Keys (canonical + both legacy aliases)
            for (alias in listOf(KEY_ALIAS, LEGACY_ALIAS_V1, LEGACY_ALIAS_SOVEREIGN)) {
                runCatching { b.deleteAlias(alias) }
            }
            _authenticationRequired.value = false
        } catch (_: Exception) {}
    }

    // ───────────────────────────────────────────────────────────────────────────
    // Internal Migration & Key Generation
    // ───────────────────────────────────────────────────────────────────────────

    private fun migrateLegacyVault(
        isDeviceSecure: Boolean,
        filesDir: File,
        legacyFile: File,
        legacyAlias: String,
        targetVaultFile: File
    ): ByteArray {
        val plaintext = decryptVault(filesDir, legacyFile, legacyAlias)
        return try {
            ensureMasterKey(isDeviceSecure)
            encryptAndSave(isDeviceSecure, plaintext, targetVaultFile, allowKeyRegenIfFreshInvalidated = true)
            _authenticationRequired.value = false

            // Only wipe legacy material AFTER canonical v2 vault is durably saved.
            shredFile(legacyFile)
            runCatching { backend().deleteAlias(legacyAlias) }

            plaintext.copyOf()
        } finally {
            SecureZeroizer.wipe(plaintext)
        }
    }

    private fun ensureMasterKey(isDeviceSecure: Boolean) {
        val b = backend()
        if (b.containsAlias(KEY_ALIAS)) return
        generateMasterKey(isDeviceSecure)
    }

    /**
     * Generates [KEY_ALIAS] in priority order:
     * 1. StrongBox + User-Auth Binding (API 28+ with screen lock)
     * 2. TEE + User-Auth Binding (when StrongBox unavailable/unsupported)
     * 3. StrongBox without User-Auth (API 28+ when screen lock disabled or user-auth unsupported)
     * 4. TEE without User-Auth (final fallback)
     */
    private fun generateMasterKey(isDeviceSecure: Boolean) {
        val b = backend()
        val hasApiP = b.sdkInt() >= Build.VERSION_CODES.P

        if (hasApiP && isDeviceSecure) {
            if (tryGenerateKey(useStrongBox = true, useUserAuth = true)) return
            if (tryGenerateKey(useStrongBox = false, useUserAuth = true)) return
        } else if (isDeviceSecure) {
            // API < 28 (defensive; minSdk is 28)
            if (tryGenerateKey(useStrongBox = false, useUserAuth = true)) return
        }

        if (hasApiP && tryGenerateKey(useStrongBox = true, useUserAuth = false)) return
        if (tryGenerateKey(useStrongBox = false, useUserAuth = false)) return

        throw IllegalStateException("Unable to provision AndroidKeyStore master key for database custody.")
    }

    private fun tryGenerateKey(useStrongBox: Boolean, useUserAuth: Boolean): Boolean {
        val b = backend()
        return try {
            b.generateAesKey(KEY_ALIAS, useStrongBox = useStrongBox, useUserAuth = useUserAuth)
            true
        } catch (_: Exception) {
            runCatching { b.deleteAlias(KEY_ALIAS) }
            false
        }
    }

    // ───────────────────────────────────────────────────────────────────────────
    // Crypto & File Helpers
    // ───────────────────────────────────────────────────────────────────────────

    private fun encryptAndSave(
        isDeviceSecure: Boolean,
        plaintext: ByteArray,
        vaultFile: File,
        allowKeyRegenIfFreshInvalidated: Boolean
    ) {
        val b = backend()
        val payload = try {
            b.encrypt(KEY_ALIAS, plaintext)
        } catch (e: DatabaseAuthRequiredException) {
            _authenticationRequired.value = true
            throw e
        } catch (e: KeyInvalidatedException) {
            if (allowKeyRegenIfFreshInvalidated) {
                runCatching { b.deleteAlias(KEY_ALIAS) }
                generateMasterKey(isDeviceSecure)
                encryptAndSave(isDeviceSecure, plaintext, vaultFile, allowKeyRegenIfFreshInvalidated = false)
                return
            }
            throw SecurityException("Hardware database master key permanently invalidated.", e)
        }

        val parent = vaultFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent ?: File("."), "${vaultFile.name}.tmp")
        try {
            tmp.writeBytes(payload)
            try {
                Files.move(
                    tmp.toPath(),
                    vaultFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(
                    tmp.toPath(),
                    vaultFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            SecureZeroizer.wipe(payload)
            if (tmp.exists()) {
                shredFile(tmp)
            }
        }
    }

    private fun decryptVault(baseDir: File, vaultFile: File, keyAlias: String): ByteArray {
        val payload = vaultFile.readBytes()
        if (payload.size <= GCM_IV_SIZE_BYTES + GCM_TAG_SIZE_BYTES) {
            SecureZeroizer.wipe(payload)
            autoResetDatabase(baseDir, "Database key vault corrupted or truncated")
            throw SecurityException("Key vault corrupted or truncated — auto-reset executed.")
        }

        val b = backend()
        return try {
            val plaintext = b.decrypt(keyAlias, payload)
            _authenticationRequired.value = false
            plaintext
        } catch (e: DatabaseAuthRequiredException) {
            // Never wipe user data on an expired auth window — signal UI prompt!
            _authenticationRequired.value = true
            throw e
        } catch (e: KeyInvalidatedException) {
            autoResetDatabase(baseDir, "Hardware master key permanently invalidated")
            throw SecurityException(
                "Hardware master key permanently invalidated (lockscreen reset). Auto-reset executed.",
                e
            )
        } catch (e: AEADBadTagException) {
            autoResetDatabase(baseDir, "AEAD tag mismatch — offline flash tampering")
            throw SecurityException(
                "Cryptographic tag mismatch: offline flash tampering detected. Auto-reset executed.",
                e
            )
        } catch (e: IllegalArgumentException) {
            autoResetDatabase(baseDir, "Malformed key vault payload: ${e.message}")
            throw SecurityException("Key vault payload malformed. Auto-reset executed.", e)
        } catch (e: IllegalStateException) {
            // Key missing from KeyStore while vault exists -> DB cannot ever be decrypted; reset fail-closed
            autoResetDatabase(baseDir, "KeyStore alias missing for existing vault: ${e.message}")
            throw SecurityException("Hardware master key missing for existing vault. Auto-reset executed.", e)
        } finally {
            SecureZeroizer.wipe(payload)
        }
    }

    private fun shredFile(file: File) {
        if (!file.exists() || !file.isFile) return
        try {
            val length = file.length()
            if (length > 0L) {
                val buf = ByteArray(4096)
                val rng = SecureRandom()
                RandomAccessFile(file, "rws").use { raf ->
                    // Pass 1: random noise
                    var remaining = length
                    raf.seek(0L)
                    while (remaining > 0L) {
                        rng.nextBytes(buf)
                        val chunk = minOf(remaining, buf.size.toLong()).toInt()
                        raf.write(buf, 0, chunk)
                        remaining -= chunk
                    }
                    // Pass 2: zeros
                    SecureZeroizer.wipe(buf)
                    remaining = length
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val chunk = minOf(remaining, buf.size.toLong()).toInt()
                        raf.write(buf, 0, chunk)
                        remaining -= chunk
                    }
                }
            }
        } catch (_: Exception) {}
        runCatching { file.delete() }
    }
}
