package app.platform.client.core.crypto.ratchet

import android.content.Context
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.network.api.SealedSenderCertificateResponse
import app.platform.client.core.network.transport.SignedManifestVerifier
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

/**
 * Fetches, caches, and offline-verifies short-lived PQC-hybrid signed Sealed Sender
 * Delivery Certificates backed by identity-service JWKS keys.
 */
object SealedSenderCertificateManager {

    private const val PREFS_FILE = "lithoq_sealed_sender_certs"
    private const val KEY_OWN_CERT_TOKEN_B64 = "own_cert_token_b64"
    private const val KEY_OWN_CERT_EXPIRES_MS = "own_cert_expires_ms"
    private const val KEY_OWN_CERT_IK_B64 = "own_cert_ik_b64"
    private const val KEY_CACHED_JWKS_JSON = "cached_jwks_json"
    private const val REFRESH_BUFFER_MS = 60 * 60 * 1000L

    private val json = Json { ignoreUnknownKeys = true }

    data class VerifiedSenderCertificate(
        val senderAccountId: String,
        val senderDeviceId: String,
        val senderIdentityKeyPublic: ByteArray
    )

    suspend fun getOrFetchOwnCertificateBytes(
        context: Context,
        identityKeyPublic: ByteArray
    ): ByteArray {
        val pinsComplete = SignedManifestVerifier.resolveConfiguredPins(context).isComplete()
        if (!NetworkEnvironmentConfig.isDebugBuild && !pinsComplete) {
            return ByteArray(0)
        }
        val prefs = try {
            FailClosedEncryptedPrefs.open(context, PREFS_FILE)
        } catch (_: Exception) {
            return ByteArray(0)
        }

        val myIkB64 = Base64.getEncoder().encodeToString(identityKeyPublic)
        val cachedToken = prefs.getString(KEY_OWN_CERT_TOKEN_B64, null)
        val cachedExpires = prefs.getLong(KEY_OWN_CERT_EXPIRES_MS, 0L)
        val cachedIk = prefs.getString(KEY_OWN_CERT_IK_B64, null)

        if (!cachedToken.isNullOrBlank() &&
            cachedIk == myIkB64 &&
            cachedExpires > System.currentTimeMillis() + REFRESH_BUFFER_MS
        ) {
            if (prefs.getString(KEY_CACHED_JWKS_JSON, null).isNullOrBlank()) {
                refreshCachedJwksIfNeeded(context)
            }
            return try {
                Base64.getDecoder().decode(cachedToken)
            } catch (_: Exception) {
                ByteArray(0)
            }
        }

        if (!NetworkModule.isOnline(context)) {
            return ByteArray(0)
        }

        return try {
            val api = NetworkModule.getIdentityApiService(context)
            // Keep JWKS fresh for offline verification of inbound sender certificates
            try {
                val jwksResp = api.getJwks()
                val jwksBody = if (jwksResp.isSuccessful) jwksResp.body() else null
                if (jwksBody != null && jwksBody.keys.isNotEmpty()) {
                    prefs.edit().putString(KEY_CACHED_JWKS_JSON, json.encodeToString(jwksBody)).apply()
                }
            } catch (_: Exception) {}

            val certResp = api.getSealedSenderCertificate(myIkB64)
            val body: SealedSenderCertificateResponse? = if (certResp.isSuccessful) certResp.body() else null
            if (body != null && body.certificateTokenBase64.isNotBlank()) {
                val expMs = parseInstantMsOrNull(body.expiresAt) ?: 0L
                prefs.edit()
                    .putString(KEY_OWN_CERT_TOKEN_B64, body.certificateTokenBase64)
                    .putLong(KEY_OWN_CERT_EXPIRES_MS, expMs)
                    .putString(KEY_OWN_CERT_IK_B64, body.senderIdentityKeyBase64)
                    .apply()
                Base64.getDecoder().decode(body.certificateTokenBase64)
            } else {
                ByteArray(0)
            }
        } catch (_: Exception) {
            ByteArray(0)
        }
    }

    suspend fun refreshCachedJwksIfNeeded(
        context: Context,
        forceRefresh: Boolean = false
    ): JwksResponse? {
        val prefs = try {
            FailClosedEncryptedPrefs.open(context, PREFS_FILE)
        } catch (_: Exception) {
            return null
        }
        val cachedParsed = prefs.getString(KEY_CACHED_JWKS_JSON, null)
            ?.takeIf { it.isNotBlank() }
            ?.let {
                try {
                    json.decodeFromString<JwksResponse>(it)
                } catch (_: Exception) {
                    null
                }
            }
            ?.takeIf { it.keys.isNotEmpty() }

        if (!forceRefresh && cachedParsed != null) {
            return cachedParsed
        }
        if (!NetworkModule.isOnline(context)) {
            return if (forceRefresh) null else cachedParsed
        }
        return try {
            val resp = NetworkModule.getIdentityApiService(context).getJwks()
            val body = if (resp.isSuccessful) resp.body() else null
            if (body != null && body.keys.isNotEmpty()) {
                prefs.edit().putString(KEY_CACHED_JWKS_JSON, json.encodeToString(body)).apply()
                body
            } else {
                if (forceRefresh) null else cachedParsed
            }
        } catch (_: Exception) {
            if (forceRefresh) null else cachedParsed
        }
    }

    /**
     * Strict offline-capable verification helper for 1:1 PQXDH handshakes.
     * Fails closed when certificates are absent, outer vs. inner certificates mismatch,
     * sender account/key are invalid, or JWKS is unavailable/invalid.
     */
    fun verifyMandatoryHandshakeCertificates(
        context: Context?,
        outerSenderCertificate: ByteArray,
        innerSenderCertificate: ByteArray,
        expectedSenderAccountId: String,
        expectedSenderIdentityKeyPublic: ByteArray,
        jwks: JwksResponse?,
        trustedManifestPins: SignedManifestVerifier.TrustedManifestKeyPins? = null,
        allowUnpinnedInDebug: Boolean = true
    ): VerifiedSenderCertificate? {
        if (expectedSenderAccountId.isBlank() || expectedSenderIdentityKeyPublic.size != 32) {
            return null
        }
        if (outerSenderCertificate.isEmpty() && innerSenderCertificate.isEmpty()) {
            return null
        }
        if (outerSenderCertificate.isNotEmpty() &&
            innerSenderCertificate.isNotEmpty() &&
            !MessageDigest.isEqual(outerSenderCertificate, innerSenderCertificate)
        ) {
            return null
        }
        if (jwks == null || jwks.keys.isEmpty()) {
            return null
        }
        val effectiveCert = if (innerSenderCertificate.isNotEmpty()) {
            innerSenderCertificate
        } else {
            outerSenderCertificate
        }
        return verifyCertificateToken(
            context = context,
            tokenBytes = effectiveCert,
            expectedSenderAccountId = expectedSenderAccountId,
            expectedSenderIdentityKeyPublic = expectedSenderIdentityKeyPublic,
            jwks = jwks,
            trustedManifestPins = trustedManifestPins,
            allowUnpinnedInDebug = allowUnpinnedInDebug
        )
    }

    /**
     * Verifies a mandatory Sealed Sender delivery certificate on an inbound 1:1 PQXDH handshake.
     * Uses cached JWKS for offline safety, with one network refresh if an online peer sends a
     * certificate signed under a newly rotated JWKS key.
     */
    suspend fun verifyMandatoryHandshakeSenderCertificate(
        context: Context,
        outerSenderCertificate: ByteArray,
        innerSenderCertificate: ByteArray,
        expectedSenderAccountId: String,
        expectedSenderIdentityKeyPublic: ByteArray,
        trustedManifestPins: SignedManifestVerifier.TrustedManifestKeyPins? = null,
        allowUnpinnedInDebug: Boolean = true
    ): VerifiedSenderCertificate? {
        if (expectedSenderAccountId.isBlank() || expectedSenderIdentityKeyPublic.size != 32) {
            return null
        }
        if (outerSenderCertificate.isEmpty() && innerSenderCertificate.isEmpty()) {
            return null
        }
        if (outerSenderCertificate.isNotEmpty() &&
            innerSenderCertificate.isNotEmpty() &&
            !MessageDigest.isEqual(outerSenderCertificate, innerSenderCertificate)
        ) {
            return null
        }

        val initialJwks = refreshCachedJwksIfNeeded(context, forceRefresh = false)
        val initialVerified = verifyMandatoryHandshakeCertificates(
            context = context,
            outerSenderCertificate = outerSenderCertificate,
            innerSenderCertificate = innerSenderCertificate,
            expectedSenderAccountId = expectedSenderAccountId,
            expectedSenderIdentityKeyPublic = expectedSenderIdentityKeyPublic,
            jwks = initialJwks,
            trustedManifestPins = trustedManifestPins,
            allowUnpinnedInDebug = allowUnpinnedInDebug
        )
        if (initialVerified != null) {
            return initialVerified
        }

        if (initialJwks == null || !NetworkModule.isOnline(context)) {
            return null
        }
        val refreshedJwks = refreshCachedJwksIfNeeded(context, forceRefresh = true)
            ?: return null
        return verifyMandatoryHandshakeCertificates(
            context = context,
            outerSenderCertificate = outerSenderCertificate,
            innerSenderCertificate = innerSenderCertificate,
            expectedSenderAccountId = expectedSenderAccountId,
            expectedSenderIdentityKeyPublic = expectedSenderIdentityKeyPublic,
            jwks = refreshedJwks,
            trustedManifestPins = trustedManifestPins,
            allowUnpinnedInDebug = allowUnpinnedInDebug
        )
    }

    /**
     * Verifies a serialized wire certificate token embedded inside a Sealed Sender envelope
     * against [jwks] using RSA-SHA256 + ML-DSA-44 composite verification, expiry checks,
     * and constant-time identity key binding.
     */
    fun verifyCertificateToken(
        context: Context?,
        tokenBytes: ByteArray,
        expectedSenderAccountId: String,
        expectedSenderIdentityKeyPublic: ByteArray,
        jwks: JwksResponse,
        trustedManifestPins: SignedManifestVerifier.TrustedManifestKeyPins? = null,
        allowUnpinnedInDebug: Boolean = true
    ): VerifiedSenderCertificate? {
        if (tokenBytes.isEmpty()) return null
        val decoded = String(tokenBytes, StandardCharsets.UTF_8)
        val sections = decoded.split("#", limit = 3)
        if (sections.size != 3) return null

        val canonicalPayload = sections[0]
        val signatureBase64 = sections[2]

        val fields = canonicalPayload.split("|")
        if (fields.size != 7 || fields[0] != "LITHOQ_SEALED_SENDER_CERT_V1" || fields[1] != "v1") {
            return null
        }

        val senderAccountId = fields[2]
        val senderDeviceId = fields[3]
        val senderIkB64 = fields[4]
        val issuedAtMs = parseInstantMsOrNull(fields[5]) ?: return null
        val expiresAtMs = parseInstantMsOrNull(fields[6]) ?: return null

        val nowMs = System.currentTimeMillis()
        if (expiresAtMs <= nowMs || issuedAtMs > nowMs + 5 * 60 * 1000L) {
            return null
        }
        if (senderAccountId.isBlank() || senderDeviceId.isBlank()) {
            return null
        }
        if (expectedSenderAccountId.isNotBlank() && senderAccountId != expectedSenderAccountId) {
            return null
        }

        val certIkBytes = try {
            Base64.getDecoder().decode(senderIkB64)
        } catch (_: Exception) {
            return null
        }
        if (!MessageDigest.isEqual(certIkBytes, expectedSenderIdentityKeyPublic)) {
            return null
        }

        val sigValid = SignedManifestVerifier.verifyCompositeSignatureAgainstJwks(
            context = context,
            payloadBytes = canonicalPayload.toByteArray(StandardCharsets.UTF_8),
            signatureBase64 = signatureBase64,
            jwks = jwks,
            trustedPins = trustedManifestPins,
            allowUnpinnedInDebug = allowUnpinnedInDebug
        )
        if (!sigValid) return null

        return VerifiedSenderCertificate(
            senderAccountId = senderAccountId,
            senderDeviceId = senderDeviceId,
            senderIdentityKeyPublic = certIkBytes
        )
    }

    private fun parseInstantMsOrNull(iso: String): Long? {
        if (iso.isBlank()) return null
        return try {
            Instant.parse(iso.trim()).toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }
}
