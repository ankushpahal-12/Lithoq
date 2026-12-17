package app.platform.client.core.crypto.vault

import android.content.Context
import app.platform.client.core.crypto.oprf.HashToCurveSecp256r1
import app.platform.client.core.crypto.oprf.OprfClient
import app.platform.client.core.crypto.pqc.MlKemEngine
import app.platform.client.core.crypto.ratchet.PqTreeKemEngine
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.BackupOprfEvaluateRequest
import app.platform.client.core.network.api.BackupOprfEvaluateResponse
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.OprfBatchEvaluateRequest
import app.platform.client.core.network.api.OprfBatchEvaluateResponse
import app.platform.client.core.network.transport.SignedManifestVerifier
import app.platform.client.core.security.antiforensic.SecureZeroizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Client-side Enclave EC-OPRF Engine (`secp256r1`) wrapped inside an inner
 * Category-5 ML-KEM-1024 + AES-256-GCM transport envelope against
 * "Harvest Now, Decrypt Later" quantum adversaries.
 *
 * Ensures raw 6-digit PINs never cross TLS and even blinded/evaluated OPRF curve
 * points never traverse classical-only transport cryptography.
 */
object BackupEnclaveOprfClient {

    const val SCOPE_VAULT = "VAULT"
    const val SCOPE_CHAT_BACKUP = "CHAT_BACKUP"
    const val SCOPE_DURESS = "DURESS"

    private const val PQC_ENVELOPE_VERSION = 1
    private const val AES_KEY_BYTES = 32
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val REQ_AAD_PREFIX = "LITHOQ-OPRF-PQ-REQ-V1|"
    private const val RESP_AAD_PREFIX = "LITHOQ-OPRF-PQ-RESP-V1|"
    private const val CONTACT_REQ_AAD_PREFIX = "LITHOQ-CONTACT-OPRF-PQ-REQ-V1|"
    private const val CONTACT_RESP_AAD_PREFIX = "LITHOQ-CONTACT-OPRF-PQ-RESP-V1|"
    private const val KEY_REFRESH_BUFFER_MS = 60_000L

    private val CSPRNG = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private data class CachedServerKemKey(
        val keyId: String,
        val publicKey: ByteArray,
        val expiresAtMs: Long
    )

    private val cachedServerKemKeys = ConcurrentHashMap<String, CachedServerKemKey>()

    private data class CachedContactOprfKey(
        val keyId: String,
        val kemPublicKey: ByteArray,
        val contactOprfPublicKeyBase64: String,
        val contactOprfVersion: Int,
        val expiresAtMs: Long
    )

    private val cachedContactOprfKeys = ConcurrentHashMap<String, CachedContactOprfKey>()

    @Serializable
    private data class InnerContactOprfRequestPayload(
        val oprfVersion: Int = 2,
        val blindedPoints: List<String>,
        val responseKeyBase64: String,
        val requestNonce: String,
        val issuedAtMillis: Long
    )

    internal class ContactPqcOprfRequestContext(
        val request: OprfBatchEvaluateRequest,
        val normalizedAccountId: String,
        val serverKeyId: String,
        val expectedContactOprfPublicKeyBase64: String,
        val sharedSecretPq: ByteArray,
        val responseKey: ByteArray
    ) {
        fun wipe() {
            SecureZeroizer.wipe(sharedSecretPq)
            SecureZeroizer.wipe(responseKey)
        }
    }

    @Serializable
    private data class InnerOprfRequestPayload(
        val scope: String,
        val purpose: String,
        val blindedPointBase64: String,
        val duressBlindedPointBase64: String? = null,
        val responseKeyBase64: String,
        val requestNonce: String,
        val issuedAtMillis: Long
    )

    internal class PqcOprfRequestContext(
        val request: BackupOprfEvaluateRequest,
        val normalizedAccountId: String,
        val serverKeyId: String,
        val sharedSecretPq: ByteArray,
        val responseKey: ByteArray
    ) {
        fun wipe() {
            SecureZeroizer.wipe(sharedSecretPq)
            SecureZeroizer.wipe(responseKey)
        }
    }

    data class BlindedPinChallenge(
        val scope: String,
        val normalizedAccountId: String,
        val normalizedPin: String,
        val blindingScalar: BigInteger,
        val blindedPointBase64: String
    )

    data class OprfDerivedMaterials(
        val keyWrapSecret: ByteArray,
        val authProofBase64: String
    ) {
        fun wipe() {
            SecureZeroizer.wipe(keyWrapSecret)
        }
    }

    fun clearCachedServerKeys() {
        cachedServerKemKeys.clear()
        cachedContactOprfKeys.clear()
    }

    /**
     * Evaluates a batch of blinded contact points wrapped inside an ML-KEM-1024 + AES-256-GCM
     * envelope, validates the RSA+ML-DSA-44 signed Contact VOPRF public key, and verifies the
     * batched Chaum-Pedersen DLEQ proof before returning evaluated points.
     */
    suspend fun evaluateContactsWithPqcEnvelope(
        context: Context,
        service: IdentityApiService,
        accountId: String,
        blindedPointsBase64: List<String>,
        oprfVersion: Int = 2
    ): Response<OprfBatchEvaluateResponse> {
        val canonicalAccountId = accountId.trim().uppercase()
        require(canonicalAccountId.isNotEmpty()) { "Authenticated accountId required for contact PQC OPRF." }
        require(blindedPointsBase64.isNotEmpty()) { "blindedPoints list cannot be empty." }

        val cacheKey = runCatching { NetworkModule.baseUrl }.getOrDefault("default")
        for (attempt in 0..1) {
            val serverKey = resolveVerifiedContactOprfKey(context, service, cacheKey, forceRefresh = attempt > 0)
            val ctx = buildContactPqcOprfEnvelope(
                accountId = canonicalAccountId,
                serverKeyId = serverKey.keyId,
                serverKemPubKey = serverKey.kemPublicKey,
                expectedContactOprfPublicKeyBase64 = serverKey.contactOprfPublicKeyBase64,
                blindedPointsBase64 = blindedPointsBase64,
                oprfVersion = oprfVersion
            )
            try {
                val res = service.evaluateOprfBatch(ctx.request)
                if (res.isSuccessful && res.body() != null) {
                    val plainBody = decryptContactPqcOprfResponse(
                        ctx = ctx,
                        response = res.body()!!,
                        blindedPointsBase64 = blindedPointsBase64,
                        expectedVersion = oprfVersion
                    )
                    return Response.success(plainBody, res.raw())
                }
                val errBody = res.errorBody()
                val errContentType = errBody?.contentType()
                val errText = errBody?.string().orEmpty()
                if (attempt == 0 && (res.code() == 409 || errText.contains("STALE_OPRF_KEM_KEY", ignoreCase = true))) {
                    cachedContactOprfKeys.remove(cacheKey)
                    continue
                }
                return Response.error(res.code(), errText.toResponseBody(errContentType))
            } finally {
                ctx.wipe()
            }
        }
        throw SecurityException("Contact OPRF ML-KEM-1024 key rotation failed after retry.")
    }

    private suspend fun resolveVerifiedContactOprfKey(
        context: Context,
        service: IdentityApiService,
        cacheKey: String,
        forceRefresh: Boolean
    ): CachedContactOprfKey {
        val nowMs = System.currentTimeMillis()
        if (!forceRefresh) {
            cachedContactOprfKeys[cacheKey]?.let { existing ->
                if (existing.expiresAtMs - KEY_REFRESH_BUFFER_MS > nowMs) {
                    return existing
                }
            }
        }

        val keyRes = service.getContactOprfKey()
        if (!keyRes.isSuccessful || keyRes.body() == null) {
            throw SecurityException(
                "Unable to fetch server ML-KEM-1024 contact OPRF key (HTTP ${keyRes.code()})."
            )
        }
        val jwksRes = service.getJwks()
        if (!jwksRes.isSuccessful || jwksRes.body() == null) {
            throw SecurityException(
                "Unable to fetch server JWKS for contact OPRF key verification (HTTP ${jwksRes.code()})."
            )
        }

        val contactKey = keyRes.body()!!
        if (!SignedManifestVerifier.verifyContactOprfKey(context, contactKey, jwksRes.body()!!)) {
            throw SecurityException(
                "CONTACT_OPRF_KEY_SIGNATURE_INVALID: Contact OPRF key failed RSA/ML-DSA-44 verification."
            )
        }

        val decodedKemPub = Base64.getDecoder().decode(contactKey.publicKeyBase64.trim())
        val expiresMs = runCatching { Instant.parse(contactKey.expiresAt.trim()).toEpochMilli() }
            .getOrDefault(nowMs + 60 * 60 * 1000L)
        val cached = CachedContactOprfKey(
            keyId = contactKey.keyId.trim(),
            kemPublicKey = decodedKemPub,
            contactOprfPublicKeyBase64 = contactKey.contactOprfPublicKeyBase64.trim(),
            contactOprfVersion = contactKey.contactOprfVersion,
            expiresAtMs = expiresMs
        )
        cachedContactOprfKeys[cacheKey] = cached
        return cached
    }

    internal fun buildContactPqcOprfEnvelope(
        accountId: String,
        serverKeyId: String,
        serverKemPubKey: ByteArray,
        expectedContactOprfPublicKeyBase64: String,
        blindedPointsBase64: List<String>,
        oprfVersion: Int = 2,
        random: SecureRandom = CSPRNG
    ): ContactPqcOprfRequestContext {
        require(serverKemPubKey.size == MlKemEngine.PUBLIC_KEY_SIZE) {
            "Expected 1568-byte ML-KEM-1024 public key."
        }
        val normalizedAccount = accountId.trim().uppercase()
        val responseKey = ByteArray(AES_KEY_BYTES).also { random.nextBytes(it) }
        val requestNonce = ByteArray(16).also { random.nextBytes(it) }
        val b64 = Base64.getEncoder()

        val encap = MlKemEngine.encapsulate(serverKemPubKey, random)
        val aadContext = "$CONTACT_REQ_AAD_PREFIX$normalizedAccount|$serverKeyId"
        val reqKey = PqTreeKemEngine.hkdfSha3_512(encap.sharedSecret, null, aadContext, AES_KEY_BYTES)
        val innerJsonBytes = json.encodeToString(
            InnerContactOprfRequestPayload(
                oprfVersion = oprfVersion,
                blindedPoints = blindedPointsBase64,
                responseKeyBase64 = b64.encodeToString(responseKey),
                requestNonce = b64.encodeToString(requestNonce),
                issuedAtMillis = System.currentTimeMillis()
            )
        ).toByteArray(StandardCharsets.UTF_8)

        return try {
            val cipherEnvelope = encryptAesGcm(
                key = reqKey,
                plaintext = innerJsonBytes,
                aad = aadContext.toByteArray(StandardCharsets.UTF_8),
                random = random
            )
            ContactPqcOprfRequestContext(
                request = OprfBatchEvaluateRequest(
                    blindedPoints = null,
                    oprfVersion = null,
                    pqcEnvelopeVersion = PQC_ENVELOPE_VERSION,
                    serverKeyId = serverKeyId,
                    kemCiphertextBase64 = b64.encodeToString(encap.cipherText),
                    encryptedRequestBase64 = b64.encodeToString(cipherEnvelope)
                ),
                normalizedAccountId = normalizedAccount,
                serverKeyId = serverKeyId,
                expectedContactOprfPublicKeyBase64 = expectedContactOprfPublicKeyBase64.trim(),
                sharedSecretPq = encap.sharedSecret,
                responseKey = responseKey
            )
        } finally {
            SecureZeroizer.wipe(reqKey)
            SecureZeroizer.wipe(innerJsonBytes)
        }
    }

    internal fun decryptContactPqcOprfResponse(
        ctx: ContactPqcOprfRequestContext,
        response: OprfBatchEvaluateResponse,
        blindedPointsBase64: List<String>,
        expectedVersion: Int = 2
    ): OprfBatchEvaluateResponse {
        if (response.pqcEnvelopeVersion != PQC_ENVELOPE_VERSION || response.encryptedResponseBase64.isNullOrBlank()) {
            throw SecurityException("Contact OPRF response was not encrypted inside an ML-KEM-1024 envelope.")
        }
        if (response.serverKeyId != null && response.serverKeyId != ctx.serverKeyId) {
            throw SecurityException("Contact OPRF response keyId mismatch.")
        }

        val ikm = ByteArray(ctx.responseKey.size + ctx.sharedSecretPq.size)
        System.arraycopy(ctx.responseKey, 0, ikm, 0, ctx.responseKey.size)
        System.arraycopy(ctx.sharedSecretPq, 0, ikm, ctx.responseKey.size, ctx.sharedSecretPq.size)

        val aadContext = "$CONTACT_RESP_AAD_PREFIX${ctx.normalizedAccountId}|${ctx.serverKeyId}"
        val respKey = PqTreeKemEngine.hkdfSha3_512(ikm, null, aadContext, AES_KEY_BYTES)
        var plaintextJson: ByteArray? = null
        return try {
            val encryptedBytes = Base64.getDecoder().decode(response.encryptedResponseBase64.trim())
            plaintextJson = decryptAesGcm(
                key = respKey,
                envelope = encryptedBytes,
                aad = aadContext.toByteArray(StandardCharsets.UTF_8)
            )
            val plain = json.decodeFromString<OprfBatchEvaluateResponse>(String(plaintextJson, StandardCharsets.UTF_8))
            if (plain.evaluatedPoints.size != blindedPointsBase64.size) {
                throw SecurityException("Contact OPRF response batch count mismatch.")
            }
            if (expectedVersion >= 2) {
                if (plain.oprfVersion != 2) {
                    throw SecurityException("Unexpected Contact OPRF protocol version: ${plain.oprfVersion}")
                }
                val expectedPubBytes = Base64.getDecoder().decode(ctx.expectedContactOprfPublicKeyBase64)
                val actualPubBytes = runCatching {
                    Base64.getDecoder().decode(plain.contactOprfPublicKeyBase64.orEmpty().trim())
                }.getOrNull() ?: throw SecurityException("Contact OPRF response omitted contactOprfPublicKeyBase64.")
                if (!MessageDigest.isEqual(expectedPubBytes, actualPubBytes)) {
                    throw SecurityException("Contact OPRF K_pub in response does not match signed manifest K_pub.")
                }
                val dleqOk = OprfClient.verifyBatchDleqProof(
                    contactOprfPublicKeyBase64 = ctx.expectedContactOprfPublicKeyBase64,
                    blindedPointsBase64 = blindedPointsBase64,
                    evaluatedPointsBase64 = plain.evaluatedPoints,
                    proofCBase64 = plain.dleqProofCBase64.orEmpty(),
                    proofSBase64 = plain.dleqProofSBase64.orEmpty()
                )
                if (!dleqOk) {
                    throw SecurityException("OPRF_DLEQ_VERIFICATION_FAILED: Batched Chaum-Pedersen proof invalid.")
                }
            }
            plain
        } finally {
            SecureZeroizer.wipe(ikm)
            SecureZeroizer.wipe(respKey)
            plaintextJson?.let { SecureZeroizer.wipe(it) }
        }
    }

    /**
     * Evaluates a blinded OPRF challenge strictly wrapped inside the server's
     * verified ML-KEM-1024 public key + AES-256-GCM bidirectional envelope.
     */
    suspend fun evaluateWithPqcEnvelope(
        context: Context,
        service: IdentityApiService,
        accountId: String,
        scope: String,
        purpose: String,
        blindedPointBase64: String,
        duressBlindedPointBase64: String? = null
    ): Response<BackupOprfEvaluateResponse> {
        val canonicalAccountId = accountId.trim().uppercase()
        require(canonicalAccountId.isNotEmpty()) { "Authenticated accountId required for PQC OPRF evaluation." }

        val cacheKey = runCatching { NetworkModule.baseUrl }.getOrDefault("default")
        for (attempt in 0..1) {
            val serverKey = resolveVerifiedServerKemKey(context, service, cacheKey, forceRefresh = attempt > 0)
            val ctx = buildPqcOprfEnvelope(
                accountId = canonicalAccountId,
                serverKeyId = serverKey.keyId,
                serverKemPubKey = serverKey.publicKey,
                scope = scope,
                purpose = purpose,
                blindedPointBase64 = blindedPointBase64,
                duressBlindedPointBase64 = duressBlindedPointBase64
            )
            try {
                val res = service.evaluateBackupOprf(ctx.request)
                if (res.isSuccessful && res.body() != null) {
                    val plainBody = decryptPqcOprfResponse(ctx, res.body()!!)
                    return Response.success(plainBody, res.raw())
                }
                val errBody = res.errorBody()
                val errContentType = errBody?.contentType()
                val errText = errBody?.string().orEmpty()
                if (attempt == 0 && (res.code() == 409 || errText.contains("STALE_OPRF_KEM_KEY", ignoreCase = true))) {
                    cachedServerKemKeys.remove(cacheKey)
                    continue
                }
                return Response.error(res.code(), errText.toResponseBody(errContentType))
            } finally {
                ctx.wipe()
            }
        }
        throw SecurityException("OPRF server ML-KEM-1024 key rotation failed after retry.")
    }

    private suspend fun resolveVerifiedServerKemKey(
        context: Context,
        service: IdentityApiService,
        cacheKey: String,
        forceRefresh: Boolean
    ): CachedServerKemKey {
        val nowMs = System.currentTimeMillis()
        if (!forceRefresh) {
            cachedServerKemKeys[cacheKey]?.let { existing ->
                if (existing.expiresAtMs - KEY_REFRESH_BUFFER_MS > nowMs) {
                    return existing
                }
            }
        }

        val keyRes = service.getOprfEnclaveKey()
        if (!keyRes.isSuccessful || keyRes.body() == null) {
            throw SecurityException(
                "Unable to fetch server ML-KEM-1024 backup enclave key (HTTP ${keyRes.code()})."
            )
        }
        val jwksRes = service.getJwks()
        if (!jwksRes.isSuccessful || jwksRes.body() == null) {
            throw SecurityException(
                "Unable to fetch server JWKS for ML-KEM-1024 key verification (HTTP ${jwksRes.code()})."
            )
        }

        val enclaveKey = keyRes.body()!!
        if (!SignedManifestVerifier.verifyOprfEnclaveKey(context, enclaveKey, jwksRes.body()!!)) {
            throw SecurityException(
                "OPRF_KEM_SIGNATURE_INVALID: Server ML-KEM-1024 key failed RSA/ML-DSA-44 verification."
            )
        }

        val decodedPub = Base64.getDecoder().decode(enclaveKey.publicKeyBase64.trim())
        val expiresMs = runCatching { Instant.parse(enclaveKey.expiresAt.trim()).toEpochMilli() }
            .getOrDefault(nowMs + 60 * 60 * 1000L)
        val cached = CachedServerKemKey(
            keyId = enclaveKey.keyId.trim(),
            publicKey = decodedPub,
            expiresAtMs = expiresMs
        )
        cachedServerKemKeys[cacheKey] = cached
        return cached
    }

    internal fun buildPqcOprfEnvelope(
        accountId: String,
        serverKeyId: String,
        serverKemPubKey: ByteArray,
        scope: String,
        purpose: String,
        blindedPointBase64: String,
        duressBlindedPointBase64: String? = null,
        random: SecureRandom = CSPRNG
    ): PqcOprfRequestContext {
        require(serverKemPubKey.size == MlKemEngine.PUBLIC_KEY_SIZE) {
            "Expected 1568-byte ML-KEM-1024 public key."
        }
        val normalizedAccount = accountId.trim().uppercase()
        val responseKey = ByteArray(AES_KEY_BYTES).also { random.nextBytes(it) }
        val requestNonce = ByteArray(16).also { random.nextBytes(it) }
        val b64 = Base64.getEncoder()

        val encap = MlKemEngine.encapsulate(serverKemPubKey, random)
        val aadContext = "$REQ_AAD_PREFIX$normalizedAccount|$serverKeyId"
        val reqKey = PqTreeKemEngine.hkdfSha3_512(encap.sharedSecret, null, aadContext, AES_KEY_BYTES)
        val innerJsonBytes = json.encodeToString(
            InnerOprfRequestPayload(
                scope = scope.trim().uppercase(),
                purpose = purpose.trim().uppercase(),
                blindedPointBase64 = blindedPointBase64.trim(),
                duressBlindedPointBase64 = duressBlindedPointBase64?.trim(),
                responseKeyBase64 = b64.encodeToString(responseKey),
                requestNonce = b64.encodeToString(requestNonce),
                issuedAtMillis = System.currentTimeMillis()
            )
        ).toByteArray(StandardCharsets.UTF_8)

        return try {
            val cipherEnvelope = encryptAesGcm(
                key = reqKey,
                plaintext = innerJsonBytes,
                aad = aadContext.toByteArray(StandardCharsets.UTF_8),
                random = random
            )
            PqcOprfRequestContext(
                request = BackupOprfEvaluateRequest(
                    scope = null,
                    purpose = null,
                    blindedPointBase64 = null,
                    duressBlindedPointBase64 = null,
                    pqcEnvelopeVersion = PQC_ENVELOPE_VERSION,
                    serverKeyId = serverKeyId,
                    kemCiphertextBase64 = b64.encodeToString(encap.cipherText),
                    encryptedRequestBase64 = b64.encodeToString(cipherEnvelope)
                ),
                normalizedAccountId = normalizedAccount,
                serverKeyId = serverKeyId,
                sharedSecretPq = encap.sharedSecret,
                responseKey = responseKey
            )
        } finally {
            SecureZeroizer.wipe(reqKey)
            SecureZeroizer.wipe(innerJsonBytes)
        }
    }

    internal fun decryptPqcOprfResponse(
        ctx: PqcOprfRequestContext,
        response: BackupOprfEvaluateResponse
    ): BackupOprfEvaluateResponse {
        if (response.pqcEnvelopeVersion != PQC_ENVELOPE_VERSION || response.encryptedResponseBase64.isNullOrBlank()) {
            throw SecurityException("OPRF response was not encrypted inside an ML-KEM-1024 envelope.")
        }
        if (response.serverKeyId != null && response.serverKeyId != ctx.serverKeyId) {
            throw SecurityException("OPRF response keyId mismatch.")
        }

        val ikm = ByteArray(ctx.responseKey.size + ctx.sharedSecretPq.size)
        System.arraycopy(ctx.responseKey, 0, ikm, 0, ctx.responseKey.size)
        System.arraycopy(ctx.sharedSecretPq, 0, ikm, ctx.responseKey.size, ctx.sharedSecretPq.size)

        val aadContext = "$RESP_AAD_PREFIX${ctx.normalizedAccountId}|${ctx.serverKeyId}"
        val respKey = PqTreeKemEngine.hkdfSha3_512(ikm, null, aadContext, AES_KEY_BYTES)
        var plaintextJson: ByteArray? = null
        return try {
            val encryptedBytes = Base64.getDecoder().decode(response.encryptedResponseBase64.trim())
            plaintextJson = decryptAesGcm(
                key = respKey,
                envelope = encryptedBytes,
                aad = aadContext.toByteArray(StandardCharsets.UTF_8)
            )
            json.decodeFromString<BackupOprfEvaluateResponse>(String(plaintextJson, StandardCharsets.UTF_8))
        } finally {
            SecureZeroizer.wipe(ikm)
            SecureZeroizer.wipe(respKey)
            plaintextJson?.let { SecureZeroizer.wipe(it) }
        }
    }

    private fun encryptAesGcm(
        key: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray,
        random: SecureRandom
    ): ByteArray {
        val iv = ByteArray(GCM_IV_LEN).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(iv.size + ct.size).put(iv).put(ct).array()
    }

    private fun decryptAesGcm(
        key: ByteArray,
        envelope: ByteArray,
        aad: ByteArray
    ): ByteArray {
        require(envelope.size > GCM_IV_LEN + (GCM_TAG_BITS / 8)) { "Corrupted PQC OPRF envelope." }
        val bb = ByteBuffer.wrap(envelope)
        val iv = ByteArray(GCM_IV_LEN)
        bb.get(iv)
        val ct = ByteArray(bb.remaining())
        bb.get(ct)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    fun blindPin(scope: String, accountId: String, pin: String): BlindedPinChallenge {
        val cleanScope = scope.trim().uppercase()
        val cleanAccount = accountId.trim().uppercase()
        val cleanPin = pin.trim()
        require(cleanPin.isNotEmpty()) { "PIN cannot be blank." }

        val p = HashToCurveSecp256r1.hashToCurve("BACKUP-OPRF-V2:$cleanScope:$cleanAccount:$cleanPin")
        var r: BigInteger
        do {
            r = BigInteger(256, CSPRNG).mod(HashToCurveSecp256r1.CURVE_ORDER)
        } while (r == BigInteger.ZERO)

        val blindedPoint = p.multiply(r).normalize()
        val blindedB64 = Base64.getEncoder().encodeToString(blindedPoint.getEncoded(true))
        return BlindedPinChallenge(
            scope = cleanScope,
            normalizedAccountId = cleanAccount,
            normalizedPin = cleanPin,
            blindingScalar = r,
            blindedPointBase64 = blindedB64
        )
    }

    fun unblindPinChallenge(
        challenge: BlindedPinChallenge,
        evaluatedPointBase64: String
    ): OprfDerivedMaterials {
        val evaluatedBytes = Base64.getDecoder().decode(evaluatedPointBase64.trim())
        val b = HashToCurveSecp256r1.CURVE.decodePoint(evaluatedBytes)
        require(b != null && !b.isInfinity && b.isValid) {
            "Invalid Enclave OPRF point returned by server."
        }

        val rInv = challenge.blindingScalar.modInverse(HashToCurveSecp256r1.CURVE_ORDER)
        val unblinded = b.multiply(rInv).normalize()
        val unblindedCompressed = unblinded.getEncoded(true)

        return try {
            val wrapDigest = MessageDigest.getInstance("SHA-256")
            wrapDigest.update("LITHOQ-OPRF-KEYWRAP-V2|".toByteArray(StandardCharsets.UTF_8))
            wrapDigest.update(challenge.scope.toByteArray(StandardCharsets.UTF_8))
            wrapDigest.update('|'.code.toByte())
            wrapDigest.update(challenge.normalizedAccountId.toByteArray(StandardCharsets.UTF_8))
            wrapDigest.update('|'.code.toByte())
            wrapDigest.update(unblindedCompressed)
            val keyWrapSecret = wrapDigest.digest()

            val authPrefix = if (challenge.scope == SCOPE_DURESS) {
                "LITHOQ-OPRF-DURESS-V2|"
            } else {
                "LITHOQ-OPRF-AUTH-V2|"
            }
            val authDigest = MessageDigest.getInstance("SHA-256")
            authDigest.update(authPrefix.toByteArray(StandardCharsets.UTF_8))
            authDigest.update(challenge.scope.toByteArray(StandardCharsets.UTF_8))
            authDigest.update('|'.code.toByte())
            authDigest.update(challenge.normalizedAccountId.toByteArray(StandardCharsets.UTF_8))
            authDigest.update('|'.code.toByte())
            authDigest.update(unblindedCompressed)
            val authProofB64 = Base64.getEncoder().encodeToString(authDigest.digest())

            OprfDerivedMaterials(
                keyWrapSecret = keyWrapSecret,
                authProofBase64 = authProofB64
            )
        } finally {
            SecureZeroizer.wipe(unblindedCompressed)
        }
    }
}
