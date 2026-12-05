package app.platform.client.core.network.dpop

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import app.platform.client.core.session.SessionManager
import org.bouncycastle.util.BigIntegers
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Silicon Hardware-Backed RFC 9449 DPoP Proof Generator with Zero-Downtime Key Rotation.
 *
 * Dual-alias strategy:
 * - New installs and freshly logged-out / re-authenticated sessions generate an EC P-256 (ES256)
 *   keypair ([DPOP_KEY_ALIAS_EC_V2]) in Android StrongBox / TEE hardware (~128-bit classical
 *   security, faster HSM signing, and compact HTTP headers).
 * - Upgraded devices with an already-active session bound to legacy RSA-2048
 *   ([DPOP_KEY_ALIAS_RSA_V1]) keep using [DPOP_KEY_ALIAS_RSA_V1] until the session ends
 *   ([onSessionCleared]), guaranteeing zero forced logouts because `identity-service` binds
 *   refresh tokens to `AccountSession.dpopJkt`.
 */
object DPoPProofSigner {

    private const val TAG = "DPoPProofSigner"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val DPOP_KEY_ALIAS_RSA_V1 = "lithoq_hardware_dpop_key_v1"
    private const val DPOP_KEY_ALIAS_EC_V2 = "lithoq_hardware_dpop_ec_v2"
    private const val LEGACY_RSA_KEY_SIZE_BITS = 2048

    private val keyLock = Any()

    @Volatile
    private var appContext: Context? = null

    fun bindApplicationContext(context: Context) {
        val resolved = context.applicationContext ?: context
        if (appContext == null) {
            appContext = resolved
        }
    }

    fun initialize(context: Context) {
        bindApplicationContext(context)
        try {
            val loggedOutConfirmed = isLoggedOutConfirmed(context)
            synchronized(keyLock) {
                resolveOrCreateActiveKeyPair(loggedOutConfirmed)
            }
        } catch (_: Throwable) {
            // Defer KeyStore initialization if hardware keystore is unavailable at startup
        }
    }

    /**
     * Rotates legacy RSA-2048 DPoP keys to EC P-256 (ES256) once no active session remains.
     * Safe to invoke after [SessionManager.clearSession] or explicit logout.
     */
    fun onSessionCleared(context: Context) {
        bindApplicationContext(context)
        if (!isLoggedOutConfirmed(context)) {
            return
        }
        synchronized(keyLock) {
            try {
                val keyStore = loadAndroidKeyStore()
                if (!isReadableKeyEntry(keyStore, DPOP_KEY_ALIAS_EC_V2)) {
                    deleteEntrySafe(keyStore, DPOP_KEY_ALIAS_EC_V2)
                    if (generateEcP256KeyWithFallback()) {
                        deleteEntrySafe(loadAndroidKeyStore(), DPOP_KEY_ALIAS_RSA_V1)
                        Log.i(TAG, "Promoted hardware DPoP key to EC P-256 (ES256) after session reset.")
                    }
                } else {
                    deleteEntrySafe(keyStore, DPOP_KEY_ALIAS_RSA_V1)
                }
            } catch (_: Throwable) {
                // Safe no-op in JVM test environments without AndroidKeyStore
            }
        }
    }

    /**
     * Generates a single-use RFC 9449 DPoP Proof JWT for an outgoing HTTP request.
     *
     * @param method HTTP method (e.g. "POST", "GET")
     * @param uri Full URL without query/fragment (e.g. "https://api.lithoq.app/api/v1/accounts/me")
     * @param accessToken Optional Bearer access token; when present, embeds RFC 9449 "ath" claim
     * @return Compact 3-part Base64URL DPoP token string
     */
    fun generateDPoPProof(method: String, uri: String, accessToken: String? = null): String {
        val keyPair = activeKeyPair()
        return generateDPoPProofWithKeyPair(
            method = method,
            uri = uri,
            accessToken = accessToken,
            keyPair = keyPair
        )
    }

    internal fun generateDPoPProofWithKeyPair(
        method: String,
        uri: String,
        accessToken: String? = null,
        keyPair: KeyPair,
        jti: String = UUID.randomUUID().toString(),
        iatEpochSeconds: Long = Instant.now().epochSecond
    ): String {
        val b64Url = Base64.getUrlEncoder().withoutPadding()
        val (alg, jwkJson, jcaAlgorithm, isEc) = when (val pub = keyPair.public) {
            is RSAPublicKey -> {
                val nStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(pub.modulus))
                val eStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(pub.publicExponent))
                SigningSpec("RS256", """{"kty":"RSA","n":"$nStr","e":"$eStr"}""", "SHA256withRSA", false)
            }
            is ECPublicKey -> {
                val xStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(32, pub.w.affineX))
                val yStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(32, pub.w.affineY))
                SigningSpec("ES256", """{"kty":"EC","crv":"P-256","x":"$xStr","y":"$yStr"}""", "SHA256withECDSA", true)
            }
            else -> throw IllegalStateException("Unsupported DPoP key type: ${keyPair.public?.algorithm}")
        }

        val headerJson = """{"typ":"dpop+jwt","alg":"$alg","jwk":$jwkJson}"""
        val headerB64 = b64Url.encodeToString(headerJson.toByteArray(StandardCharsets.UTF_8))

        val sanitizedMethod = escapeJson(method.uppercase())
        val sanitizedUri = escapeJson(uri)
        val sanitizedJti = escapeJson(jti)
        val athPart = if (!accessToken.isNullOrBlank()) {
            val athDigest = MessageDigest.getInstance("SHA-256")
                .digest(accessToken.toByteArray(StandardCharsets.US_ASCII))
            ""","ath":"${b64Url.encodeToString(athDigest)}""""
        } else {
            ""
        }
        val payloadJson = """{"jti":"$sanitizedJti","htm":"$sanitizedMethod","htu":"$sanitizedUri","iat":$iatEpochSeconds$athPart}"""
        val payloadB64 = b64Url.encodeToString(payloadJson.toByteArray(StandardCharsets.UTF_8))

        val signingInput = "$headerB64.$payloadB64"
        val signature = Signature.getInstance(jcaAlgorithm).apply {
            initSign(keyPair.private)
            update(signingInput.toByteArray(StandardCharsets.UTF_8))
        }
        val rawSignatureBytes = signature.sign()
        val joseSignatureBytes = if (isEc) derEcdsaToP1363(rawSignatureBytes, 32) else rawSignatureBytes
        val signatureB64 = b64Url.encodeToString(joseSignatureBytes)

        return "$headerB64.$payloadB64.$signatureB64"
    }

    /**
     * Computes the RFC 7638 JWK SHA-256 Thumbprint ('jkt') for the active hardware DPoP key.
     */
    fun getJwkThumbprint(): String = computeJwkThumbprint(activeKeyPair().public)

    fun getActiveAlgorithmName(): String {
        return when (val publicKey = activeKeyPair().public) {
            is ECPublicKey -> "ES256"
            is RSAPublicKey -> "RS256"
            else -> publicKey.algorithm
        }
    }

    private fun activeKeyPair(): KeyPair {
        val loggedOutConfirmed = isLoggedOutConfirmed(appContext)
        return synchronized(keyLock) {
            resolveOrCreateActiveKeyPair(loggedOutConfirmed)
        }
    }

    internal fun computeJwkThumbprint(publicKey: PublicKey): String {
        val b64Url = Base64.getUrlEncoder().withoutPadding()
        val canonicalJwkJson = when (publicKey) {
            is RSAPublicKey -> {
                val nStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(publicKey.modulus))
                val eStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(publicKey.publicExponent))
                """{"e":"$eStr","kty":"RSA","n":"$nStr"}"""
            }
            is ECPublicKey -> {
                val xStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(32, publicKey.w.affineX))
                val yStr = b64Url.encodeToString(BigIntegers.asUnsignedByteArray(32, publicKey.w.affineY))
                """{"crv":"P-256","kty":"EC","x":"$xStr","y":"$yStr"}"""
            }
            else -> throw IllegalStateException("Unsupported DPoP public key type: ${publicKey.algorithm}")
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonicalJwkJson.toByteArray(StandardCharsets.UTF_8))
        return b64Url.encodeToString(digest)
    }

    private data class SigningSpec(
        val alg: String,
        val jwkJson: String,
        val jcaAlgorithm: String,
        val isEc: Boolean
    )

    private fun escapeJson(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun derEcdsaToP1363(der: ByteArray, componentLen: Int): ByteArray {
        if (der.size == componentLen * 2 && der[0] != 0x30.toByte()) {
            return der
        }
        var offset = 2
        if (der[1].toInt() and 0x80 != 0) {
            offset += (der[1].toInt() and 0x7f)
        }
        require(der[offset++] == 0x02.toByte()) { "Invalid DER ECDSA R integer tag" }
        val rLen = der[offset++].toInt() and 0xff
        val rStart = offset
        offset += rLen
        require(der[offset++] == 0x02.toByte()) { "Invalid DER ECDSA S integer tag" }
        val sLen = der[offset++].toInt() and 0xff
        val sStart = offset

        val out = ByteArray(componentLen * 2)
        copyUnsignedInt(der, rStart, rLen, out, 0, componentLen)
        copyUnsignedInt(der, sStart, sLen, out, componentLen, componentLen)
        return out
    }

    private fun copyUnsignedInt(
        src: ByteArray,
        srcOffset: Int,
        srcLen: Int,
        dst: ByteArray,
        dstOffset: Int,
        componentLen: Int
    ) {
        var trimmedOffset = srcOffset
        var trimmedLen = srcLen
        while (trimmedLen > 0 && src[trimmedOffset] == 0.toByte()) {
            trimmedOffset++
            trimmedLen--
        }
        require(trimmedLen <= componentLen) { "ECDSA signature scalar exceeds $componentLen bytes" }
        System.arraycopy(src, trimmedOffset, dst, dstOffset + (componentLen - trimmedLen), trimmedLen)
    }

    private fun isLoggedOutConfirmed(context: Context?): Boolean {
        val target = context ?: return false
        return try {
            val appCtx = target.applicationContext ?: target
            !SessionManager.getInstance(appCtx).isLoggedIn()
        } catch (_: Throwable) {
            false
        }
    }

    private fun loadAndroidKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /**
     * Resolves the active DPoP KeyPair under [keyLock]:
     * 1. Prefer EC P-256 ([DPOP_KEY_ALIAS_EC_V2]) when already provisioned.
     * 2. Preserve legacy RSA-2048 ([DPOP_KEY_ALIAS_RSA_V1]) if an active session exists (or state
     *    is unknown), rotating atomically to EC P-256 once logged-out state is confirmed.
     * 3. On fresh devices, mint EC P-256 (StrongBox first, TEE fallback), falling back to RSA-2048
     *    only if EC hardware/TEE keygen fails completely.
     */
    private fun resolveOrCreateActiveKeyPair(loggedOutConfirmed: Boolean): KeyPair {
        val keyStore = loadAndroidKeyStore()

        loadKeyPairOrNull(keyStore, DPOP_KEY_ALIAS_EC_V2)?.let { return it }
        if (keyStore.containsAlias(DPOP_KEY_ALIAS_EC_V2)) {
            deleteEntrySafe(keyStore, DPOP_KEY_ALIAS_EC_V2)
        }

        loadKeyPairOrNull(keyStore, DPOP_KEY_ALIAS_RSA_V1)?.let { legacyRsa ->
            if (!loggedOutConfirmed) {
                return legacyRsa
            }

            if (generateEcP256KeyWithFallback()) {
                val refreshedStore = loadAndroidKeyStore()
                loadKeyPairOrNull(refreshedStore, DPOP_KEY_ALIAS_EC_V2)?.let { upgradedEc ->
                    deleteEntrySafe(refreshedStore, DPOP_KEY_ALIAS_RSA_V1)
                    Log.i(TAG, "Migrated logged-out device DPoP key from RSA-2048 to EC P-256 (ES256).")
                    return upgradedEc
                }
            }
            return legacyRsa
        }

        if (generateEcP256KeyWithFallback()) {
            loadKeyPairOrNull(loadAndroidKeyStore(), DPOP_KEY_ALIAS_EC_V2)?.let { return it }
        }

        if (generateRsaKeyWithFallback()) {
            loadKeyPairOrNull(loadAndroidKeyStore(), DPOP_KEY_ALIAS_RSA_V1)?.let { return it }
        }

        throw IllegalStateException("Unable to initialize hardware DPoP keypair in AndroidKeyStore")
    }

    private fun loadKeyPairOrNull(keyStore: KeyStore, alias: String): KeyPair? {
        return try {
            if (!keyStore.containsAlias(alias)) return null
            val privateKey = keyStore.getKey(alias, null) as? PrivateKey ?: return null
            val publicKey = keyStore.getCertificate(alias)?.publicKey ?: return null
            KeyPair(publicKey, privateKey)
        } catch (_: Throwable) {
            null
        }
    }

    private fun isReadableKeyEntry(keyStore: KeyStore, alias: String): Boolean {
        return loadKeyPairOrNull(keyStore, alias) != null
    }

    private fun deleteEntrySafe(keyStore: KeyStore, alias: String) {
        try {
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
        } catch (_: Throwable) {
        }
    }

    private fun generateEcP256KeyWithFallback(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generateEcP256Key(useStrongBox = true)
                return true
            } catch (t: Throwable) {
                Log.d(TAG, "StrongBox EC P-256 unavailable (${t.javaClass.simpleName}); falling back to TEE.")
            }
        }
        return try {
            generateEcP256Key(useStrongBox = false)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "TEE EC P-256 key generation failed: ${t.message}")
            false
        }
    }

    private fun generateEcP256Key(useStrongBox: Boolean) {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            DPOP_KEY_ALIAS_EC_V2,
            KeyProperties.PURPOSE_SIGN
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }

        kpg.initialize(builder.build())
        kpg.generateKeyPair()
    }

    private fun generateRsaKeyWithFallback(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generateRsaKey(useStrongBox = true)
                return true
            } catch (_: Throwable) {
            }
        }
        return try {
            generateRsaKey(useStrongBox = false)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun generateRsaKey(useStrongBox: Boolean) {
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            DPOP_KEY_ALIAS_RSA_V1,
            KeyProperties.PURPOSE_SIGN
        )
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .setKeySize(LEGACY_RSA_KEY_SIZE_BITS)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }

        kpg.initialize(builder.build())
        kpg.generateKeyPair()
    }
}
