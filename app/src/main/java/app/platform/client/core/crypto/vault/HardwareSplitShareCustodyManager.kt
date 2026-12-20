package app.platform.client.core.crypto.vault

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.crypto.mnemonic.Bip39Mnemonic
import app.platform.client.core.crypto.pin.Argon2idPinHasher
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.security.antiforensic.SecureZeroizer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Zero-Friction Custody via Hardware Enclave 2-of-2 Split-Shares:
 *
 * - Share A (Enclave Share): 32 random bytes sealed inside Android KeyStore StrongBox / TEE
 *   (alias: [CUSTODY_ENCLAVE_KEY_ALIAS], stored wrapped in internal storage [.lithoq_custody_share1.enc]).
 * - Share B (App Custody Share): chatBackupKey XOR Share A stored in EncryptedSharedPreferences.
 * - Cloud Escrow Wrapping: chatBackupKey is additionally wrapped under Argon2id(pin6, chatSalt)
 *   using AES-256-GCM so a brand-new phone (without Share A) can reconstruct chatBackupKey strictly
 *   by entering the 6-digit backup PIN.
 *
 * Notice: No plaintext PIN is ever written to disk. On an armed device, reconstructing
 * chatBackupKey = Share_A XOR Share_B enables zero-friction incremental encrypted backups.
 */
object HardwareSplitShareCustodyManager {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val CUSTODY_ENCLAVE_KEY_ALIAS = "lithoq_custody_enclave_share_v1"
    private const val ENCLAVE_SHARE_FILE = ".lithoq_custody_share1.enc"
    private const val PQ_ENCLAVE_KEY_ALIAS = "lithoq_custody_pq_backup_v3"
    private const val PQ_ENCLAVE_PRIV_FILE = ".lithoq_custody_pq_priv_v3.enc"
    private const val RECOVERY_ENTROPY_KEY_ALIAS = "lithoq_custody_recovery_entropy_v1"
    private const val RECOVERY_ENTROPY_FILE = ".lithoq_recovery_entropy_v1.enc"
    private const val PREFS_FILE = "lithoq_custody_split_shares"
    private const val KEY_SHARE_B_B64 = "custody_share_b_b64"
    private const val KEY_WRAPPED_CHAT_KEY_B64 = "wrapped_chat_key_b64"
    private const val KEY_CHAT_SALT_B64 = "chat_salt_b64"
    private const val KEY_ARMED_ACCOUNT_ID = "armed_account_id"
    private const val KEY_PQ_PUB_B64 = "pq_backup_pub_b64"
    private const val KEY_PQ_KEM_CIPHERTEXT_B64 = "pq_kem_ciphertext_b64"
    private const val KEY_PQ_ARMED_ACCOUNT_ID = "pq_armed_account_id"
    private const val KEY_RECOVERY_ENTROPY_ACCOUNT_ID = "recovery_entropy_account_id"
    private const val KEY_COMMITTED_VERSION_ACCOUNT_ID = "committed_version_account_id"
    private const val KEY_LAST_COMMITTED_BACKUP_VERSION = "last_committed_backup_version"

    private const val KEY_SIZE = 32
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val OPRF_KDF_INFO = "LITHOQ-CHAT-BACKUP-OPRF-V2"
    private const val PQ_KDF_INFO = "LITHOQ-CHAT-BACKUP-PQ-V3"
    private const val PQ_WRAP_AAD_PREFIX = "LITHOQ-PQ-WRAP-V3:"

    class PqBackupIdentityRequiredException(message: String) : IllegalStateException(message)

    data class ArmedCustodyEnvelope(
        val chatBackupKey: ByteArray,
        val wrappedChatKeyBase64: String,
        val chatSaltBase64: String,
        val kemCiphertextBase64: String? = null
    )

    data class WrappedKeyBundle(
        val wrappedChatKeyBase64: String,
        val chatSaltBase64: String,
        val kemCiphertextBase64: String?
    )

    private fun getPrefs(context: Context): SharedPreferences =
        FailClosedEncryptedPrefs.open(context, PREFS_FILE)

    /**
     * Checks whether hardware-enclave split-shares are armed on this device for [accountId].
     */
    fun isCustodyArmedLocally(context: Context, accountId: String): Boolean {
        val prefs = getPrefs(context)
        val armedAccount = prefs.getString(KEY_ARMED_ACCOUNT_ID, null)
        val shareB = prefs.getString(KEY_SHARE_B_B64, null)
        val wrappedKey = prefs.getString(KEY_WRAPPED_CHAT_KEY_B64, null)
        val salt = prefs.getString(KEY_CHAT_SALT_B64, null)
        val share1File = File(context.filesDir, ENCLAVE_SHARE_FILE)
        return armedAccount == accountId &&
            !shareB.isNullOrBlank() &&
            !wrappedKey.isNullOrBlank() &&
            !salt.isNullOrBlank() &&
            share1File.exists()
    }

    @Synchronized
    fun getLastCommittedBackupVersion(context: Context, accountId: String): Long {
        val prefs = getPrefs(context)
        val recordedAccount = prefs.getString(KEY_COMMITTED_VERSION_ACCOUNT_ID, null)
        return if (recordedAccount != null && recordedAccount.equals(accountId.trim(), ignoreCase = true)) {
            prefs.getLong(KEY_LAST_COMMITTED_BACKUP_VERSION, 0L).coerceAtLeast(0L)
        } else {
            0L
        }
    }

    @Synchronized
    fun recordCommittedBackupVersion(context: Context, accountId: String, version: Long) {
        if (version <= 0L) return
        val prefs = getPrefs(context)
        val highWater = maxOf(getLastCommittedBackupVersion(context, accountId), version)
        prefs.edit()
            .putString(KEY_COMMITTED_VERSION_ACCOUNT_ID, accountId.trim().uppercase())
            .putLong(KEY_LAST_COMMITTED_BACKUP_VERSION, highWater)
            .apply()
    }

    /**
     * Seals the deterministic Category-5 ML-KEM-1024 backup private key inside Android KeyStore
     * StrongBox/TEE for [accountId], alongside its public key in EncryptedSharedPreferences.
     */
    @Synchronized
    fun sealPqBackupIdentity(
        context: Context,
        accountId: String,
        keyPair: MlKemEngine.KeyPair
    ) {
        require(keyPair.publicKey.size == MlKemEngine.PUBLIC_KEY_SIZE) {
            "Expected ML-KEM-1024 public key (${MlKemEngine.PUBLIC_KEY_SIZE} bytes)."
        }
        require(keyPair.privateKey.size == MlKemEngine.PRIVATE_KEY_SIZE) {
            "Expected ML-KEM-1024 private key (${MlKemEngine.PRIVATE_KEY_SIZE} bytes)."
        }
        sealWithEnclaveAlias(context, PQ_ENCLAVE_KEY_ALIAS, PQ_ENCLAVE_PRIV_FILE, keyPair.privateKey)
        getPrefs(context).edit()
            .putString(KEY_PQ_ARMED_ACCOUNT_ID, accountId)
            .putString(KEY_PQ_PUB_B64, Base64.getEncoder().encodeToString(keyPair.publicKey))
            .apply()
    }

    fun isPqBackupIdentityArmedLocally(context: Context, accountId: String): Boolean {
        val prefs = getPrefs(context)
        val armedAccount = prefs.getString(KEY_PQ_ARMED_ACCOUNT_ID, null)
        val pubB64 = prefs.getString(KEY_PQ_PUB_B64, null)
        val privFile = File(context.filesDir, PQ_ENCLAVE_PRIV_FILE)
        return armedAccount == accountId &&
            !pubB64.isNullOrBlank() &&
            privFile.exists()
    }

    fun getPqBackupPublicKey(context: Context, accountId: String): ByteArray? {
        val prefs = getPrefs(context)
        if (prefs.getString(KEY_PQ_ARMED_ACCOUNT_ID, null) != accountId) return null
        val pubB64 = prefs.getString(KEY_PQ_PUB_B64, null) ?: return null
        return try {
            Base64.getDecoder().decode(pubB64).takeIf { it.size == MlKemEngine.PUBLIC_KEY_SIZE }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun unsealPqBackupPrivateKey(context: Context, accountId: String): ByteArray? {
        val prefs = getPrefs(context)
        if (prefs.getString(KEY_PQ_ARMED_ACCOUNT_ID, null) != accountId) return null
        val priv = unsealWithEnclaveAlias(context, PQ_ENCLAVE_KEY_ALIAS, PQ_ENCLAVE_PRIV_FILE)
            ?: return null
        if (priv.size != MlKemEngine.PRIVATE_KEY_SIZE) {
            SecureZeroizer.wipe(priv)
            return null
        }
        return priv
    }

    /**
     * Initializes or re-arms 2-of-2 split-share custody for [accountId] using [pin6] and
     * hybrid ML-KEM-1024 + Argon2id + OPRF key mixing (LQB3).
     */
    @Synchronized
    fun armSplitShareCustody(
        context: Context,
        accountId: String,
        pin6: String,
        existingChatBackupKey: ByteArray? = null,
        existingWrappedKeyBase64: String? = null,
        existingSaltBase64: String? = null,
        oprfHardeningSecret: ByteArray? = null,
        existingKemCiphertextBase64: String? = null,
        pqPublicKeyOverride: ByteArray? = null,
        requirePqProtection: Boolean = false,
        useClientPqKeyWrapping: Boolean = false,
        autoSealIfPqIdentityArmed: Boolean = true
    ): ArmedCustodyEnvelope {
        require(pin6.matches(Regex("^[0-9]{6}$"))) { "Backup PIN must be strictly 6 numeric digits." }

        val random = SecureRandom()
        val chatBackupKey = existingChatBackupKey?.copyOf() ?: ByteArray(KEY_SIZE).also { random.nextBytes(it) }
        val shareA = ByteArray(KEY_SIZE).also { random.nextBytes(it) }
        val shareB = ByteArray(KEY_SIZE)

        val salt: ByteArray
        val wrappedKeyB64: String
        val saltB64: String
        val kemCiphertextB64: String?

        if (!existingWrappedKeyBase64.isNullOrBlank() && !existingSaltBase64.isNullOrBlank()) {
            wrappedKeyB64 = existingWrappedKeyBase64.trim()
            saltB64 = existingSaltBase64.trim()
            kemCiphertextB64 = existingKemCiphertextBase64?.trim()?.takeIf { it.isNotEmpty() }
            salt = ByteArray(0)
        } else {
            val pqPub = when {
                pqPublicKeyOverride != null && pqPublicKeyOverride.isNotEmpty() -> pqPublicKeyOverride
                requirePqProtection -> getPqBackupPublicKey(context, accountId)
                useClientPqKeyWrapping || autoSealIfPqIdentityArmed -> getPqBackupPublicKey(context, accountId)
                else -> null
            }
            if (requirePqProtection && pqPub == null) {
                throw PqBackupIdentityRequiredException(
                    "Enter your 24-word Sovereign Recovery Phrase to enable post-quantum chat backups."
                )
            }
            salt = ByteArray(16).also { random.nextBytes(it) }
            val bundle = wrapChatKeyWithSecrets(
                accountId = accountId,
                pin6 = pin6,
                chatBackupKey = chatBackupKey,
                salt = salt,
                oprfHardeningSecret = oprfHardeningSecret,
                pqPublicKey = pqPub,
                random = random
            )
            wrappedKeyB64 = bundle.wrappedChatKeyBase64
            saltB64 = bundle.chatSaltBase64
            kemCiphertextB64 = bundle.kemCiphertextBase64
        }

        try {
            for (i in 0 until KEY_SIZE) {
                shareB[i] = (chatBackupKey[i].toInt() xor shareA[i].toInt()).toByte()
            }

            sealWithEnclaveAlias(context, CUSTODY_ENCLAVE_KEY_ALIAS, ENCLAVE_SHARE_FILE, shareA)

            val editor = getPrefs(context).edit()
                .putString(KEY_ARMED_ACCOUNT_ID, accountId)
                .putString(KEY_SHARE_B_B64, Base64.getEncoder().encodeToString(shareB))
                .putString(KEY_WRAPPED_CHAT_KEY_B64, wrappedKeyB64)
                .putString(KEY_CHAT_SALT_B64, saltB64)
            if (kemCiphertextB64 != null) {
                editor.putString(KEY_PQ_KEM_CIPHERTEXT_B64, kemCiphertextB64)
            } else {
                editor.remove(KEY_PQ_KEM_CIPHERTEXT_B64)
            }
            editor.apply()

            return ArmedCustodyEnvelope(
                chatBackupKey = chatBackupKey,
                wrappedChatKeyBase64 = wrappedKeyB64,
                chatSaltBase64 = saltB64,
                kemCiphertextBase64 = kemCiphertextB64
            )
        } finally {
            SecureZeroizer.wipe(shareA)
            SecureZeroizer.wipe(shareB)
            SecureZeroizer.wipe(salt)
        }
    }

    /**
     * Re-wraps an already-decrypted [existingChatBackupKey] under [newPin6] + fresh [oprfHardeningSecret]
     * without overwriting existing StrongBox split-shares yet, so callers can commit server rotation first.
     */
    fun wrapExistingChatKeyForPinRotation(
        context: Context,
        accountId: String,
        newPin6: String,
        existingChatBackupKey: ByteArray,
        oprfHardeningSecret: ByteArray?,
        preservePqProtection: Boolean
    ): WrappedKeyBundle {
        require(newPin6.matches(Regex("^[0-9]{6}$"))) { "Backup PIN must be strictly 6 numeric digits." }
        val pqPub = if (preservePqProtection) getPqBackupPublicKey(context, accountId) else null
        if (preservePqProtection && pqPub == null) {
            throw PqBackupIdentityRequiredException(
                "Enter your 24-word Sovereign Recovery Phrase to re-wrap post-quantum chat backups."
            )
        }
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        return try {
            wrapChatKeyWithSecrets(
                accountId = accountId,
                pin6 = newPin6,
                chatBackupKey = existingChatBackupKey,
                salt = salt,
                oprfHardeningSecret = oprfHardeningSecret,
                pqPublicKey = pqPub,
                random = random
            )
        } finally {
            SecureZeroizer.wipe(salt)
        }
    }

    internal fun wrapChatKeyWithSecrets(
        accountId: String,
        pin6: String,
        chatBackupKey: ByteArray,
        salt: ByteArray,
        oprfHardeningSecret: ByteArray?,
        pqPublicKey: ByteArray?,
        random: SecureRandom = SecureRandom()
    ): WrappedKeyBundle {
        var sharedSecretPq: ByteArray? = null
        var kemCiphertextB64: String? = null
        val b64 = Base64.getEncoder()

        if (pqPublicKey != null && pqPublicKey.isNotEmpty()) {
            require(accountId.isNotBlank()) { "Account ID required for PQ-wrapped chat backups." }
            val enc = MlKemEngine.encapsulate(pqPublicKey)
            sharedSecretPq = enc.sharedSecret
            kemCiphertextB64 = b64.encodeToString(enc.cipherText)
        }

        val pinKey = deriveChatWrappingKey(pin6, salt, oprfHardeningSecret, sharedSecretPq)
        val iv = ByteArray(GCM_IV_LEN).also { random.nextBytes(it) }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(pinKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            if (sharedSecretPq != null) {
                cipher.updateAAD("$PQ_WRAP_AAD_PREFIX$accountId".toByteArray(Charsets.UTF_8))
            }
            val wrappedBytes = cipher.doFinal(chatBackupKey)
            val envelope = ByteBuffer.allocate(iv.size + wrappedBytes.size)
                .put(iv)
                .put(wrappedBytes)
                .array()
            WrappedKeyBundle(
                wrappedChatKeyBase64 = b64.encodeToString(envelope),
                chatSaltBase64 = b64.encodeToString(salt),
                kemCiphertextBase64 = kemCiphertextB64
            )
        } finally {
            SecureZeroizer.wipe(iv)
            SecureZeroizer.wipe(pinKey)
            sharedSecretPq?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Reconstructs [chatBackupKey] = Share_A (Enclave) XOR Share_B with zero user PIN prompt.
     * Caller MUST wipe the returned [ArmedCustodyEnvelope.chatBackupKey] immediately after encryption.
     */
    @Synchronized
    fun reconstructZeroFrictionCustodyEnvelope(context: Context, accountId: String): ArmedCustodyEnvelope? {
        val prefs = getPrefs(context)
        if (prefs.getString(KEY_ARMED_ACCOUNT_ID, null) != accountId) return null

        val shareBB64 = prefs.getString(KEY_SHARE_B_B64, null) ?: return null
        val wrappedKeyB64 = prefs.getString(KEY_WRAPPED_CHAT_KEY_B64, null) ?: return null
        val saltB64 = prefs.getString(KEY_CHAT_SALT_B64, null) ?: return null
        val kemCiphertextB64 = prefs.getString(KEY_PQ_KEM_CIPHERTEXT_B64, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val shareA = unsealWithEnclaveAlias(context, CUSTODY_ENCLAVE_KEY_ALIAS, ENCLAVE_SHARE_FILE)
            ?: return null
        val shareB = try {
            Base64.getDecoder().decode(shareBB64)
        } catch (_: Exception) {
            SecureZeroizer.wipe(shareA)
            return null
        }

        return try {
            if (shareA.size != KEY_SIZE || shareB.size != KEY_SIZE) return null
            val chatKey = ByteArray(KEY_SIZE)
            for (i in 0 until KEY_SIZE) {
                chatKey[i] = (shareA[i].toInt() xor shareB[i].toInt()).toByte()
            }
            ArmedCustodyEnvelope(
                chatBackupKey = chatKey,
                wrappedChatKeyBase64 = wrappedKeyB64,
                chatSaltBase64 = saltB64,
                kemCiphertextBase64 = kemCiphertextB64
            )
        } finally {
            SecureZeroizer.wipe(shareA)
            SecureZeroizer.wipe(shareB)
        }
    }

    /**
     * Unwraps the cloud [wrappedChatKeyBase64] using PIN + OPRF + optional ML-KEM-1024 private key.
     * Supports both LQB3 PQ-protected envelopes ([kemCiphertextBase64] != null) and legacy v1/v2 blobs.
     */
    fun unwrapChatKeyWithPin(
        pin6: String,
        wrappedChatKeyBase64: String,
        chatSaltBase64: String,
        oprfHardeningSecret: ByteArray? = null,
        kemCiphertextBase64: String? = null,
        pqPrivateKey: ByteArray? = null,
        accountId: String? = null
    ): ByteArray {
        require(pin6.matches(Regex("^[0-9]{6}$"))) { "Backup PIN must be strictly 6 numeric digits." }

        val b64 = Base64.getDecoder()
        val envelope = b64.decode(wrappedChatKeyBase64.trim())
        val salt = b64.decode(chatSaltBase64.trim())
        require(envelope.size > GCM_IV_LEN) { "Corrupted wrapped chat backup key." }

        val hasKem = !kemCiphertextBase64.isNullOrBlank()
        var sharedSecretPq: ByteArray? = null
        if (hasKem) {
            if (pqPrivateKey == null || pqPrivateKey.isEmpty()) {
                SecureZeroizer.wipe(salt)
                throw PqBackupIdentityRequiredException(
                    "Enter your 24-word Sovereign Recovery Phrase to unlock this post-quantum backup."
                )
            }
            require(!accountId.isNullOrBlank()) { "Account ID required to verify PQ backup envelope." }
            val kemCiphertext = b64.decode(kemCiphertextBase64!!.trim())
            sharedSecretPq = try {
                MlKemEngine.decapsulate(
                    cipherText = kemCiphertext,
                    privateKeyBytes = pqPrivateKey
                )
            } finally {
                SecureZeroizer.wipe(kemCiphertext)
            }
        }

        val pinKey = deriveChatWrappingKey(pin6, salt, oprfHardeningSecret, sharedSecretPq)
        return try {
            val bb = ByteBuffer.wrap(envelope)
            val iv = ByteArray(GCM_IV_LEN)
            bb.get(iv)
            val ct = ByteArray(bb.remaining())
            bb.get(ct)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(pinKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            if (hasKem) {
                cipher.updateAAD("$PQ_WRAP_AAD_PREFIX$accountId".toByteArray(Charsets.UTF_8))
            }
            cipher.doFinal(ct)
        } finally {
            SecureZeroizer.wipe(pinKey)
            SecureZeroizer.wipe(salt)
            sharedSecretPq?.let { SecureZeroizer.wipe(it) }
        }
    }

    internal fun deriveChatWrappingKey(
        pin6: String,
        salt: ByteArray,
        oprfHardeningSecret: ByteArray?,
        pqSharedSecret: ByteArray? = null
    ): ByteArray {
        val argonKey = Argon2idPinHasher.hashPin(pin6, salt)
        val hasOprf = oprfHardeningSecret != null && oprfHardeningSecret.isNotEmpty()
        val hasPq = pqSharedSecret != null && pqSharedSecret.isNotEmpty()
        if (!hasOprf && !hasPq) {
            return argonKey
        }
        val oprfBytes = if (hasOprf) oprfHardeningSecret!! else ByteArray(0)
        val pqBytes = if (hasPq) pqSharedSecret!! else ByteArray(0)
        val ikm = ByteArray(argonKey.size + oprfBytes.size + pqBytes.size)
        var offset = 0
        System.arraycopy(argonKey, 0, ikm, offset, argonKey.size)
        offset += argonKey.size
        if (oprfBytes.isNotEmpty()) {
            System.arraycopy(oprfBytes, 0, ikm, offset, oprfBytes.size)
            offset += oprfBytes.size
        }
        if (pqBytes.isNotEmpty()) {
            System.arraycopy(pqBytes, 0, ikm, offset, pqBytes.size)
        }
        val info = if (hasPq) PQ_KDF_INFO else OPRF_KDF_INFO
        val hkdfSalt = if (hasPq) salt else null
        return try {
            PqTreeKemEngine.hkdfSha3_512(ikm, hkdfSalt, info, KEY_SIZE)
        } finally {
            SecureZeroizer.wipe(argonKey)
            SecureZeroizer.wipe(ikm)
        }
    }

    @Synchronized
    fun sealRecoveryEntropyFromMnemonic(
        context: Context,
        accountId: String,
        mnemonicWords: List<String>
    ): Boolean {
        val cleanAccount = accountId.trim().uppercase().takeIf { it.isNotBlank() } ?: return false
        var entropy: ByteArray? = null
        return try {
            entropy = Bip39Mnemonic.mnemonicToEntropy(mnemonicWords)
            sealWithEnclaveAlias(
                context = context,
                alias = RECOVERY_ENTROPY_KEY_ALIAS,
                fileName = RECOVERY_ENTROPY_FILE,
                plaintext = entropy,
                aad = recoveryEntropyAad(cleanAccount)
            )
            getPrefs(context).edit()
                .putString(KEY_RECOVERY_ENTROPY_ACCOUNT_ID, cleanAccount)
                .apply()
            true
        } catch (_: Throwable) {
            false
        } finally {
            entropy?.let { SecureZeroizer.wipe(it) }
        }
    }

    fun isRecoveryEntropySealedLocally(context: Context, accountId: String?): Boolean {
        val cleanAccount = accountId?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: return false
        val prefs = getPrefs(context)
        val recordedAccount = prefs.getString(KEY_RECOVERY_ENTROPY_ACCOUNT_ID, null)
        if (recordedAccount == null || !recordedAccount.equals(cleanAccount, ignoreCase = true)) {
            return false
        }
        val fileExists = File(context.filesDir, RECOVERY_ENTROPY_FILE).exists()
        if (!fileExists) return false
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            ks.containsAlias(RECOVERY_ENTROPY_KEY_ALIAS)
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun unsealRecoveryMnemonicWords(context: Context, accountId: String): List<String>? {
        val cleanAccount = accountId.trim().uppercase().takeIf { it.isNotBlank() } ?: return null
        val prefs = getPrefs(context)
        val recordedAccount = prefs.getString(KEY_RECOVERY_ENTROPY_ACCOUNT_ID, null)
        if (recordedAccount == null || !recordedAccount.equals(cleanAccount, ignoreCase = true)) {
            return null
        }
        val entropy = unsealWithEnclaveAlias(
            context = context,
            alias = RECOVERY_ENTROPY_KEY_ALIAS,
            fileName = RECOVERY_ENTROPY_FILE,
            aad = recoveryEntropyAad(cleanAccount)
        ) ?: return null
        return try {
            if (entropy.size != 32) null else Bip39Mnemonic.entropyToMnemonic(entropy)
        } catch (_: Throwable) {
            null
        } finally {
            SecureZeroizer.wipe(entropy)
        }
    }

    @Synchronized
    fun clearRecoveryEntropy(context: Context) {
        purgeEnclaveFileAndKey(context, RECOVERY_ENTROPY_KEY_ALIAS, RECOVERY_ENTROPY_FILE)
        try {
            getPrefs(context).edit().remove(KEY_RECOVERY_ENTROPY_ACCOUNT_ID).apply()
        } catch (_: Exception) {}
    }

    /**
     * Irreversibly shreds StrongBox/TEE enclave split-share key material, PQ backup identity, and Share B.
     * Invoked automatically on Duress PIN or account shred.
     */
    @Synchronized
    fun purgeCustodyShares(context: Context) {
        purgeEnclaveFileAndKey(context, CUSTODY_ENCLAVE_KEY_ALIAS, ENCLAVE_SHARE_FILE)
        purgeEnclaveFileAndKey(context, PQ_ENCLAVE_KEY_ALIAS, PQ_ENCLAVE_PRIV_FILE)
        purgeEnclaveFileAndKey(context, RECOVERY_ENTROPY_KEY_ALIAS, RECOVERY_ENTROPY_FILE)
        try {
            getPrefs(context).edit().clear().apply()
        } catch (_: Exception) {}
    }

    private fun purgeEnclaveFileAndKey(context: Context, alias: String, fileName: String) {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias)
            }
        } catch (_: Exception) {}

        try {
            val file = File(context.filesDir, fileName)
            if (file.exists()) {
                val len = file.length().toInt()
                if (len > 0) {
                    FileOutputStream(file).use { it.write(ByteArray(len)) }
                }
                file.delete()
            }
        } catch (_: Exception) {}
    }

    private fun recoveryEntropyAad(cleanAccount: String): ByteArray =
        "LITHOQ_RECOVERY_ENTROPY_V1:$cleanAccount".toByteArray(Charsets.UTF_8)

    private fun sealWithEnclaveAlias(
        context: Context,
        alias: String,
        fileName: String,
        plaintext: ByteArray,
        aad: ByteArray? = null
    ) {
        ensureEnclaveMasterKey(alias)
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val masterKey = ks.getKey(alias, null) as SecretKey

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val iv = cipher.iv
        require(iv != null && iv.size == GCM_IV_LEN) { "KeyStore failed to generate GCM IV" }
        if (aad != null && aad.isNotEmpty()) {
            cipher.updateAAD(aad)
        }
        val cipherText = cipher.doFinal(plaintext)

        val payload = ByteBuffer.allocate(iv.size + cipherText.size)
            .put(iv)
            .put(cipherText)
            .array()

        val target = File(context.filesDir, fileName)
        val tmp = File(context.filesDir, "$fileName.tmp")
        tmp.writeBytes(payload)
        if (!tmp.renameTo(target)) {
            target.writeBytes(payload)
            tmp.delete()
        }
    }

    private fun unsealWithEnclaveAlias(
        context: Context,
        alias: String,
        fileName: String,
        aad: ByteArray? = null
    ): ByteArray? {
        return try {
            val target = File(context.filesDir, fileName)
            if (!target.exists()) return null
            val bytes = target.readBytes()
            if (bytes.size <= GCM_IV_LEN + (GCM_TAG_BITS / 8)) return null

            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!ks.containsAlias(alias)) return null
            val masterKey = ks.getKey(alias, null) as? SecretKey ?: return null

            val bb = ByteBuffer.wrap(bytes)
            val iv = ByteArray(GCM_IV_LEN)
            bb.get(iv)
            val ct = ByteArray(bb.remaining())
            bb.get(ct)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (aad != null && aad.isNotEmpty()) {
                cipher.updateAAD(aad)
            }
            cipher.doFinal(ct)
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureEnclaveMasterKey(alias: String) {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(alias)) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                generateEnclaveKey(alias, useStrongBox = true)
            } else {
                generateEnclaveKey(alias, useStrongBox = false)
            }
        } catch (_: Exception) {
            generateEnclaveKey(alias, useStrongBox = false)
        }
    }

    private fun generateEnclaveKey(alias: String, useStrongBox: Boolean) {
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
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

        kg.init(builder.build())
        kg.generateKey()
    }
}
