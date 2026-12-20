package app.platform.client.core.session

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.database.security.HardwareBiometricUnlocker
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.antiforensic.SecureZeroizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.ProviderException
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * Hardware-Biometric-Gated ML-DSA-44 Quick Re-Authentication Custody Manager (Option 2).
 *
 * Security model:
 * - Separate from chat identity keys (`IdentityKeyDao`), so explicit logout still wipes
 *   all Curve25519 / ML-KEM-1024 / messaging ML-DSA keys and prekeys, plus all JWT / refresh tokens.
 * - Never stores any PIN, password, or bearer/refresh token on disk.
 * - Seals the dedicated quick-reauth ML-DSA-44 private key under a fresh 256-bit DEK with AES-256-GCM
 *   bound to AAD = `"LITHOQ_QUICK_AUTH_V1|<accountId>|<deviceId>|<pubSha256Hex>"`.
 * - Wraps the 32-byte DEK using an AndroidKeyStore (StrongBox-preferred / TEE) RSA-2048 OAEP key whose
 *   private decryption key strictly requires OS Biometric / Device Credential authentication
 *   (and automatically invalidates upon new biometric enrollment).
 * - Public-key DEK wrapping runs silently during authenticated enrollment (no extra prompt on login/signup),
 *   while DEK unwrapping requires interactive [BiometricPrompt] verification at quick sign-in time.
 */
object QuickAuthKeyManager {

    private const val TAG = "QuickAuthKeyManager"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALIAS_BIO_CRYPTO = "lithoq_quick_auth_rsa_bio_v1"
    private const val ALIAS_CRED_WINDOW = "lithoq_quick_auth_rsa_cred_v1"
    private const val SEALED_KEY_FILE = ".lithoq_quick_auth_key.enc"
    private const val AUTH_WINDOW_SECONDS = 15
    private const val DEK_BYTES = 32
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val envelopeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    enum class AuthMode {
        BIOMETRIC_STRONG_CRYPTO,
        DEVICE_CREDENTIAL_WINDOW
    }

    @Serializable
    internal data class SealedQuickAuthEnvelope(
        val version: Int = 1,
        val accountId: String,
        val deviceId: String,
        val authMode: String,
        val alias: String,
        val publicKeyBase64: String,
        val wrappedDekBase64: String,
        val ivBase64: String,
        val encryptedPrivateKeyBase64: String
    )

    sealed class UnlockSignResult {
        data class Signed(val signatureBase64: String) : UnlockSignResult()
        data class Invalidated(val message: String) : UnlockSignResult()
        data class Failed(val message: String) : UnlockSignResult()
        data object Canceled : UnlockSignResult()
    }

    fun isDeviceEligible(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        if (!km.isDeviceSecure) return false
        return resolveBestAuthMode(context) != null
    }

    internal fun resolveBestAuthMode(context: Context): AuthMode? {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
        if (!km.isDeviceSecure) return null
        val bm = BiometricManager.from(context)
        if (bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
        ) {
            return AuthMode.BIOMETRIC_STRONG_CRYPTO
        }
        val combined = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (bm.canAuthenticate(combined) == BiometricManager.BIOMETRIC_SUCCESS) {
            return AuthMode.DEVICE_CREDENTIAL_WINDOW
        }
        return null
    }

    fun buildQuickReauthTranscript(
        accountId: String,
        deviceId: String,
        dpopJkt: String,
        challengeNonce: String
    ): String {
        return "LITHOQ_QUICK_REAUTH_V1|${accountId.trim().uppercase()}|${deviceId.trim()}|" +
            "${dpopJkt.trim()}|${challengeNonce.trim()}"
    }

    fun isEnrolledForAccount(context: Context, accountId: String?, deviceId: String): Boolean {
        val cleanAccount = accountId?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: return false
        val cleanDevice = deviceId.trim().takeIf { it.isNotBlank() } ?: return false
        val env = readEnvelope(context) ?: return false
        if (!env.accountId.equals(cleanAccount, ignoreCase = true) || env.deviceId != cleanDevice) {
            return false
        }
        return runCatching {
            val ks = loadKeyStore()
            ks.containsAlias(env.alias)
        }.getOrDefault(false)
    }

    fun getEnrolledPublicKeyBase64(context: Context, accountId: String, deviceId: String): String? {
        val env = readEnvelope(context) ?: return null
        if (!env.accountId.equals(accountId.trim(), ignoreCase = true) || env.deviceId != deviceId.trim()) {
            return null
        }
        return env.publicKeyBase64.takeIf { it.isNotBlank() }
    }

    /**
     * Generates and hardware-seals a dedicated ML-DSA-44 quick re-authentication keypair
     * bound to [accountId] and [deviceId]. Returns the Base64 ML-DSA-44 public key on success,
     * or `null` if the device lacks a secure screen lock or hardware KeyStore support.
     */
    @Synchronized
    fun generateAndSealKeyPair(
        context: Context,
        accountId: String,
        deviceId: String
    ): String? {
        val mode = resolveBestAuthMode(context) ?: return null
        val alias = if (mode == AuthMode.BIOMETRIC_STRONG_CRYPTO) ALIAS_BIO_CRYPTO else ALIAS_CRED_WINDOW
        val cleanAccount = accountId.trim().uppercase()
        val cleanDevice = deviceId.trim()

        var dek: ByteArray? = null
        var mlDsaKp: MlDsaEngine.KeyPair? = null
        return try {
            val wrappingPublicKey = ensureHardwareRsaWrapKey(alias, mode)
            mlDsaKp = MlDsaEngine.generateKeyPair()
            dek = ByteArray(DEK_BYTES).also { SecureRandom().nextBytes(it) }

            val sealedEnvelope = sealPrivateKeyWithDek(
                accountId = cleanAccount,
                deviceId = cleanDevice,
                authMode = mode,
                alias = alias,
                publicKey = mlDsaKp.publicKey,
                privateKey = mlDsaKp.privateKey,
                dek = dek,
                wrappedDek = wrapDekWithRsaOaep(wrappingPublicKey, dek)
            )
            writeEnvelopeAtomic(context, sealedEnvelope)
            sealedEnvelope.publicKeyBase64
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to provision hardware quick-reauth key: ${t.message}")
            null
        } finally {
            dek?.let { SecureZeroizer.wipe(it) }
            mlDsaKp?.privateKey?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Unlocks the hardware-bound RSA KeyStore key via OS [BiometricPrompt], decrypts the sealed
     * ML-DSA-44 private key in RAM, signs [transcript], and wipes key material immediately.
     */
    fun authenticateAndSignTranscript(
        context: Context,
        accountId: String,
        deviceId: String,
        username: String,
        transcript: String,
        onResult: (UnlockSignResult) -> Unit
    ) {
        val activity = HardwareBiometricUnlocker.findFragmentActivity(context)
        if (activity == null) {
            onResult(UnlockSignResult.Failed("Unable to launch biometric verification from this screen."))
            return
        }

        val cleanAccount = accountId.trim().uppercase()
        val cleanDevice = deviceId.trim()
        val envelope = readEnvelope(context)
        if (envelope == null ||
            !envelope.accountId.equals(cleanAccount, ignoreCase = true) ||
            envelope.deviceId != cleanDevice
        ) {
            clearAll(context)
            onResult(
                UnlockSignResult.Invalidated(
                    "Quick sign-in key is missing or belongs to another device. Please sign in with your full credentials."
                )
            )
            return
        }

        val mode = runCatching { AuthMode.valueOf(envelope.authMode) }.getOrNull()
        val currentMode = resolveBestAuthMode(context)
        if (mode == null || currentMode == null) {
            clearAll(context)
            onResult(
                UnlockSignResult.Invalidated(
                    "Device lock or biometrics are no longer configured. Please sign in with your full credentials."
                )
            )
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val displayUser = username.trim().removePrefix("@").ifBlank { cleanAccount }

        if (mode == AuthMode.BIOMETRIC_STRONG_CRYPTO) {
            val bioStatus = BiometricManager.from(activity)
                .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            if (bioStatus != BiometricManager.BIOMETRIC_SUCCESS) {
                when (bioStatus) {
                    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
                    BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
                    BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> {
                        clearAll(context)
                        onResult(
                            UnlockSignResult.Invalidated(
                                "Biometrics are no longer enrolled on this device. Please sign in once with your full credentials."
                            )
                        )
                    }
                    else -> {
                        onResult(
                            UnlockSignResult.Failed(
                                "Biometric verification is temporarily unavailable. Try again or use full sign-in."
                            )
                        )
                    }
                }
                return
            }

            val initCipher = try {
                createOaepDecryptCipher(envelope.alias)
            } catch (_: KeyPermanentlyInvalidatedException) {
                clearAll(context)
                onResult(
                    UnlockSignResult.Invalidated(
                        "Device biometrics changed since you enrolled quick sign-in. Please sign in once with your full credentials."
                    )
                )
                return
            } catch (e: Exception) {
                Log.w(TAG, "Hardware quick-reauth key init failed: ${e.message}")
                clearAll(context)
                onResult(
                    UnlockSignResult.Invalidated(
                        "Hardware quick sign-in key is no longer valid. Please sign in with your full credentials."
                    )
                )
                return
            }

            val prompt = BiometricPrompt(
                activity,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        UnifiedDatabaseKeyManager.markAuthenticationSucceeded()
                        val cipher = result.cryptoObject?.cipher ?: initCipher
                        val outcome = unwrapAndSignWithCipher(cipher, envelope, transcript)
                        if (outcome is UnlockSignResult.Invalidated) {
                            clearAll(context)
                        }
                        onResult(outcome)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        when (errorCode) {
                            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                            BiometricPrompt.ERROR_USER_CANCELED,
                            BiometricPrompt.ERROR_CANCELED -> onResult(UnlockSignResult.Canceled)
                            BiometricPrompt.ERROR_NO_BIOMETRICS,
                            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                            BiometricPrompt.ERROR_HW_NOT_PRESENT -> {
                                clearAll(context)
                                onResult(
                                    UnlockSignResult.Invalidated(
                                        "Biometric credentials changed or are no longer available. Please sign in with your full credentials."
                                    )
                                )
                            }
                            else -> onResult(UnlockSignResult.Failed(errString.toString()))
                        }
                    }
                }
            )

            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle("Continue as @$displayUser")
                .setSubtitle("Verify your fingerprint or biometric to unlock quick sign-in")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButtonText("Use full sign-in")
                .build()

            prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(initCipher))
            return
        }

        // DEVICE_CREDENTIAL_WINDOW fallback (device lock PIN/pattern/password with short KeyStore auth window)
        val combinedAuth = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val credStatus = BiometricManager.from(activity).canAuthenticate(combinedAuth)
        if (credStatus != BiometricManager.BIOMETRIC_SUCCESS) {
            when (credStatus) {
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
                BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
                BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> {
                    clearAll(context)
                    onResult(
                        UnlockSignResult.Invalidated(
                            "Device lock credentials are no longer configured. Please sign in with your full credentials."
                        )
                    )
                }
                else -> {
                    onResult(
                        UnlockSignResult.Failed("Hardware device credential verification is currently unavailable.")
                    )
                }
            }
            return
        }

        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    UnifiedDatabaseKeyManager.markAuthenticationSucceeded()
                    val outcome = try {
                        val cipher = createOaepDecryptCipher(envelope.alias)
                        unwrapAndSignWithCipher(cipher, envelope, transcript)
                    } catch (_: KeyPermanentlyInvalidatedException) {
                        UnlockSignResult.Invalidated(
                            "Device lock credentials changed. Please sign in once with your full credentials."
                        )
                    } catch (_: UserNotAuthenticatedException) {
                        UnlockSignResult.Failed("Device credential unlock expired. Please try again.")
                    } catch (e: Exception) {
                        UnlockSignResult.Failed(e.message ?: "Quick sign-in key unlock failed.")
                    }
                    if (outcome is UnlockSignResult.Invalidated) {
                        clearAll(context)
                    }
                    onResult(outcome)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    when (errorCode) {
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED -> onResult(UnlockSignResult.Canceled)
                        BiometricPrompt.ERROR_NO_BIOMETRICS,
                        BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
                        BiometricPrompt.ERROR_HW_NOT_PRESENT -> {
                            clearAll(context)
                            onResult(
                                UnlockSignResult.Invalidated(
                                    "Device lock credentials changed or are no longer available. Please sign in with your full credentials."
                                )
                            )
                        }
                        else -> onResult(UnlockSignResult.Failed(errString.toString()))
                    }
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Continue as @$displayUser")
            .setSubtitle("Verify your screen lock to sign back into Lithoq")
            .setAllowedAuthenticators(combinedAuth)
            .build()

        prompt.authenticate(promptInfo)
    }

    @Synchronized
    fun clearAll(context: Context) {
        runCatching {
            val file = File(context.filesDir, SEALED_KEY_FILE)
            if (file.exists()) {
                val len = file.length().coerceIn(0L, 64L * 1024L).toInt()
                if (len > 0) {
                    val zeros = ByteArray(len)
                    runCatching { file.writeBytes(zeros) }
                }
                file.delete()
            }
        }
        runCatching {
            val ks = loadKeyStore()
            if (ks.containsAlias(ALIAS_BIO_CRYPTO)) ks.deleteEntry(ALIAS_BIO_CRYPTO)
            if (ks.containsAlias(ALIAS_CRED_WINDOW)) ks.deleteEntry(ALIAS_CRED_WINDOW)
        }
    }

    private fun unwrapAndSignWithCipher(
        decryptCipher: Cipher,
        envelope: SealedQuickAuthEnvelope,
        transcript: String
    ): UnlockSignResult {
        var dek: ByteArray? = null
        var mlDsaPriv: ByteArray? = null
        return try {
            val b64 = Base64.getDecoder()
            val wrappedDek = b64.decode(envelope.wrappedDekBase64)
            dek = decryptCipher.doFinal(wrappedDek)
            mlDsaPriv = openPrivateKeyWithDek(envelope, dek)
            val pubBytes = b64.decode(envelope.publicKeyBase64)
            val sigBytes = MlDsaEngine.sign(
                message = transcript.toByteArray(Charsets.UTF_8),
                privateKeyBytes = mlDsaPriv,
                publicKeyBytes = pubBytes
            )
            UnlockSignResult.Signed(Base64.getEncoder().encodeToString(sigBytes))
        } catch (_: KeyPermanentlyInvalidatedException) {
            UnlockSignResult.Invalidated(
                "Biometrics changed on this device. Please sign in once with your full credentials."
            )
        } catch (_: UserNotAuthenticatedException) {
            UnlockSignResult.Failed("Hardware biometric authentication was not satisfied.")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unwrap or sign quick-reauth key: ${e.message}")
            UnlockSignResult.Invalidated(
                "Quick sign-in key could not be verified on this hardware. Please sign in with your full credentials."
            )
        } finally {
            dek?.let { SecureZeroizer.wipe(it) }
            mlDsaPriv?.let { SecureZeroizer.wipe(it) }
        }
    }

    internal fun sealPrivateKeyWithDek(
        accountId: String,
        deviceId: String,
        authMode: AuthMode,
        alias: String,
        publicKey: ByteArray,
        privateKey: ByteArray,
        dek: ByteArray,
        wrappedDek: ByteArray
    ): SealedQuickAuthEnvelope {
        require(dek.size == DEK_BYTES) { "Expected 256-bit DEK." }
        val b64 = Base64.getEncoder()
        val iv = ByteArray(GCM_IV_BYTES).also { SecureRandom().nextBytes(it) }
        val aad = buildEnvelopeAad(accountId, deviceId, publicKey)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val encryptedPriv = cipher.doFinal(privateKey)
        return SealedQuickAuthEnvelope(
            version = 1,
            accountId = accountId.trim().uppercase(),
            deviceId = deviceId.trim(),
            authMode = authMode.name,
            alias = alias,
            publicKeyBase64 = b64.encodeToString(publicKey),
            wrappedDekBase64 = b64.encodeToString(wrappedDek),
            ivBase64 = b64.encodeToString(iv),
            encryptedPrivateKeyBase64 = b64.encodeToString(encryptedPriv)
        )
    }

    internal fun openPrivateKeyWithDek(
        envelope: SealedQuickAuthEnvelope,
        dek: ByteArray
    ): ByteArray {
        require(dek.size == DEK_BYTES) { "Expected 256-bit DEK." }
        val b64 = Base64.getDecoder()
        val publicKey = b64.decode(envelope.publicKeyBase64)
        val iv = b64.decode(envelope.ivBase64)
        val encryptedPriv = b64.decode(envelope.encryptedPrivateKeyBase64)
        val aad = buildEnvelopeAad(envelope.accountId, envelope.deviceId, publicKey)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(dek, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(encryptedPriv)
    }

    private fun buildEnvelopeAad(accountId: String, deviceId: String, publicKey: ByteArray): ByteArray {
        val pubHash = MessageDigest.getInstance("SHA-256").digest(publicKey)
            .joinToString("") { "%02x".format(it) }
        return "LITHOQ_QUICK_AUTH_ENV_V1|${accountId.trim().uppercase()}|${deviceId.trim()}|$pubHash"
            .toByteArray(Charsets.UTF_8)
    }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun ensureHardwareRsaWrapKey(alias: String, mode: AuthMode): PublicKey {
        val ks = loadKeyStore()
        // Always generate a fresh hardware RSA key per enrollment so old wrapped blobs are non-replayable
        if (ks.containsAlias(alias)) {
            runCatching { ks.deleteEntry(alias) }
        }
        return try {
            generateRsaKeyPair(alias, mode, useStrongBox = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        } catch (sb: StrongBoxUnavailableException) {
            generateRsaKeyPair(alias, mode, useStrongBox = false)
        } catch (pe: ProviderException) {
            Log.w(TAG, "StrongBox RSA generation fell back to TEE: ${pe.message}")
            generateRsaKeyPair(alias, mode, useStrongBox = false)
        }
    }

    private fun generateRsaKeyPair(alias: String, mode: AuthMode, useStrongBox: Boolean): PublicKey {
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            builder.setInvalidatedByBiometricEnrollment(true)
        }
        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (mode == AuthMode.BIOMETRIC_STRONG_CRYPTO) {
                builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                builder.setUserAuthenticationParameters(
                    AUTH_WINDOW_SECONDS,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL
                )
            }
        } else {
            @Suppress("DEPRECATION")
            val validity = if (mode == AuthMode.BIOMETRIC_STRONG_CRYPTO) -1 else AUTH_WINDOW_SECONDS
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(validity)
        }

        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
        kpg.initialize(builder.build())
        return kpg.generateKeyPair().public
    }

    private fun oaepSpec(): OAEPParameterSpec =
        OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    private fun wrapDekWithRsaOaep(publicKey: PublicKey, dek: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepSpec())
        return cipher.doFinal(dek)
    }

    private fun createOaepDecryptCipher(alias: String): Cipher {
        val ks = loadKeyStore()
        val privKey = ks.getKey(alias, null) as? PrivateKey
            ?: throw IllegalStateException("Hardware wrapping private key missing.")
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        cipher.init(Cipher.DECRYPT_MODE, privKey, oaepSpec())
        return cipher
    }

    private fun writeEnvelopeAtomic(context: Context, envelope: SealedQuickAuthEnvelope) {
        val serialized = envelopeJson.encodeToString(envelope).toByteArray(Charsets.UTF_8)
        val tmp = File(context.filesDir, "$SEALED_KEY_FILE.tmp")
        val target = File(context.filesDir, SEALED_KEY_FILE)
        tmp.writeBytes(serialized)
        if (!tmp.renameTo(target)) {
            target.writeBytes(serialized)
            tmp.delete()
        }
        SecureZeroizer.wipe(serialized)
    }

    private fun readEnvelope(context: Context): SealedQuickAuthEnvelope? {
        val file = File(context.filesDir, SEALED_KEY_FILE)
        if (!file.exists()) return null
        return runCatching {
            envelopeJson.decodeFromString<SealedQuickAuthEnvelope>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }
}
