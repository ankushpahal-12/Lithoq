package app.platform.client.core.crypto.vault

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.crypto.pin.Argon2idPinHasher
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
    private const val PREFS_FILE = "lithoq_custody_split_shares"
    private const val KEY_SHARE_B_B64 = "custody_share_b_b64"
    private const val KEY_WRAPPED_CHAT_KEY_B64 = "wrapped_chat_key_b64"
    private const val KEY_CHAT_SALT_B64 = "chat_salt_b64"
    private const val KEY_ARMED_ACCOUNT_ID = "armed_account_id"

    private const val KEY_SIZE = 32
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    data class ArmedCustodyEnvelope(
        val chatBackupKey: ByteArray,
        val wrappedChatKeyBase64: String,
        val chatSaltBase64: String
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

    /**
     * Initializes or re-arms 2-of-2 split-share custody for [accountId] using [pin6].
     * If [existingChatBackupKey] is provided (e.g., after restoring on a new phone), it seals
     * that recovered key into this new device's StrongBox/TEE enclave split-shares.
     */
    @Synchronized
    fun armSplitShareCustody(
        context: Context,
        accountId: String,
        pin6: String,
        existingChatBackupKey: ByteArray? = null,
        existingWrappedKeyBase64: String? = null,
        existingSaltBase64: String? = null,
        oprfHardeningSecret: ByteArray? = null
    ): ArmedCustodyEnvelope {
        require(pin6.matches(Regex("^[0-9]{6}$"))) { "Backup PIN must be strictly 6 numeric digits." }

        val random = SecureRandom()
        val chatBackupKey = existingChatBackupKey?.copyOf() ?: ByteArray(KEY_SIZE).also { random.nextBytes(it) }
        val shareA = ByteArray(KEY_SIZE).also { random.nextBytes(it) }
        val shareB = ByteArray(KEY_SIZE)

        val salt: ByteArray
        val wrappedKeyB64: String
        val saltB64: String

        if (!existingWrappedKeyBase64.isNullOrBlank() && !existingSaltBase64.isNullOrBlank()) {
            wrappedKeyB64 = existingWrappedKeyBase64.trim()
            saltB64 = existingSaltBase64.trim()
            salt = ByteArray(0)
        } else {
            salt = ByteArray(16).also { random.nextBytes(it) }
            val pinKey = deriveChatWrappingKey(pin6, salt, oprfHardeningSecret)
            try {
                val iv = ByteArray(GCM_IV_LEN).also { random.nextBytes(it) }
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(pinKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
                val wrappedBytes = cipher.doFinal(chatBackupKey)
                val envelope = ByteBuffer.allocate(iv.size + wrappedBytes.size)
                    .put(iv)
                    .put(wrappedBytes)
                    .array()
                val b64 = Base64.getEncoder()
                wrappedKeyB64 = b64.encodeToString(envelope)
                saltB64 = b64.encodeToString(salt)
                SecureZeroizer.wipe(iv)
            } finally {
                SecureZeroizer.wipe(pinKey)
            }
        }

        try {
            for (i in 0 until KEY_SIZE) {
                shareB[i] = (chatBackupKey[i].toInt() xor shareA[i].toInt()).toByte()
            }

            // Seal Share A inside StrongBox / TEE Keystore
            sealEnclaveShareA(context, shareA)

            // Store Share B + non-secret wrapped key metadata in EncryptedSharedPreferences
            getPrefs(context).edit()
                .putString(KEY_ARMED_ACCOUNT_ID, accountId)
                .putString(KEY_SHARE_B_B64, Base64.getEncoder().encodeToString(shareB))
                .putString(KEY_WRAPPED_CHAT_KEY_B64, wrappedKeyB64)
                .putString(KEY_CHAT_SALT_B64, saltB64)
                .apply()

            return ArmedCustodyEnvelope(
                chatBackupKey = chatBackupKey,
                wrappedChatKeyBase64 = wrappedKeyB64,
                chatSaltBase64 = saltB64
            )
        } finally {
            SecureZeroizer.wipe(shareA)
            SecureZeroizer.wipe(shareB)
            SecureZeroizer.wipe(salt)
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

        val shareA = unsealEnclaveShareA(context) ?: return null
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
                chatSaltBase64 = saltB64
            )
        } finally {
            SecureZeroizer.wipe(shareA)
            SecureZeroizer.wipe(shareB)
        }
    }

    /**
     * Unwraps the cloud [wrappedChatKeyBase64] strictly using the user's 6-digit PIN + [chatSaltBase64].
     * Used when restoring encrypted chats onto a new phone without access to the old enclave share.
     */
    fun unwrapChatKeyWithPin(
        pin6: String,
        wrappedChatKeyBase64: String,
        chatSaltBase64: String,
        oprfHardeningSecret: ByteArray? = null
    ): ByteArray {
        require(pin6.matches(Regex("^[0-9]{6}$"))) { "Backup PIN must be strictly 6 numeric digits." }

        val b64 = Base64.getDecoder()
        val envelope = b64.decode(wrappedChatKeyBase64.trim())
        val salt = b64.decode(chatSaltBase64.trim())
        require(envelope.size > GCM_IV_LEN) { "Corrupted wrapped chat backup key." }

        val pinKey = deriveChatWrappingKey(pin6, salt, oprfHardeningSecret)
        return try {
            val bb = ByteBuffer.wrap(envelope)
            val iv = ByteArray(GCM_IV_LEN)
            bb.get(iv)
            val ct = ByteArray(bb.remaining())
            bb.get(ct)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(pinKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ct)
        } finally {
            SecureZeroizer.wipe(pinKey)
            SecureZeroizer.wipe(salt)
        }
    }

    private fun deriveChatWrappingKey(
        pin6: String,
        salt: ByteArray,
        oprfHardeningSecret: ByteArray?
    ): ByteArray {
        val argonKey = Argon2idPinHasher.hashPin(pin6, salt)
        if (oprfHardeningSecret == null || oprfHardeningSecret.isEmpty()) {
            return argonKey
        }
        val ikm = ByteArray(argonKey.size + oprfHardeningSecret.size)
        System.arraycopy(argonKey, 0, ikm, 0, argonKey.size)
        System.arraycopy(oprfHardeningSecret, 0, ikm, argonKey.size, oprfHardeningSecret.size)
        return try {
            PqTreeKemEngine.hkdfSha3_512(ikm, null, "LITHOQ-CHAT-BACKUP-OPRF-V2", 32)
        } finally {
            SecureZeroizer.wipe(argonKey)
            SecureZeroizer.wipe(ikm)
        }
    }

    /**
     * Irreversibly shreds both StrongBox/TEE enclave split-share key material and Share B.
     * Invoked automatically on Duress PIN or account shred.
     */
    @Synchronized
    fun purgeCustodyShares(context: Context) {
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(CUSTODY_ENCLAVE_KEY_ALIAS)) {
                ks.deleteEntry(CUSTODY_ENCLAVE_KEY_ALIAS)
            }
        } catch (_: Exception) {}

        try {
            val file = File(context.filesDir, ENCLAVE_SHARE_FILE)
            if (file.exists()) {
                val len = file.length().toInt()
                if (len > 0) {
                    FileOutputStream(file).use { it.write(ByteArray(len)) }
                }
                file.delete()
            }
        } catch (_: Exception) {}

        try {
            getPrefs(context).edit().clear().apply()
        } catch (_: Exception) {}
    }

    private fun sealEnclaveShareA(context: Context, shareA: ByteArray) {
        ensureEnclaveMasterKey()
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val masterKey = ks.getKey(CUSTODY_ENCLAVE_KEY_ALIAS, null) as SecretKey

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val iv = cipher.iv
        require(iv != null && iv.size == GCM_IV_LEN) { "KeyStore failed to generate GCM IV" }
        val cipherText = cipher.doFinal(shareA)

        val payload = ByteBuffer.allocate(iv.size + cipherText.size)
            .put(iv)
            .put(cipherText)
            .array()

        val target = File(context.filesDir, ENCLAVE_SHARE_FILE)
        val tmp = File(context.filesDir, "$ENCLAVE_SHARE_FILE.tmp")
        tmp.writeBytes(payload)
        tmp.renameTo(target)
    }

    private fun unsealEnclaveShareA(context: Context): ByteArray? {
        return try {
            val target = File(context.filesDir, ENCLAVE_SHARE_FILE)
            if (!target.exists()) return null
            val bytes = target.readBytes()
            if (bytes.size <= GCM_IV_LEN + (GCM_TAG_BITS / 8)) return null

            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!ks.containsAlias(CUSTODY_ENCLAVE_KEY_ALIAS)) return null
            val masterKey = ks.getKey(CUSTODY_ENCLAVE_KEY_ALIAS, null) as? SecretKey ?: return null

            val bb = ByteBuffer.wrap(bytes)
            val iv = ByteArray(GCM_IV_LEN)
            bb.get(iv)
            val ct = ByteArray(bb.remaining())
            bb.get(ct)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ct)
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureEnclaveMasterKey() {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(CUSTODY_ENCLAVE_KEY_ALIAS)) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                generateEnclaveKey(useStrongBox = true)
            } else {
                generateEnclaveKey(useStrongBox = false)
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && e is StrongBoxUnavailableException) {
                generateEnclaveKey(useStrongBox = false)
            } else {
                generateEnclaveKey(useStrongBox = false)
            }
        }
    }

    private fun generateEnclaveKey(useStrongBox: Boolean) {
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            CUSTODY_ENCLAVE_KEY_ALIAS,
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
