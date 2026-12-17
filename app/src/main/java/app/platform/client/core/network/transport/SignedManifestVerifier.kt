package app.platform.client.core.network.transport

import android.content.Context
import app.platform.client.R
import app.platform.client.core.crypto.oprf.HashToCurveSecp256r1
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.api.BackupOprfEnclaveKeyResponse
import app.platform.client.core.network.api.ContactOprfKeyResponse
import app.platform.client.core.network.api.JwksResponse
import app.platform.client.core.network.api.SignedBridgeManifestResponse
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import org.bouncycastle.pqc.jcajce.provider.BouncyCastlePQCProvider
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Security
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64

/**
 * Cryptographically verifies signed bridge manifests and JWKS-backed identity-service
 * tokens using compile-time / out-of-band pinned RSA-2048 + Post-Quantum ML-DSA-44
 * (Dilithium2) verifying keys.
 *
 * Security invariants:
 * - Zero Trust-On-First-Use (TOFU): Unpinned network keys are never trusted or stored.
 * - Zero RSA Downgrade: Both RSA-SHA256 AND Post-Quantum ML-DSA-44 (DILITHIUM2) signatures
 *   plus both matching pinned SPKI hashes are mandatory.
 */
object SignedManifestVerifier {

    private const val MAX_MANIFEST_LIFETIME_MS = 7L * 24L * 60L * 60L * 1000L
    private const val MAX_CLOCK_SKEW_MS = 5L * 60L * 1000L

    init {
        if (Security.getProvider("BCPQC") == null) {
            Security.addProvider(BouncyCastlePQCProvider())
        }
    }

    data class TrustedManifestKeyPins(
        val rsaSpkiSha256Pins: Set<String>,
        val pqcSpkiSha256Pins: Set<String>
    ) {
        fun isComplete(): Boolean = rsaSpkiSha256Pins.isNotEmpty() && pqcSpkiSha256Pins.isNotEmpty()

        companion object {
            fun fromCsv(rsaPinsCsv: String, pqcPinsCsv: String): TrustedManifestKeyPins {
                return TrustedManifestKeyPins(
                    rsaSpkiSha256Pins = parseNormalizedPinSet(rsaPinsCsv),
                    pqcSpkiSha256Pins = parseNormalizedPinSet(pqcPinsCsv)
                )
            }

            fun fromPublicKeys(
                rsaPublicKeys: Collection<PublicKey>,
                pqcPublicKeys: Collection<PublicKey>
            ): TrustedManifestKeyPins {
                return TrustedManifestKeyPins(
                    rsaSpkiSha256Pins = rsaPublicKeys.map { computeSpkiSha256Hex(it.encoded) }.toSet(),
                    pqcSpkiSha256Pins = pqcPublicKeys.map { computeSpkiSha256Hex(it.encoded) }.toSet()
                )
            }
        }
    }

    fun resolveConfiguredPins(context: Context?): TrustedManifestKeyPins {
        if (context == null) {
            return TrustedManifestKeyPins(emptySet(), emptySet())
        }
        val rsaCsv = safeStringRes(context, R.string.lithoq_manifest_rsa_spki_pins)
        val pqcCsv = safeStringRes(context, R.string.lithoq_manifest_pqc_spki_pins)
        return TrustedManifestKeyPins.fromCsv(rsaCsv, pqcCsv)
    }

    fun verify(
        context: Context?,
        manifest: SignedBridgeManifestResponse,
        jwks: JwksResponse,
        trustedPins: TrustedManifestKeyPins? = null
    ): Boolean {
        if (manifest.manifestVersion < 1 || manifest.signatureBase64.isBlank()) return false

        val nowMs = System.currentTimeMillis()
        val expiresMs = parseInstantMsOrNull(manifest.expiresAt) ?: return false
        val issuedMs = parseInstantMsOrNull(manifest.issuedAt) ?: return false
        if (expiresMs <= nowMs) return false
        if (issuedMs > nowMs + MAX_CLOCK_SKEW_MS) return false
        if (expiresMs <= issuedMs || (expiresMs - issuedMs) > MAX_MANIFEST_LIFETIME_MS) return false

        if (!NetworkEnvironmentConfig.isDebugBuild) {
            if (manifest.bridgeUrls.any { !it.trim().startsWith("https://", ignoreCase = true) }) {
                return false
            }
            if (manifest.spkiPins.isNotEmpty() &&
                SovereignCertificatePinner.containsPlaceholderPins(manifest.spkiPins)
            ) {
                return false
            }
        }

        val canonical = buildCanonicalPayload(manifest)
        return verifyCompositeSignatureAgainstJwks(
            context = context,
            payloadBytes = canonical.toByteArray(StandardCharsets.UTF_8),
            signatureBase64 = manifest.signatureBase64,
            jwks = jwks,
            trustedPins = trustedPins
        )
    }

    fun verifyOprfEnclaveKey(
        context: Context?,
        enclaveKey: BackupOprfEnclaveKeyResponse,
        jwks: JwksResponse,
        trustedPins: TrustedManifestKeyPins? = null
    ): Boolean {
        if (enclaveKey.keyId.isBlank() ||
            !enclaveKey.algorithm.equals("ML-KEM-1024", ignoreCase = true) ||
            enclaveKey.signatureBase64.isBlank()
        ) {
            return false
        }
        val decodedPub = try {
            Base64.getDecoder().decode(enclaveKey.publicKeyBase64.trim())
        } catch (_: Exception) {
            return false
        }
        if (decodedPub.size != MlKemEngine.PUBLIC_KEY_SIZE) {
            return false
        }
        val nowMs = System.currentTimeMillis()
        val issuedMs = parseInstantMsOrNull(enclaveKey.issuedAt) ?: return false
        val expiresMs = parseInstantMsOrNull(enclaveKey.expiresAt) ?: return false
        if (expiresMs <= nowMs) return false
        if (issuedMs > nowMs + MAX_CLOCK_SKEW_MS) return false
        if (expiresMs <= issuedMs || (expiresMs - issuedMs) > MAX_MANIFEST_LIFETIME_MS) return false

        val canonical = listOf(
            "LITHOQ_OPRF_KEM_V1",
            enclaveKey.keyId.trim(),
            enclaveKey.algorithm.trim(),
            enclaveKey.publicKeyBase64.trim(),
            enclaveKey.issuedAt.trim(),
            enclaveKey.expiresAt.trim()
        ).joinToString("|")

        return verifyCompositeSignatureAgainstJwks(
            context = context,
            payloadBytes = canonical.toByteArray(StandardCharsets.UTF_8),
            signatureBase64 = enclaveKey.signatureBase64,
            jwks = jwks,
            trustedPins = trustedPins,
            allowUnpinnedInDebug = true
        )
    }

    fun verifyContactOprfKey(
        context: Context?,
        contactKey: ContactOprfKeyResponse,
        jwks: JwksResponse,
        trustedPins: TrustedManifestKeyPins? = null
    ): Boolean {
        if (contactKey.keyId.isBlank() ||
            !contactKey.kemAlgorithm.equals("ML-KEM-1024", ignoreCase = true) ||
            contactKey.contactOprfVersion < 2 ||
            contactKey.contactOprfPublicKeyBase64.isBlank() ||
            contactKey.manifestSignature.isBlank()
        ) {
            return false
        }
        val decodedKemPub = try {
            Base64.getDecoder().decode(contactKey.publicKeyBase64.trim())
        } catch (_: Exception) {
            return false
        }
        if (decodedKemPub.size != MlKemEngine.PUBLIC_KEY_SIZE) {
            return false
        }
        val validContactPoint = try {
            val ptBytes = Base64.getDecoder().decode(contactKey.contactOprfPublicKeyBase64.trim())
            ptBytes.size == 33 && runCatching { HashToCurveSecp256r1.decodeValidPoint(ptBytes) }.isSuccess
        } catch (_: Exception) {
            false
        }
        if (!validContactPoint) {
            return false
        }
        val nowMs = System.currentTimeMillis()
        val issuedMs = parseInstantMsOrNull(contactKey.issuedAt) ?: return false
        val expiresMs = parseInstantMsOrNull(contactKey.expiresAt) ?: return false
        if (expiresMs <= nowMs) return false
        if (issuedMs > nowMs + MAX_CLOCK_SKEW_MS) return false
        if (expiresMs <= issuedMs || (expiresMs - issuedMs) > MAX_MANIFEST_LIFETIME_MS) return false

        val canonical = listOf(
            "LITHOQ_CONTACT_OPRF_KEY_V2",
            contactKey.keyId.trim(),
            contactKey.kemAlgorithm.trim(),
            contactKey.publicKeyBase64.trim(),
            contactKey.contactOprfVersion.toString(),
            contactKey.contactOprfPublicKeyBase64.trim(),
            contactKey.issuedAt.trim(),
            contactKey.expiresAt.trim()
        ).joinToString("|")

        return verifyCompositeSignatureAgainstJwks(
            context = context,
            payloadBytes = canonical.toByteArray(StandardCharsets.UTF_8),
            signatureBase64 = contactKey.manifestSignature,
            jwks = jwks,
            trustedPins = trustedPins,
            allowUnpinnedInDebug = true
        )
    }

    /**
     * Verifies a mandatory composite RSA-SHA256~ML-DSA-44 signature produced by identity-service
     * strictly against out-of-band pinned RSA and ML-DSA-44 SPKI SHA-256 hashes (no TOFU,
     * no RSA-only downgrade).
     */
    fun verifyCompositeSignatureAgainstJwks(
        context: Context?,
        payloadBytes: ByteArray,
        signatureBase64: String,
        jwks: JwksResponse,
        trustedPins: TrustedManifestKeyPins? = null,
        allowUnpinnedInDebug: Boolean = false
    ): Boolean {
        val resolvedPins = trustedPins ?: resolveConfiguredPins(context)
        val pinsComplete = resolvedPins.isComplete()
        val enforcePins = !allowUnpinnedInDebug || !NetworkEnvironmentConfig.isDebugBuild || pinsComplete
        if (enforcePins && !pinsComplete) {
            return false
        }
        if (signatureBase64.isBlank()) return false

        // Reject any single-algorithm RSA downgrade or malformed composite signature
        val sigParts = signatureBase64.trim().split("~")
        if (sigParts.size != 2 || sigParts[0].isBlank() || sigParts[1].isBlank()) {
            return false
        }

        // 1. Locate & pin-verify Classical RSA-2048 identity signing key from JWKS
        //    (explicitly exclude unrelated RSA keys such as upload-voucher-rsa-v1)
        val rsaJwk = jwks.keys.firstOrNull {
            it.kty.equals("RSA", ignoreCase = true) &&
                (it.kid.isNullOrBlank() || it.kid == "identity-key-v1")
        } ?: return false
        val modulusB64 = rsaJwk.n ?: return false
        val exponentB64 = rsaJwk.e ?: return false
        val rsaPublicKey = try {
            val decoder = Base64.getUrlDecoder()
            val mod = BigInteger(1, decoder.decode(modulusB64))
            val exp = BigInteger(1, decoder.decode(exponentB64))
            KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(mod, exp))
        } catch (_: Exception) {
            return false
        }
        if (enforcePins) {
            val rsaSpkiHex = computeSpkiSha256Hex(rsaPublicKey.encoded)
            if (!containsConstantTime(resolvedPins.rsaSpkiSha256Pins, rsaSpkiHex)) {
                return false
            }
        }

        // 2. Locate & pin-verify Post-Quantum ML-DSA-44 (DILITHIUM2) signing key from JWKS
        val pqcJwk = jwks.keys.firstOrNull {
            it.kty.equals("DILITHIUM2", ignoreCase = true) || it.alg.equals("ML-DSA-44", ignoreCase = true)
        } ?: return false
        val pqcX = pqcJwk.x ?: return false
        val pqcBytes = try {
            Base64.getUrlDecoder().decode(pqcX)
        } catch (_: Exception) {
            return false
        }
        if (enforcePins) {
            val pqcSpkiHex = computeSpkiSha256Hex(pqcBytes)
            if (!containsConstantTime(resolvedPins.pqcSpkiSha256Pins, pqcSpkiHex)) {
                return false
            }
        }

        // 3. Verify BOTH Classical RSA-SHA256 AND Post-Quantum ML-DSA-44 signatures
        val rsaValid = try {
            val sigBytes = Base64.getUrlDecoder().decode(sigParts[0])
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(rsaPublicKey)
            verifier.update(payloadBytes)
            verifier.verify(sigBytes)
        } catch (_: Exception) {
            false
        }
        if (!rsaValid) return false

        val pqcValid = try {
            val pqcPubKey = KeyFactory.getInstance("DILITHIUM2", "BCPQC")
                .generatePublic(X509EncodedKeySpec(pqcBytes))
            val verifier = Signature.getInstance("DILITHIUM2", "BCPQC")
            verifier.initVerify(pqcPubKey)
            verifier.update(payloadBytes)
            verifier.verify(Base64.getUrlDecoder().decode(sigParts[1]))
        } catch (_: Exception) {
            false
        }
        return pqcValid
    }

    fun buildCanonicalPayload(manifest: SignedBridgeManifestResponse): String {
        return listOf(
            "v${manifest.manifestVersion}",
            manifest.issuedAt,
            manifest.expiresAt,
            manifest.originHost,
            manifest.frontingHosts.joinToString(","),
            manifest.bridgeUrls.joinToString(","),
            manifest.spkiPins.joinToString(",")
        ).joinToString("|")
    }

    fun computeSpkiSha256Hex(spkiEncodedBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(spkiEncodedBytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun parseNormalizedPinSet(csv: String): Set<String> {
        if (csv.isBlank()) return emptySet()
        return csv.split(",")
            .asSequence()
            .map { normalizePinHex(it) }
            .filterNotNull()
            .toSet()
    }

    internal fun normalizePinHex(rawPin: String): String? {
        val trimmed = rawPin.trim()
        if (trimmed.isEmpty()) return null
        if (SovereignCertificatePinner.containsPlaceholderPins(listOf(trimmed)) ||
            trimmed.all { it == '0' }
        ) {
            return null
        }
        if (trimmed.startsWith("sha256/", ignoreCase = true)) {
            val b64Part = trimmed.substring(7).trim()
            return try {
                val decoded = Base64.getDecoder().decode(b64Part)
                if (decoded.size == 32 && !decoded.all { it == 0.toByte() }) {
                    decoded.joinToString("") { "%02x".format(it) }
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }
        val hex = trimmed.lowercase()
        val isHex64 = hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }
        return if (isHex64) hex else null
    }

    private fun containsConstantTime(allowedHexPins: Set<String>, candidateHex: String): Boolean {
        val candBytes = candidateHex.toByteArray(StandardCharsets.US_ASCII)
        var matched = false
        for (pin in allowedHexPins) {
            if (MessageDigest.isEqual(pin.toByteArray(StandardCharsets.US_ASCII), candBytes)) {
                matched = true
            }
        }
        return matched
    }

    private fun safeStringRes(context: Context, resId: Int): String {
        return try {
            context.resources.getString(resId).trim()
        } catch (_: Throwable) {
            ""
        }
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
