package app.platform.client.core.network.api

import android.content.Context
import app.platform.client.core.crypto.pow.HashcashSolver
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.PeerIdentityTrustDao
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.network.transport.TransportMode
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.core.security.storage.FailClosedEncryptedPrefs
import app.platform.client.core.session.SessionManager
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Arrays
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sovereign Zero-S3 N-Chunk File Vault API (Port 8083).
 *
 * Security invariants enforced by client + :8083:
 * - Zero plaintext MIME types, filenames, or real unpadded byte counts leave the device.
 * - Upload /init uses an unlinkable Chaumian RSA Blind Voucher (X-Blind-Voucher), ZERO JWT.
 * - Chunk PUT and /finalize use an ephemeral opaque X-Upload-Session scoped only to blobId.
 * - Download/Status/Consume carry ONLY X-Download-Token + bound X-Download-PoP (ZERO JWT/DPoP/Device-Id).
 */
interface FileApiService {

    @GET("/api/{apiVersion}/files/capabilities")
    suspend fun getCapabilities(
        @Path("apiVersion") apiVersion: String = "v2"
    ): Response<VaultCapabilitiesResponse>

    @GET("/api/v1/files/pow/challenge")
    suspend fun getPowChallenge(): Response<FilePowChallengeResponse>

    @GET("/api/{apiVersion}/files/pow/challenge")
    suspend fun getPowChallengeForVersion(
        @Path("apiVersion") apiVersion: String
    ): Response<FilePowChallengeResponse>

    @POST("/api/v1/files/init")
    suspend fun initUpload(
        @Header("X-Blind-Voucher") blindVoucher: String? = null,
        @Body request: InitFileUploadRequest,
        @Header("Authorization") bearerFallback: String? = null
    ): Response<InitFileUploadResponse>

    @POST("/api/{apiVersion}/files/init")
    suspend fun initUploadVersioned(
        @Path("apiVersion") apiVersion: String,
        @Header("X-Blind-Voucher") blindVoucher: String? = null,
        @Body request: InitFileUploadRequest,
        @Header("Authorization") bearerFallback: String? = null,
        @Header("X-PoW-Challenge-Id") powChallengeId: String? = null,
        @Header("X-PoW-Nonce") powNonce: String? = null
    ): Response<InitFileUploadResponse>

    @PUT("/api/v1/files/{blobId}/chunks/{chunkIndex}")
    suspend fun uploadChunk(
        @Path("blobId") blobId: String,
        @Path("chunkIndex") chunkIndex: Int,
        @Header("X-Chunk-Sha256") chunkSha256Hex: String,
        @Header("X-Upload-Session") uploadSessionToken: String? = null,
        @Body chunkBody: RequestBody,
        @Header("Authorization") bearerFallback: String? = null
    ): Response<ChunkUploadResponse>

    @PUT("/api/{apiVersion}/files/{blobId}/chunks/{chunkIndex}")
    suspend fun uploadChunkVersioned(
        @Path("apiVersion") apiVersion: String,
        @Path("blobId") blobId: String,
        @Path("chunkIndex") chunkIndex: Int,
        @Header("X-Chunk-Sha256") chunkSha256Hex: String,
        @Header("X-Upload-Session") uploadSessionToken: String? = null,
        @Body chunkBody: RequestBody,
        @Header("Authorization") bearerFallback: String? = null
    ): Response<ChunkUploadResponse>

    @POST("/api/v1/files/{blobId}/finalize")
    suspend fun finalizeUpload(
        @Path("blobId") blobId: String,
        @Header("X-Upload-Session") uploadSessionToken: String? = null,
        @Body request: FinalizeFileUploadRequest,
        @Header("Authorization") bearerFallback: String? = null
    ): Response<BlobActionResponse>

    @POST("/api/{apiVersion}/files/{blobId}/finalize")
    suspend fun finalizeUploadVersioned(
        @Path("apiVersion") apiVersion: String,
        @Path("blobId") blobId: String,
        @Header("X-Upload-Session") uploadSessionToken: String? = null,
        @Body request: FinalizeFileUploadRequest,
        @Header("Authorization") bearerFallback: String? = null
    ): Response<BlobActionResponse>

    @GET("/api/v1/files/{blobId}/status")
    suspend fun getBlobStatus(
        @Path("blobId") blobId: String,
        @Header("X-Download-Token") downloadToken: String,
        @Header("X-Download-PoP") downloadPop: String? = null
    ): Response<BlobStatusResponse>

    @GET("/api/{apiVersion}/files/{blobId}/status")
    suspend fun getBlobStatusVersioned(
        @Path("apiVersion") apiVersion: String,
        @Path("blobId") blobId: String,
        @Header("X-Download-Token") downloadToken: String,
        @Header("X-Download-PoP") downloadPop: String? = null
    ): Response<BlobStatusResponse>

    @Streaming
    @GET("/api/v1/files/{blobId}/chunks/{chunkIndex}")
    suspend fun downloadChunk(
        @Path("blobId") blobId: String,
        @Path("chunkIndex") chunkIndex: Int,
        @Header("X-Download-Token") downloadToken: String,
        @Header("X-Download-PoP") downloadPop: String? = null
    ): Response<ResponseBody>

    @Streaming
    @GET("/api/{apiVersion}/files/{blobId}/chunks/{chunkIndex}")
    suspend fun downloadChunkVersioned(
        @Path("apiVersion") apiVersion: String,
        @Path("blobId") blobId: String,
        @Path("chunkIndex") chunkIndex: Int,
        @Header("X-Download-Token") downloadToken: String,
        @Header("X-Download-PoP") downloadPop: String? = null
    ): Response<ResponseBody>

    @POST("/api/v1/files/{blobId}/consume")
    suspend fun consumeAndShred(
        @Path("blobId") blobId: String,
        @Header("X-Download-Token") downloadToken: String? = null,
        @Header("X-Download-PoP") downloadPop: String? = null,
        @Header("X-Shred-Token") shredToken: String? = null
    ): Response<BlobActionResponse>

    @POST("/api/{apiVersion}/files/{blobId}/consume")
    suspend fun consumeAndShredVersioned(
        @Path("apiVersion") apiVersion: String,
        @Path("blobId") blobId: String,
        @Header("X-Download-Token") downloadToken: String? = null,
        @Header("X-Download-PoP") downloadPop: String? = null,
        @Header("X-Shred-Token") shredToken: String? = null
    ): Response<BlobActionResponse>
}

// =============================================================================
// :8083 File Vault DTOs (Matches app.platform.file.model.VaultDtos 1:1)
// =============================================================================

@Serializable
data class InitFileUploadRequest(
    val blobId: String,
    val paddedChunks: Int,
    val chunkSizeBytes: Int = SovereignChunkCrypto.CHUNK_CIPHERTEXT_BYTES,
    val downloadAuthVerifierHex: String,
    val merkleRootHex: String? = null,
    val maxDownloads: Int = 1,
    val ttlMinutes: Int = 60,
    val blobKind: String = "EPHEMERAL_TRANSFER",
    val shredAuthVerifierHex: String? = null
)

@Serializable
data class InitFileUploadResponse(
    val blobId: String,
    val paddedChunks: Int,
    val maxChunkSizeBytes: Int,
    val storageTier: String,
    val expiresAt: String,
    val status: String,
    val uploadSessionToken: String? = null
)

@Serializable
data class ChunkUploadResponse(
    val blobId: String,
    val chunkIndex: Int,
    val receivedBytes: Int,
    val chunkSha256Hex: String,
    val uploadedCount: Int,
    val totalChunks: Int,
    val status: String
)

@Serializable
data class FinalizeFileUploadRequest(
    val merkleRootHex: String
)

@Serializable
data class BlobStatusResponse(
    val blobId: String,
    val status: String,
    val paddedChunks: Int,
    val receivedChunks: List<Int> = emptyList(),
    val missingChunks: List<Int> = emptyList(),
    val downloadsRemaining: Int = 0,
    val merkleRootHex: String? = null,
    val expiresAt: String? = null
)

@Serializable
data class BlobActionResponse(
    val blobId: String,
    val status: String,
    val message: String
)

@Serializable
data class FilePowChallengeResponse(
    val challengeId: String,
    val challenge: String,
    val difficulty: Int,
    val prefix: String,
    val expiresInSeconds: Long,
    val instruction: String? = null
)

@Serializable
data class VaultCapabilitiesResponse(
    val preferredApiVersion: String = "v1",
    val supportedApiVersions: List<String> = listOf("v1"),
    val maxChunkSizeBytes: Int = SovereignChunkCrypto.CHUNK_CIPHERTEXT_BYTES,
    val maxFileBytes: Long = 104_857_600L,
    val maxChunks: Int = 200,
    val coarseBuckets: List<Int> = listOf(1, 2, 4, 8, 16, 32, 64, 128, 200),
    val enforceCoarseBuckets: Boolean = true,
    val enforceExactChunkSize: Boolean = true,
    val ephemeralDefaultTtlMinutes: Int = 60,
    val ephemeralMaxTtlMinutes: Int = 1440,
    val avatarDefaultTtlMinutes: Int = 64_800,
    val avatarMaxTtlMinutes: Int = 129_600,
    val avatarMaxChunks: Int = 1,
    val powEnabled: Boolean = false,
    val storageFormatVersion: Int = 1
)

object FileVaultCapabilityNegotiator {
    val CLIENT_SUPPORTED_VERSIONS: List<String> = listOf("v2", "v1")
    val DEFAULT_LEGACY_V1 = VaultCapabilitiesResponse(
        preferredApiVersion = "v1",
        supportedApiVersions = listOf("v1")
    )

    fun normalizeVersion(version: String?): String {
        return when (version?.trim()?.lowercase()) {
            "v2" -> "v2"
            else -> "v1"
        }
    }

    fun selectApiVersion(capabilities: VaultCapabilitiesResponse?): String {
        if (capabilities == null) return "v1"
        val serverVersions = capabilities.supportedApiVersions
            .map { it.trim().lowercase() }
            .toSet()
        val preferred = capabilities.preferredApiVersion.trim().lowercase()
        if (preferred in CLIENT_SUPPORTED_VERSIONS && preferred in serverVersions) {
            return preferred
        }
        return CLIENT_SUPPORTED_VERSIONS.firstOrNull { it in serverVersions } ?: "v1"
    }

    fun buildVersionedPath(apiVersion: String, suffix: String): String {
        val ver = normalizeVersion(apiVersion)
        val cleanSuffix = suffix.trim().removePrefix("/")
        return "/api/$ver/files/$cleanSuffix"
    }
}

/**
 * Metadata carried strictly INSIDE the encrypted PQ-Double-Ratchet message payload.
 * Never transmitted to messaging-service (:8082) or file-service (:8083).
 */
@Serializable
data class EncryptedPointerEnvelope(
    val v: Int = 2,
    val n: Int,
    val p: Int,
    val sz: Long,
    val iv: String,
    val ct: String,
    val u: String = "",
    val tb: String = "",
    val dur: Long = 0L,
    val wf: String = "",
    val vo: Boolean = false,
    val fp: Boolean = false,
    val cr: String = "",
    val cs: String = "",
    val fw: String = "",
    val fs: String = ""
)

data class MediaProvenanceResult(
    val accepted: Boolean,
    val reason: String = "",
    val isSignedV3: Boolean = false,
    val isForwarded: Boolean = false
)

data class ParsedMediaDescriptor(
    val isV2: Boolean,
    val mimeType: String,
    val blobId: String,
    val downloadToken: String,
    val fileMasterKeyB64: String,
    val merkleRootHex: String,
    val fileName: String,
    val envelope: EncryptedPointerEnvelope? = null,
    val legacyDownloadUrl: String = ""
)

enum class FileTransferFailureReason {
    FILE_TOO_LARGE,
    EMPTY_OR_UNREADABLE,
    UNSUPPORTED_OR_CORRUPT_MEDIA,
    CHAT_RESTRICTED_OR_MIC_DENIED,
    CONNECTION_LOST_OR_TIMEOUT,
    PRIVATE_ROUTE_UNAVAILABLE,
    SERVER_BUSY_OR_RATE_LIMITED,
    SESSION_EXPIRED_OR_DELIVERY_FAILED,
    DEVICE_STORAGE_FULL,
    FILE_EXPIRED_OR_CONSUMED,
    SAFETY_CHECK_FAILED,
    NO_VIEWER_APP,
    UNKNOWN_TRANSFER_ERROR
}

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD
}

enum class TransferStatus {
    PREPARING,
    ACTIVE,
    AUTO_RETRYING,
    PAUSED,
    FAILED,
    COMPLETED
}

data class MediaTransferProgress(
    val transferKey: String,
    val direction: TransferDirection,
    val status: TransferStatus,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val retryInSeconds: Int = 0,
    val fileName: String = "",
    val canResume: Boolean = false
) {
    val progressFraction: Float
        get() = when {
            status == TransferStatus.COMPLETED -> 1f
            totalBytes <= 0L -> 0f
            else -> (bytesTransferred.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }

    val percentInt: Int
        get() = (progressFraction * 100f).toInt().coerceIn(0, 100)
}

class FileTransferException(
    val reason: FileTransferFailureReason,
    message: String,
    val httpStatus: Int? = null,
    val retryAfterSeconds: Int? = null,
    cause: Throwable? = null
) : IOException(message, cause)

sealed interface BlobStatusLookupResult {
    data class Alive(val status: BlobStatusResponse) : BlobStatusLookupResult
    data object ExpiredOrMissing : BlobStatusLookupResult
    data class RateLimited(val retryAfterSeconds: Int) : BlobStatusLookupResult
    data object TransientUnavailable : BlobStatusLookupResult
}

/**
 * Client-side rate limiter and server `Retry-After` cooldown coordinator for file transfers.
 *
 * Prevents accidental rapid-tap loops, protects `/status` and `/init` endpoints from client bursts,
 * and enforces server `Retry-After` backoff windows across direct and Sphinx-tunneled requests.
 */
object FileTransferRateLimiter {
    private const val MAX_SERVER_COOLDOWN_SEC = 3600
    private const val INIT_WINDOW_MS = 60_000L
    private const val MAX_INITS_PER_MINUTE = 10

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    private val cooldownUntilByScope = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lastTapByScope = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val initTimestamps = ArrayDeque<Long>()

    fun recordServerRateLimit(scope: String, retryAfterSeconds: Int?) {
        val waitSec = (retryAfterSeconds ?: 15).coerceIn(1, MAX_SERVER_COOLDOWN_SEC)
        val until = clockMs() + waitSec * 1000L
        cooldownUntilByScope.merge(scope, until) { old, new -> maxOf(old, new) }
    }

    fun remainingCooldownSeconds(scope: String): Int {
        val until = cooldownUntilByScope[scope] ?: return 0
        val remainingMs = until - clockMs()
        if (remainingMs <= 0L) {
            cooldownUntilByScope.remove(scope, until)
            return 0
        }
        return ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    fun maxCooldownSeconds(vararg scopes: String): Int {
        var maxSec = 0
        for (scope in scopes) {
            val sec = remainingCooldownSeconds(scope)
            if (sec > maxSec) maxSec = sec
        }
        return maxSec
    }

    fun tryAcquireActionTap(scope: String, minIntervalMs: Long = 1_500L): Boolean {
        val now = clockMs()
        var acquired = false
        lastTapByScope.compute(scope) { _, prev ->
            if (prev == null || (now - prev) >= minIntervalMs) {
                acquired = true
                now
            } else {
                prev
            }
        }
        return acquired
    }

    fun tryAcquireInitSlot(): Int {
        val now = clockMs()
        synchronized(initTimestamps) {
            while (initTimestamps.isNotEmpty() && (now - initTimestamps.first()) >= INIT_WINDOW_MS) {
                initTimestamps.removeFirst()
            }
            if (initTimestamps.size >= MAX_INITS_PER_MINUTE) {
                val oldest = initTimestamps.first()
                val waitMs = (oldest + INIT_WINDOW_MS - now).coerceAtLeast(1_000L)
                return ((waitMs + 999L) / 1000L).toInt().coerceAtLeast(1)
            }
            initTimestamps.addLast(now)
            return 0
        }
    }

    fun reset() {
        cooldownUntilByScope.clear()
        lastTapByScope.clear()
        synchronized(initTimestamps) {
            initTimestamps.clear()
        }
    }
}

/**
 * Client-Side Zero Server-Knowledge STREAM Chunk Cryptography.
 *
 * Uses native Android JCA hardware AES-256-GCM + SHA-256 (never "BC" on bulk bytes)
 * to achieve >=128-bit post-quantum symmetric strength without thermal throttling.
 */
object SovereignChunkCrypto {

    const val CHUNK_PLAINTEXT_BYTES: Int = 524_288   // 512 KB plaintext payload per chunk
    const val GCM_TAG_BYTES: Int = 16
    const val CHUNK_CIPHERTEXT_BYTES: Int = CHUNK_PLAINTEXT_BYTES + GCM_TAG_BYTES // 524,304 B exact
    const val MAX_CHUNKS: Int = 200
    const val MAX_FILE_BYTES: Long = 104_857_600L    // 100 MB ceiling
    const val ROOT_KEY_BYTES: Int = 32               // 256-bit floor (PQ-safe symmetric)
    const val BASE_NONCE_BYTES: Int = 7              // 7B base + 4B index + 1B finalFlag = 12B GCM IV

    private const val GCM_TAG_BITS = 128
    private val secureRandom = SecureRandom()
    private val compactJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    data class FileSessionSecrets(
        val blobId: UUID,
        val fileMasterKey: ByteArray,
        val baseNonce: ByteArray,
        val storageCapSecretToken: String,
        val downloadAuthVerifierHex: String
    ) {
        fun wipeSensitive() {
            SecureZeroizer.wipe(fileMasterKey)
            SecureZeroizer.wipe(baseNonce)
        }
    }

    data class EncryptedChunkOutput(
        val cipherBytes: ByteArray,
        val leafHashBytes: ByteArray,
        val leafHashHex: String
    )

    /**
     * Generates a fresh 256-bit blobRootSecret and derives two isolated keys via HKDF-SHA256:
     * - fileMasterKey (stays inside E2EE chat pointer only)
     * - storageCapSecret (token for :8083 download auth; server stores only SHA-256(token))
     */
    fun createSessionSecrets(blobId: UUID = UUID.randomUUID()): FileSessionSecrets {
        val rootSecret = ByteArray(ROOT_KEY_BYTES)
        val baseNonce = ByteArray(BASE_NONCE_BYTES)
        secureRandom.nextBytes(rootSecret)
        secureRandom.nextBytes(baseNonce)

        val salt = uuidToBytes(blobId)
        try {
            val fileMasterKey = hkdfSha256(
                ikm = rootSecret,
                salt = salt,
                info = "lithoq-file-e2ee-v1".toByteArray(StandardCharsets.UTF_8),
                length = ROOT_KEY_BYTES
            )
            val storageCapBytes = hkdfSha256(
                ikm = rootSecret,
                salt = salt,
                info = "lithoq-storage-cap-v1".toByteArray(StandardCharsets.UTF_8),
                length = ROOT_KEY_BYTES
            )
            val downloadToken = Base64.getUrlEncoder().withoutPadding().encodeToString(storageCapBytes)
            SecureZeroizer.wipe(storageCapBytes)

            val verifierHex = sha256Hex(downloadToken.toByteArray(StandardCharsets.UTF_8))
            return FileSessionSecrets(blobId, fileMasterKey, baseNonce, downloadToken, verifierHex)
        } finally {
            SecureZeroizer.wipe(rootSecret)
        }
    }

    val EXPONENTIAL_CHUNK_BUCKETS: IntArray = intArrayOf(1, 2, 4, 8, 16, 32, 64, 128, MAX_CHUNKS)

    /**
     * Coarse exponential bucket padding: keeps small payloads (<= 512 KB) at 1 uniform
     * chunk and rounds larger files up to {1, 2, 4, 8, 16, 32, 64, 128, 200} cover chunks
     * (e.g., 19 real chunks -> 32 padded total chunks) so chunk counts hide tight byte ranges.
     */
    fun computeCoarseBucketChunks(realChunks: Int): Int {
        require(realChunks in 1..MAX_CHUNKS) { "realChunks ($realChunks) must be in 1..$MAX_CHUNKS" }
        return EXPONENTIAL_CHUNK_BUCKETS.firstOrNull { it >= realChunks } ?: MAX_CHUNKS
    }

    /**
     * Padmé bucket calculation (~5-12% max chaff overhead, capped at MAX_CHUNKS = 200).
     */
    fun computePadmeChunks(realChunks: Int): Int {
        require(realChunks in 1..MAX_CHUNKS) { "realChunks ($realChunks) must be in 1..$MAX_CHUNKS" }
        if (realChunks <= 2) return realChunks
        val e = 31 - Integer.numberOfLeadingZeros(realChunks)
        val s = 32 - Integer.numberOfLeadingZeros(e)
        val z = e - s
        if (z <= 0) return realChunks
        val mask = (1 shl z) - 1
        val padded = (realChunks + mask) and mask.inv()
        return minOf(MAX_CHUNKS, maxOf(realChunks, padded))
    }

    /**
     * Encrypts 1 chunk (up to 524,288 plaintext bytes) using:
     *   K_i     = HKDF(fileMasterKey, salt=blobId, info="chunk-key" || uint32BE(i))
     *   Nonce_i = baseNonce(7B) || uint32BE(i)(4B) || finalFlag(1B)   [12B standard AES-GCM IV]
     *   AAD_i   = blobId(16B) || uint32BE(N)(4B) || uint32BE(i)(4B) || finalFlag(1B)
     * Output is strictly 524,304 headerless random-looking bytes (no magic headers).
     */
    fun encryptChunk(
        blobId: UUID,
        fileMasterKey: ByteArray,
        baseNonce: ByteArray,
        realChunks: Int,
        chunkIndex: Int,
        plainSlice: ByteArray,
        sliceLength: Int
    ): EncryptedChunkOutput {
        require(fileMasterKey.size == ROOT_KEY_BYTES) { "Requires 256-bit (32-byte) fileMasterKey." }
        require(baseNonce.size == BASE_NONCE_BYTES) { "Requires 7-byte baseNonce." }
        require(chunkIndex in 0 until realChunks) { "chunkIndex out of bounds for realChunks." }
        require(sliceLength in 0..CHUNK_PLAINTEXT_BYTES) { "sliceLength exceeds 512 KB chunk budget." }

        val isFinal = chunkIndex == (realChunks - 1)
        val finalFlag: Byte = if (isFinal) 0x01 else 0x00

        val paddedPlain = ByteArray(CHUNK_PLAINTEXT_BYTES)
        if (sliceLength > 0) {
            System.arraycopy(plainSlice, 0, paddedPlain, 0, sliceLength)
        }

        val salt = uuidToBytes(blobId)
        val chunkKey = hkdfSha256(fileMasterKey, salt, chunkKeyInfo(chunkIndex), ROOT_KEY_BYTES)
        val nonce = buildStreamNonce(baseNonce, chunkIndex, finalFlag)
        val aad = buildStreamAad(blobId, realChunks, chunkIndex, finalFlag)

        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(chunkKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            val cipherBytes = cipher.doFinal(paddedPlain)
            val leaf = MessageDigest.getInstance("SHA-256").digest(cipherBytes)
            return EncryptedChunkOutput(cipherBytes, leaf, bytesToHex(leaf))
        } finally {
            SecureZeroizer.wipe(paddedPlain)
            SecureZeroizer.wipe(chunkKey)
            SecureZeroizer.wipe(nonce)
        }
    }

    /**
     * Generates uniform headerless CSPRNG chaff chunk (524,304 bytes) for Padmé tail indices N..P-1.
     */
    fun generateChaffChunk(): EncryptedChunkOutput {
        val chaff = ByteArray(CHUNK_CIPHERTEXT_BYTES)
        secureRandom.nextBytes(chaff)
        val leaf = MessageDigest.getInstance("SHA-256").digest(chaff)
        return EncryptedChunkOutput(chaff, leaf, bytesToHex(leaf))
    }

    /**
     * Decrypts 1 chunk verifying K_i, 12B Nonce_i, and 25B STREAM AAD (ordering, truncation, splicing).
     */
    fun decryptChunk(
        blobId: UUID,
        fileMasterKey: ByteArray,
        baseNonce: ByteArray,
        realChunks: Int,
        chunkIndex: Int,
        cipherBytes: ByteArray
    ): ByteArray {
        require(fileMasterKey.size == ROOT_KEY_BYTES) { "Requires 256-bit (32-byte) fileMasterKey." }
        require(baseNonce.size == BASE_NONCE_BYTES) { "Requires 7-byte baseNonce." }
        require(chunkIndex in 0 until realChunks) { "chunkIndex out of bounds for realChunks." }

        val finalFlag: Byte = if (chunkIndex == (realChunks - 1)) 0x01 else 0x00
        val salt = uuidToBytes(blobId)
        val chunkKey = hkdfSha256(fileMasterKey, salt, chunkKeyInfo(chunkIndex), ROOT_KEY_BYTES)
        val nonce = buildStreamNonce(baseNonce, chunkIndex, finalFlag)
        val aad = buildStreamAad(blobId, realChunks, chunkIndex, finalFlag)

        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(chunkKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
            cipher.updateAAD(aad)
            return cipher.doFinal(cipherBytes)
        } finally {
            SecureZeroizer.wipe(chunkKey)
            SecureZeroizer.wipe(nonce)
        }
    }

    /**
     * Canonical binary SHA-256 Merkle root matching file-service (:8083).
     */
    fun computeMerkleRootHex(leafHashes: List<ByteArray>): String {
        require(leafHashes.isNotEmpty()) { "Merkle tree requires at least one leaf hash." }
        val md = MessageDigest.getInstance("SHA-256")
        var level = leafHashes.toMutableList()
        while (level.size > 1) {
            if (level.size % 2 != 0) {
                level.add(level.last())
            }
            val next = ArrayList<ByteArray>(level.size / 2)
            var i = 0
            while (i < level.size) {
                md.reset()
                md.update(level[i])
                md.update(level[i + 1])
                next.add(md.digest())
                i += 2
            }
            level = next
        }
        return bytesToHex(level[0])
    }

    /**
     * Key-Commitment Tag preventing Invisible Salamanders across recipients:
     * HMAC-SHA256(fileMasterKey, "lithoq-commit-v1" || blobId || N || P || merkleRoot).
     */
    fun computeCommitTagHex(
        fileMasterKey: ByteArray,
        blobId: UUID,
        realChunks: Int,
        paddedChunks: Int,
        merkleRootHex: String
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(fileMasterKey, "HmacSHA256"))
        val label = "lithoq-commit-v1".toByteArray(StandardCharsets.UTF_8)
        val meta = ByteBuffer.allocate(24)
            .put(uuidToBytes(blobId))
            .putInt(realChunks)
            .putInt(paddedChunks)
            .array()
        mac.update(label)
        mac.update(meta)
        mac.update(hexToBytes(merkleRootHex))
        return bytesToHex(mac.doFinal())
    }

    fun computeCommitTagHexV3(
        fileMasterKey: ByteArray,
        blobId: UUID,
        realChunks: Int,
        paddedChunks: Int,
        totalPlainBytes: Long,
        mimeType: String,
        viewOnce: Boolean,
        flattenPdf: Boolean,
        merkleRootHex: String
    ): String {
        val vo01 = if (viewOnce) 1 else 0
        val fp01 = if (flattenPdf) 1 else 0
        val safeMime = mimeType.trim().replace(":", "_").lowercase(Locale.ROOT)
        val canonical = "lithoq-commit-v3|${blobId.toString().lowercase(Locale.ROOT)}|" +
            "$realChunks|$paddedChunks|$totalPlainBytes|$safeMime|$vo01|$fp01|" +
            merkleRootHex.trim().lowercase(Locale.ROOT)
        return hmacSha3_512Hex(fileMasterKey, canonical.toByteArray(StandardCharsets.UTF_8))
    }

    fun verifyCommitTag(
        fileMasterKey: ByteArray,
        blobId: UUID,
        realChunks: Int,
        paddedChunks: Int,
        merkleRootHex: String,
        expectedCommitTagHex: String,
        envelopeVersion: Int = 2,
        totalPlainBytes: Long = 0L,
        mimeType: String = "",
        viewOnce: Boolean = false,
        flattenPdf: Boolean = false
    ): Boolean {
        val actual = if (envelopeVersion >= 3) {
            if (expectedCommitTagHex.trim().length != 128) return false
            computeCommitTagHexV3(
                fileMasterKey = fileMasterKey,
                blobId = blobId,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                totalPlainBytes = totalPlainBytes,
                mimeType = mimeType,
                viewOnce = viewOnce,
                flattenPdf = flattenPdf,
                merkleRootHex = merkleRootHex
            ).toByteArray(StandardCharsets.UTF_8)
        } else {
            computeCommitTagHex(fileMasterKey, blobId, realChunks, paddedChunks, merkleRootHex)
                .toByteArray(StandardCharsets.UTF_8)
        }
        val expected = expectedCommitTagHex.trim().lowercase(Locale.ROOT).toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(actual, expected)
    }

    /**
     * Streams N encrypted 512 KB chunks directly to [output] without allocating the entire
     * file in heap, verifying commitTag, per-chunk STREAM AAD + GCM tag, exact plaintext size,
     * and binary SHA-256 Merkle root (when unpadded) before returning true.
     */
    suspend fun decryptChunksStreaming(
        blobId: UUID,
        fileMasterKey: ByteArray,
        baseNonce: ByteArray,
        realChunks: Int,
        paddedChunks: Int,
        totalPlainBytes: Long,
        merkleRootHex: String,
        expectedCommitTagHex: String,
        output: java.io.OutputStream,
        fetchChunk: suspend (chunkIndex: Int) -> ByteArray?
    ): Boolean {
        return try {
            decryptChunksStreamingChecked(
                blobId = blobId,
                fileMasterKey = fileMasterKey,
                baseNonce = baseNonce,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                totalPlainBytes = totalPlainBytes,
                merkleRootHex = merkleRootHex,
                expectedCommitTagHex = expectedCommitTagHex,
                output = output,
                fetchChunk = { idx ->
                    fetchChunk(idx) ?: throw FileTransferException(
                        FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
                        "Chunk $idx unavailable"
                    )
                }
            )
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Resumable streaming decryptor throwing typed [FileTransferException] reasons:
     * validates commitTag up front, resumes cleanly from [startChunkIndex] with [initialLeafHashes],
     * verifies per-chunk STREAM AAD + AES-256-GCM tag, invokes [onChunkVerified] per verified chunk,
     * and verifies full binary Merkle root before returning.
     */
    suspend fun decryptChunksStreamingChecked(
        blobId: UUID,
        fileMasterKey: ByteArray,
        baseNonce: ByteArray,
        realChunks: Int,
        paddedChunks: Int,
        totalPlainBytes: Long,
        merkleRootHex: String,
        expectedCommitTagHex: String,
        output: java.io.OutputStream,
        startChunkIndex: Int = 0,
        initialLeafHashes: List<ByteArray> = emptyList(),
        onChunkVerified: (suspend (chunkIndex: Int, leafHashBytes: ByteArray, bytesDecryptedSoFar: Long) -> Unit)? = null,
        fetchChunk: suspend (chunkIndex: Int) -> ByteArray
    ) = decryptChunksStreamingChecked(
        blobId = blobId,
        fileMasterKey = fileMasterKey,
        baseNonce = baseNonce,
        realChunks = realChunks,
        paddedChunks = paddedChunks,
        totalPlainBytes = totalPlainBytes,
        merkleRootHex = merkleRootHex,
        expectedCommitTagHex = expectedCommitTagHex,
        envelopeVersion = 2,
        mimeType = "",
        viewOnce = false,
        flattenPdf = false,
        output = output,
        startChunkIndex = startChunkIndex,
        initialLeafHashes = initialLeafHashes,
        onChunkVerified = onChunkVerified,
        fetchChunk = fetchChunk
    )

    suspend fun decryptChunksStreamingChecked(
        blobId: UUID,
        fileMasterKey: ByteArray,
        baseNonce: ByteArray,
        realChunks: Int,
        paddedChunks: Int,
        totalPlainBytes: Long,
        merkleRootHex: String,
        expectedCommitTagHex: String,
        envelopeVersion: Int,
        mimeType: String,
        viewOnce: Boolean,
        flattenPdf: Boolean,
        output: java.io.OutputStream,
        startChunkIndex: Int = 0,
        initialLeafHashes: List<ByteArray> = emptyList(),
        onChunkVerified: (suspend (chunkIndex: Int, leafHashBytes: ByteArray, bytesDecryptedSoFar: Long) -> Unit)? = null,
        fetchChunk: suspend (chunkIndex: Int) -> ByteArray
    ) {
        if (totalPlainBytes <= 0L || totalPlainBytes > MAX_FILE_BYTES) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Invalid file length")
        }
        if (realChunks !in 1..MAX_CHUNKS || paddedChunks !in realChunks..MAX_CHUNKS) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Invalid chunk count")
        }
        if (fileMasterKey.size != ROOT_KEY_BYTES || baseNonce.size != BASE_NONCE_BYTES) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Invalid decryption keys")
        }
        if (startChunkIndex !in 0..realChunks || initialLeafHashes.size != startChunkIndex) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Invalid resume checkpoint")
        }

        val expectedChunks = ((totalPlainBytes + CHUNK_PLAINTEXT_BYTES - 1L) / CHUNK_PLAINTEXT_BYTES).toInt()
        if (realChunks != expectedChunks) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Chunk/size mismatch")
        }

        if (!verifyCommitTag(
                fileMasterKey = fileMasterKey,
                blobId = blobId,
                realChunks = realChunks,
                paddedChunks = paddedChunks,
                merkleRootHex = merkleRootHex,
                expectedCommitTagHex = expectedCommitTagHex,
                envelopeVersion = envelopeVersion,
                totalPlainBytes = totalPlainBytes,
                mimeType = mimeType,
                viewOnce = viewOnce,
                flattenPdf = flattenPdf
            )
        ) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Commit verification failed")
        }

        val alreadyWritten = startChunkIndex.toLong() * CHUNK_PLAINTEXT_BYTES.toLong()
        if (alreadyWritten > totalPlainBytes) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Resume offset overflow")
        }

        val sha256 = MessageDigest.getInstance("SHA-256")
        val trackLeaves = realChunks == paddedChunks
        val downloadedLeaves = if (trackLeaves) {
            ArrayList<ByteArray>(realChunks).apply {
                for (existingLeaf in initialLeafHashes) {
                    if (existingLeaf.size != 32) {
                        throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Corrupt saved leaf")
                    }
                    add(existingLeaf)
                }
            }
        } else {
            null
        }
        var remaining = totalPlainBytes - alreadyWritten

        for (index in startChunkIndex until realChunks) {
            val cipherBytes = fetchChunk(index)
            try {
                if (cipherBytes.size != CHUNK_CIPHERTEXT_BYTES) {
                    throw FileTransferException(
                        FileTransferFailureReason.SAFETY_CHECK_FAILED,
                        "Invalid ciphertext chunk length"
                    )
                }
                sha256.reset()
                val leafHash = sha256.digest(cipherBytes)
                downloadedLeaves?.add(leafHash)

                val plainChunk = try {
                    decryptChunk(
                        blobId = blobId,
                        fileMasterKey = fileMasterKey,
                        baseNonce = baseNonce,
                        realChunks = realChunks,
                        chunkIndex = index,
                        cipherBytes = cipherBytes
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    throw FileTransferException(
                        FileTransferFailureReason.SAFETY_CHECK_FAILED,
                        "Chunk authentication failed",
                        cause = e
                    )
                }
                try {
                    val toWrite = minOf(plainChunk.size.toLong(), remaining).toInt()
                    if (toWrite > 0) {
                        try {
                            output.write(plainChunk, 0, toWrite)
                        } catch (ioe: IOException) {
                            throw FileTransferException(
                                FileTransferFailureReason.DEVICE_STORAGE_FULL,
                                ioe.message ?: "Unable to write decrypted bytes",
                                cause = ioe
                            )
                        }
                        remaining -= toWrite.toLong()
                    }
                    val decryptedSoFar = (totalPlainBytes - remaining).coerceIn(0L, totalPlainBytes)
                    onChunkVerified?.invoke(index, leafHash, decryptedSoFar)
                } finally {
                    SecureZeroizer.wipe(plainChunk)
                }
            } finally {
                SecureZeroizer.wipe(cipherBytes)
            }
        }

        if (remaining != 0L) {
            throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Truncated download stream")
        }

        if (downloadedLeaves != null) {
            val computedRoot = computeMerkleRootHex(downloadedLeaves)
            if (!MessageDigest.isEqual(
                    computedRoot.toByteArray(StandardCharsets.UTF_8),
                    merkleRootHex.lowercase().toByteArray(StandardCharsets.UTF_8)
                )
            ) {
                throw FileTransferException(FileTransferFailureReason.SAFETY_CHECK_FAILED, "Merkle verification failed")
            }
        }
        try {
            output.flush()
        } catch (ioe: IOException) {
            throw FileTransferException(
                FileTransferFailureReason.DEVICE_STORAGE_FULL,
                ioe.message ?: "Unable to flush decrypted file",
                cause = ioe
            )
        }
    }

    /**
     * Encodes UI-compatible E2EE media descriptor (decrypted inside Double Ratchet only).
     */
    fun encodeV2ChatPointer(
        mimeType: String,
        blobId: String,
        downloadToken: String,
        fileMasterKey: ByteArray,
        merkleRootHex: String,
        fileName: String,
        envelope: EncryptedPointerEnvelope
    ): String {
        val safeMime = mimeType.replace(":", "_")
        val safeName = fileName.replace(":", "_").ifBlank { "attachment" }
        val keyB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(fileMasterKey)
        val envB64Url = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(compactJson.encodeToString(envelope).toByteArray(StandardCharsets.UTF_8))
        return "[MEDIA:$safeMime:$blobId:$downloadToken:$keyB64Url:$merkleRootHex:$safeName:$envB64Url]"
    }

    /**
     * Ensures forwarded media pointers carry a canonical anonymous filename (`lithoq_<fileId>_<time>_<date>.<ext>`),
     * preventing legacy unrenamed attachments from leaking original filenames when forwarded.
     */
    fun anonymizeMediaDescriptor(
        rawDescriptor: String,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        if (!rawDescriptor.startsWith("[MEDIA:")) return rawDescriptor
        val content = rawDescriptor.removePrefix("[MEDIA:").removeSuffix("]")
        val parts = content.split(":")
        if (parts.size < 6) return rawDescriptor
        val currentName = parts[5]
        if (currentName.startsWith("lithoq_", ignoreCase = true)) {
            return rawDescriptor
        }
        val safeName = app.platform.client.core.security.privacy.SovereignFileSanitizer.buildAnonymousFileName(
            blobId = parts[1],
            mimeType = parts[0],
            timestampMs = timestampMs,
            originalFileName = currentName
        ).replace(":", "_")
        val rebuilt = parts.toMutableList().apply { this[5] = safeName }
        return "[MEDIA:${rebuilt.joinToString(":")}]"
    }

    fun decodeDescriptor(rawDescriptor: String): ParsedMediaDescriptor? {
        if (!rawDescriptor.startsWith("[MEDIA:")) return null
        val content = rawDescriptor.removePrefix("[MEDIA:").removeSuffix("]")
        val parts = content.split(":")
        if (parts.size < 6) return null

        val mimeType = parts[0]
        val blobId = parts[1]
        val downloadToken = parts[2]
        val keyStr = parts[3]
        val merkleOrHash = parts[4]
        val fileName = parts[5]
        val extra = if (parts.size > 6) parts.subList(6, parts.size).joinToString(":") else ""

        val parsedEnvelope = tryDecodeEnvelope(extra)
        return if (parsedEnvelope != null && parsedEnvelope.v >= 2) {
            ParsedMediaDescriptor(
                isV2 = true,
                mimeType = mimeType,
                blobId = blobId,
                downloadToken = downloadToken,
                fileMasterKeyB64 = keyStr,
                merkleRootHex = merkleOrHash,
                fileName = fileName,
                envelope = parsedEnvelope
            )
        } else {
            ParsedMediaDescriptor(
                isV2 = false,
                mimeType = mimeType,
                blobId = blobId,
                downloadToken = downloadToken,
                fileMasterKeyB64 = keyStr,
                merkleRootHex = merkleOrHash,
                fileName = fileName,
                legacyDownloadUrl = extra
            )
        }
    }

    fun decodeBase64Flexible(encoded: String): ByteArray {
        val clean = encoded.trim()
        return if (clean.contains('-') || clean.contains('_')) {
            Base64.getUrlDecoder().decode(clean)
        } else {
            Base64.getDecoder().decode(clean)
        }
    }

    const val VIEW_ONCE_BURNED_PREFIX = "[VIEW_ONCE_BURNED:"

    fun encodeViewOnceBurned(mimeType: String, blobId: String): String {
        val safeMime = mimeType.replace(":", "_").ifBlank { "application/octet-stream" }
        val safeBlob = blobId.replace(":", "_").ifBlank { "burned" }
        return "$VIEW_ONCE_BURNED_PREFIX$safeMime:$safeBlob]"
    }

    fun isBurnedViewOnceText(rawText: String): Boolean {
        return rawText.startsWith(VIEW_ONCE_BURNED_PREFIX)
    }

    fun parseBurnedViewOnceMime(rawText: String): String {
        if (!isBurnedViewOnceText(rawText)) return ""
        val parts = rawText.removePrefix(VIEW_ONCE_BURNED_PREFIX).removeSuffix("]").split(":")
        return parts.getOrNull(0).orEmpty()
    }

    fun parseBurnedViewOnceBlobId(rawText: String): String {
        if (!isBurnedViewOnceText(rawText)) return ""
        val parts = rawText.removePrefix(VIEW_ONCE_BURNED_PREFIX).removeSuffix("]").split(":")
        return parts.getOrNull(1).orEmpty()
    }

    fun isViewOnceSealed(rawText: String): Boolean {
        if (isBurnedViewOnceText(rawText)) return false
        return decodeDescriptor(rawText)?.envelope?.vo == true
    }

    fun isViewOnceDescriptor(rawText: String): Boolean {
        return isBurnedViewOnceText(rawText) || isViewOnceSealed(rawText)
    }

    fun isStrictlyFlattenedPdf(rawText: String): Boolean {
        return decodeDescriptor(rawText)?.envelope?.fp == true
    }

    fun viewOnceCategoryLabel(mimeType: String): String {
        val lower = mimeType.trim().lowercase()
        return when {
            lower.startsWith("image/") -> "photo"
            lower.startsWith("video/") -> "video"
            lower == "application/pdf" || lower.endsWith("/pdf") -> "PDF"
            lower.startsWith("audio/") -> "audio"
            else -> "file"
        }
    }

    fun sha256Hex(bytes: ByteArray): String = bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha3_256Hex(bytes: ByteArray): String {
        val digest = SHA3Digest(256)
        digest.update(bytes, 0, bytes.size)
        val out = ByteArray(32)
        digest.doFinal(out, 0)
        return bytesToHex(out)
    }

    private fun hmacSha3_512Hex(key: ByteArray, message: ByteArray): String {
        val hmac = HMac(SHA3Digest(512))
        hmac.init(KeyParameter(key))
        hmac.update(message, 0, message.size)
        val out = ByteArray(64)
        hmac.doFinal(out, 0)
        return bytesToHex(out)
    }

    private const val MEDIA_PROVENANCE_PIN_PREFS = "lithoq_media_provenance_pins"
    private const val PIN_KEY_PREFIX = "v3_pin_"

    fun isPeerSignedMediaPinned(context: Context, peerAccountId: String): Boolean {
        val normalized = peerAccountId.trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) return false
        return try {
            FailClosedEncryptedPrefs.open(context, MEDIA_PROVENANCE_PIN_PREFS)
                .getBoolean("$PIN_KEY_PREFIX$normalized", false)
        } catch (_: Exception) {
            false
        }
    }

    fun markPeerSignedMediaPinned(context: Context, peerAccountId: String) {
        val normalized = peerAccountId.trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) return
        try {
            val prefs = FailClosedEncryptedPrefs.open(context, MEDIA_PROVENANCE_PIN_PREFS)
            val key = "$PIN_KEY_PREFIX$normalized"
            if (!prefs.getBoolean(key, false)) {
                prefs.edit().putBoolean(key, true).apply()
            }
        } catch (_: Exception) {
            // Best effort inside encrypted storage; never downgrade verification fail behavior.
        }
    }

    fun buildCreatorManifestBytes(
        creatorAccountId: String,
        blobId: String,
        mimeType: String,
        merkleRootHex: String,
        envelope: EncryptedPointerEnvelope
    ): ByteArray {
        val crUpper = creatorAccountId.trim().uppercase(Locale.ROOT)
        val blobLower = blobId.trim().lowercase(Locale.ROOT)
        val mimeLower = mimeType.trim().replace(":", "_").lowercase(Locale.ROOT)
        val merkleLower = merkleRootHex.trim().lowercase(Locale.ROOT)
        val ctLower = envelope.ct.trim().lowercase(Locale.ROOT)
        val ivTrim = envelope.iv.trim()
        val vo01 = if (envelope.vo) 1 else 0
        val fp01 = if (envelope.fp) 1 else 0
        val tbHash = sha3_256Hex(envelope.tb.trim().toByteArray(StandardCharsets.UTF_8))
        val wfHash = sha3_256Hex(envelope.wf.trim().toByteArray(StandardCharsets.UTF_8))
        val canonical = "LITHOQ_MEDIA_MANIFEST_V1|$crUpper|$blobLower|$mimeLower|$merkleLower|$ctLower|" +
            "${envelope.n}|${envelope.p}|${envelope.sz}|$ivTrim|${envelope.dur}|$vo01|$fp01|$tbHash|$wfHash"
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    fun signCreatorEnvelopeV3(
        creatorAccountId: String,
        blobId: String,
        mimeType: String,
        merkleRootHex: String,
        envelope: EncryptedPointerEnvelope,
        mldsaPrivateKey: ByteArray,
        mldsaPublicKey: ByteArray? = null
    ): EncryptedPointerEnvelope {
        val crNorm = creatorAccountId.trim()
        require(crNorm.isNotBlank()) { "Creator account ID required for v3 media provenance" }
        val baseV3 = envelope.copy(v = 3, cr = crNorm, fw = "", fs = "")
        val manifest = buildCreatorManifestBytes(crNorm, blobId, mimeType, merkleRootHex, baseV3)
        val sigBytes = MlDsaEngine.sign(manifest, mldsaPrivateKey, mldsaPublicKey)
        val sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)
        return baseV3.copy(cs = sigB64)
    }

    fun buildForwarderManifestBytes(
        forwarderAccountId: String,
        creatorAccountId: String,
        blobId: String,
        commitTagHex: String,
        merkleRootHex: String,
        creatorSigB64Url: String
    ): ByteArray {
        val fwUpper = forwarderAccountId.trim().uppercase(Locale.ROOT)
        val crUpper = creatorAccountId.trim().uppercase(Locale.ROOT)
        val blobLower = blobId.trim().lowercase(Locale.ROOT)
        val ctLower = commitTagHex.trim().lowercase(Locale.ROOT)
        val merkleLower = merkleRootHex.trim().lowercase(Locale.ROOT)
        val csHash = sha3_256Hex(creatorSigB64Url.trim().toByteArray(StandardCharsets.UTF_8))
        val canonical = "LITHOQ_MEDIA_FWD_V1|$fwUpper|$crUpper|$blobLower|$ctLower|$merkleLower|$csHash"
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    fun signForwardDescriptorV3(
        rawDescriptor: String,
        forwarderAccountId: String,
        mldsaPrivateKey: ByteArray,
        mldsaPublicKey: ByteArray? = null
    ): String {
        val parsed = decodeDescriptor(rawDescriptor) ?: return rawDescriptor
        val env = parsed.envelope ?: return rawDescriptor
        if (!parsed.isV2) return rawDescriptor
        if (env.vo) {
            throw IllegalStateException("View-once media cannot be forwarded")
        }
        val fwNorm = forwarderAccountId.trim()
        require(fwNorm.isNotBlank()) { "Forwarder account ID required" }

        val manifest = buildForwarderManifestBytes(
            forwarderAccountId = fwNorm,
            creatorAccountId = env.cr,
            blobId = parsed.blobId,
            commitTagHex = env.ct,
            merkleRootHex = parsed.merkleRootHex,
            creatorSigB64Url = env.cs
        )
        val sigBytes = MlDsaEngine.sign(manifest, mldsaPrivateKey, mldsaPublicKey)
        val sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)
        val updatedEnv = env.copy(fw = fwNorm, fs = sigB64)

        val masterKeyBytes = decodeBase64Flexible(parsed.fileMasterKeyB64)
        return try {
            encodeV2ChatPointer(
                mimeType = parsed.mimeType,
                blobId = parsed.blobId,
                downloadToken = parsed.downloadToken,
                fileMasterKey = masterKeyBytes,
                merkleRootHex = parsed.merkleRootHex,
                fileName = parsed.fileName,
                envelope = updatedEnv
            )
        } finally {
            SecureZeroizer.wipe(masterKeyBytes)
        }
    }

    fun verifyMediaDescriptorProvenance(
        context: Context,
        db: SQLiteDatabase,
        expectedSenderAccountId: String?,
        rawText: String,
        checkAntiDowngradePin: Boolean = true
    ): MediaProvenanceResult {
        if (!rawText.startsWith("[MEDIA:")) {
            return MediaProvenanceResult(accepted = true)
        }
        val parsed = decodeDescriptor(rawText)
            ?: return MediaProvenanceResult(accepted = false, reason = "Malformed media descriptor")

        val expectedSender = expectedSenderAccountId?.trim()?.takeIf { it.isNotBlank() }
        val ownAccountId = try {
            SessionManager.getInstance(context).getAccountId()?.trim()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
        val ownMldsaPublicKey = try {
            IdentityKeyDao(db).getIdentityKeys()?.mldsaPublicKey
        } catch (_: Exception) {
            null
        }
        val isSelfSender = expectedSender != null && ownAccountId != null &&
            expectedSender.equals(ownAccountId, ignoreCase = true)

        val peerTrustDao = PeerIdentityTrustDao(db)
        fun resolveTrustedMldsaKey(accountId: String): ByteArray? {
            val clean = accountId.trim()
            if (clean.isBlank()) return null
            if (ownAccountId != null && clean.equals(ownAccountId, ignoreCase = true)) {
                if (ownMldsaPublicKey != null && ownMldsaPublicKey.isNotEmpty()) {
                    return ownMldsaPublicKey
                }
            }
            val trust = peerTrustDao.getPeerTrust(clean)
                ?: peerTrustDao.getPeerTrust(clean.lowercase(Locale.ROOT))
                ?: peerTrustDao.getPeerTrust(clean.uppercase(Locale.ROOT))
            return trust?.pqcIdentityKeyPublic?.takeIf { it.isNotEmpty() }
        }

        val env = parsed.envelope
        if (!parsed.isV2 || env == null) {
            if (checkAntiDowngradePin && expectedSender != null && !isSelfSender &&
                isPeerSignedMediaPinned(context, expectedSender)
            ) {
                return MediaProvenanceResult(
                    accepted = false,
                    reason = "Blocked media descriptor downgrade to v1 from pinned peer"
                )
            }
            return MediaProvenanceResult(accepted = true)
        }

        if (env.ct.isBlank() || env.iv.isBlank()) {
            return MediaProvenanceResult(accepted = false, reason = "Missing media key commitment or IV")
        }

        val isForwarded = env.fw.isNotBlank() ||
            env.fs.isNotBlank() ||
            (expectedSender != null && env.cr.isNotBlank() && !env.cr.equals(expectedSender, ignoreCase = true))

        if (env.v >= 3) {
            try {
                UUID.fromString(parsed.blobId.trim())
            } catch (_: Exception) {
                return MediaProvenanceResult(accepted = false, reason = "Invalid v3 media blob ID")
            }
            val ctClean = env.ct.trim().lowercase(Locale.ROOT)
            if (ctClean.length != 128 || !ctClean.all { it in '0'..'9' || it in 'a'..'f' }) {
                return MediaProvenanceResult(accepted = false, reason = "Invalid v3 HmacSHA3-512 commit tag")
            }
            if (env.cr.isBlank() || env.cs.isBlank()) {
                return MediaProvenanceResult(accepted = false, reason = "Missing v3 creator provenance signature")
            }
            val csBytes = try {
                decodeBase64Flexible(env.cs)
            } catch (_: Exception) {
                return MediaProvenanceResult(accepted = false, reason = "Invalid v3 creator signature encoding")
            }
            if (csBytes.size != 2420) {
                return MediaProvenanceResult(accepted = false, reason = "Invalid v3 creator signature length")
            }
            val crManifest = buildCreatorManifestBytes(env.cr, parsed.blobId, parsed.mimeType, parsed.merkleRootHex, env)

            if (isForwarded) {
                if (env.vo) {
                    return MediaProvenanceResult(accepted = false, reason = "View-once media cannot be forwarded")
                }
                if (env.fw.isBlank() || env.fs.isBlank()) {
                    return MediaProvenanceResult(accepted = false, reason = "Missing v3 forwarder provenance signature")
                }
                if (expectedSender != null && !env.fw.equals(expectedSender, ignoreCase = true)) {
                    return MediaProvenanceResult(accepted = false, reason = "Forwarder identity mismatch")
                }
                val fwKey = resolveTrustedMldsaKey(env.fw)
                    ?: return MediaProvenanceResult(accepted = false, reason = "Missing pinned ML-DSA-44 key for forwarder")
                val fsBytes = try {
                    decodeBase64Flexible(env.fs)
                } catch (_: Exception) {
                    return MediaProvenanceResult(accepted = false, reason = "Invalid v3 forwarder signature encoding")
                }
                val fwManifest = buildForwarderManifestBytes(
                    forwarderAccountId = env.fw,
                    creatorAccountId = env.cr,
                    blobId = parsed.blobId,
                    commitTagHex = env.ct,
                    merkleRootHex = parsed.merkleRootHex,
                    creatorSigB64Url = env.cs
                )
                if (!MlDsaEngine.verify(fwManifest, fsBytes, fwKey)) {
                    return MediaProvenanceResult(accepted = false, reason = "Invalid v3 forwarder ML-DSA-44 signature")
                }
                // Verify original creator locally if already in trust store (no :8081 lookup)
                val crKey = resolveTrustedMldsaKey(env.cr)
                if (crKey != null && !MlDsaEngine.verify(crManifest, csBytes, crKey)) {
                    return MediaProvenanceResult(
                        accepted = false,
                        reason = "Invalid creator ML-DSA-44 signature on forwarded media"
                    )
                }
            } else {
                if (expectedSender != null && !env.cr.equals(expectedSender, ignoreCase = true)) {
                    return MediaProvenanceResult(accepted = false, reason = "Creator identity mismatch")
                }
                val crKey = resolveTrustedMldsaKey(env.cr)
                    ?: return MediaProvenanceResult(accepted = false, reason = "Missing pinned ML-DSA-44 key for creator")
                if (!MlDsaEngine.verify(crManifest, csBytes, crKey)) {
                    return MediaProvenanceResult(accepted = false, reason = "Invalid v3 creator ML-DSA-44 signature")
                }
            }

            if (expectedSender != null && !isSelfSender) {
                markPeerSignedMediaPinned(context, expectedSender)
            }
            return MediaProvenanceResult(accepted = true, isSignedV3 = true, isForwarded = isForwarded)
        }

        // Legacy v2 handling: block stripped v3 fields, verify v2 forwarder provenance if present,
        // and block unforwarded/unsigned downgrades from v3+ pinned peers.
        if (env.cr.isNotBlank() || env.cs.isNotBlank() || env.ct.trim().length == 128) {
            return MediaProvenanceResult(accepted = false, reason = "Inconsistent legacy media envelope fields")
        }

        if (env.fw.isNotBlank() || env.fs.isNotBlank()) {
            if (env.vo) {
                return MediaProvenanceResult(accepted = false, reason = "View-once media cannot be forwarded")
            }
            if (env.fw.isBlank() || env.fs.isBlank()) {
                return MediaProvenanceResult(accepted = false, reason = "Incomplete forwarder provenance on v2 media")
            }
            if (expectedSender != null && !env.fw.equals(expectedSender, ignoreCase = true)) {
                return MediaProvenanceResult(accepted = false, reason = "Forwarder identity mismatch on v2 media")
            }
            val fwKey = resolveTrustedMldsaKey(env.fw)
                ?: return MediaProvenanceResult(accepted = false, reason = "Missing pinned ML-DSA-44 key for v2 forwarder")
            val fsBytes = try {
                decodeBase64Flexible(env.fs)
            } catch (_: Exception) {
                return MediaProvenanceResult(accepted = false, reason = "Invalid v2 forwarder signature encoding")
            }
            val fwManifest = buildForwarderManifestBytes(
                forwarderAccountId = env.fw,
                creatorAccountId = env.cr,
                blobId = parsed.blobId,
                commitTagHex = env.ct,
                merkleRootHex = parsed.merkleRootHex,
                creatorSigB64Url = env.cs
            )
            if (!MlDsaEngine.verify(fwManifest, fsBytes, fwKey)) {
                return MediaProvenanceResult(accepted = false, reason = "Invalid forwarder ML-DSA-44 signature on v2 media")
            }
            return MediaProvenanceResult(accepted = true, isSignedV3 = false, isForwarded = true)
        }

        if (checkAntiDowngradePin && expectedSender != null && !isSelfSender &&
            isPeerSignedMediaPinned(context, expectedSender)
        ) {
            return MediaProvenanceResult(
                accepted = false,
                reason = "Blocked media descriptor downgrade to v${env.v} from pinned peer"
            )
        }

        return MediaProvenanceResult(accepted = true, isSignedV3 = false, isForwarded = false)
    }

    private fun tryDecodeEnvelope(raw: String): EncryptedPointerEnvelope? {
        if (raw.isBlank() || raw.startsWith("http", ignoreCase = true)) return null
        return try {
            val jsonStr = String(Base64.getUrlDecoder().decode(raw.trim()), StandardCharsets.UTF_8)
            compactJson.decodeFromString<EncryptedPointerEnvelope>(jsonStr)
        } catch (_: Exception) {
            null
        }
    }

    private fun chunkKeyInfo(chunkIndex: Int): ByteArray {
        val label = "chunk-key".toByteArray(StandardCharsets.UTF_8)
        return ByteBuffer.allocate(label.size + 4)
            .put(label)
            .putInt(chunkIndex)
            .array()
    }

    private fun buildStreamNonce(baseNonce: ByteArray, chunkIndex: Int, finalFlag: Byte): ByteArray {
        return ByteBuffer.allocate(12)
            .put(baseNonce)
            .putInt(chunkIndex)
            .put(finalFlag)
            .array()
    }

    private fun buildStreamAad(blobId: UUID, realChunks: Int, chunkIndex: Int, finalFlag: Byte): ByteArray {
        return ByteBuffer.allocate(25)
            .put(uuidToBytes(blobId))
            .putInt(realChunks)
            .putInt(chunkIndex)
            .put(finalFlag)
            .array()
    }

    internal fun uuidToBytes(uuid: UUID): ByteArray {
        return ByteBuffer.allocate(16)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .array()
    }

    internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val extract = Mac.getInstance("HmacSHA256")
        extract.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = extract.doFinal(ikm)

        val expand = Mac.getInstance("HmacSHA256")
        expand.init(SecretKeySpec(prk, "HmacSHA256"))
        expand.update(info)
        expand.update(0x01.toByte())
        val okm = expand.doFinal()
        SecureZeroizer.wipe(prk)
        return Arrays.copyOf(okm, length)
    }

    internal fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        val out = ByteArray(clean.length / 2)
        var i = 0
        while (i < out.size) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            i++
        }
        return out
    }

    // =========================================================================
    // Option A: Chaumian RSA Blinded Upload Voucher & Per-Request Download PoP
    // =========================================================================

    data class BlindedVoucherState(
        val tokenNonceB64Url: String,
        val blindingFactorR: BigInteger,
        val rsaModulusN: BigInteger,
        val blindedMessageB64Url: String
    )

    fun createBlindedVoucherChallenge(rsaModulusB64Url: String, rsaExponentB64Url: String): BlindedVoucherState {
        val n = BigInteger(1, Base64.getUrlDecoder().decode(rsaModulusB64Url.trim()))
        val e = BigInteger(1, Base64.getUrlDecoder().decode(rsaExponentB64Url.trim()))

        val tokenNonce = ByteArray(32)
        secureRandom.nextBytes(tokenNonce)
        val m = emsaFdhModN(tokenNonce, n)

        val bitLen = n.bitLength()
        var r: BigInteger
        do {
            r = BigInteger(bitLen, secureRandom)
        } while (r <= BigInteger.ONE || r >= n || r.gcd(n) != BigInteger.ONE)

        val blinded = m.multiply(r.modPow(e, n)).mod(n)
        val enc = Base64.getUrlEncoder().withoutPadding()
        return BlindedVoucherState(
            tokenNonceB64Url = enc.encodeToString(tokenNonce),
            blindingFactorR = r,
            rsaModulusN = n,
            blindedMessageB64Url = enc.encodeToString(toFixedUnsignedBytes(blinded, (n.bitLength() + 7) / 8))
        )
    }

    fun unblindVoucherSignature(state: BlindedVoucherState, blindedSignatureB64Url: String): String {
        val blindSig = BigInteger(1, decodeBase64Flexible(blindedSignatureB64Url))
        val rInv = state.blindingFactorR.modInverse(state.rsaModulusN)
        val unblindedSig = blindSig.multiply(rInv).mod(state.rsaModulusN)
        val sigBytes = toFixedUnsignedBytes(unblindedSig, (state.rsaModulusN.bitLength() + 7) / 8)
        val sigB64Url = Base64.getUrlEncoder().withoutPadding().encodeToString(sigBytes)
        return "${state.tokenNonceB64Url}.$sigB64Url"
    }

    /**
     * Generates a fresh HMAC-SHA256 Proof-of-Possession header for GET/POST download/consume on :8083:
     *   "<epochSec>.<hmacSha256(storageCapKey, 'download-pop:' + blobId + ':' + METHOD + ':' + path + ':' + epochSec)>"
     */
    fun buildDownloadPopHeader(downloadToken: String, blobId: String, method: String, requestPath: String): String {
        val secretBytes = decodeBase64Flexible(downloadToken)
        return try {
            val epochSec = Instant.now().epochSecond
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secretBytes, "HmacSHA256"))
            val signingString = "download-pop:$blobId:${method.uppercase()}:$requestPath:$epochSec"
            val hmacHex = bytesToHex(mac.doFinal(signingString.toByteArray(StandardCharsets.UTF_8)))
            "$epochSec.$hmacHex"
        } finally {
            SecureZeroizer.wipe(secretBytes)
        }
    }

    private fun emsaFdhModN(tokenNonce: ByteArray, n: BigInteger): BigInteger {
        val targetBytes = (n.bitLength() - 1) / 8
        val label = "lithoq-rsabssa-v1".toByteArray(StandardCharsets.UTF_8)
        val sha = MessageDigest.getInstance("SHA-256")
        for (round in 0 until 16) {
            val buf = ByteArray(targetBytes)
            var offset = 0
            var blk = 0
            while (offset < targetBytes) {
                sha.reset()
                sha.update(label)
                sha.update(ByteBuffer.allocate(8).putInt(round).putInt(blk++).array())
                sha.update(tokenNonce)
                val d = sha.digest()
                val copyLen = minOf(d.size, targetBytes - offset)
                System.arraycopy(d, 0, buf, offset, copyLen)
                offset += copyLen
            }
            val candidate = BigInteger(1, buf)
            if (candidate > BigInteger.ONE && candidate < n && candidate.gcd(n) == BigInteger.ONE) {
                return candidate
            }
        }
        throw IllegalStateException("Unable to derive deterministic RSA-FDH message representative.")
    }

    private fun toFixedUnsignedBytes(value: BigInteger, targetLength: Int): ByteArray {
        val raw = value.toByteArray()
        if (raw.size == targetLength) return raw
        val out = ByteArray(targetLength)
        if (raw.size > targetLength) {
            System.arraycopy(raw, raw.size - targetLength, out, 0, targetLength)
        } else {
            System.arraycopy(raw, 0, out, targetLength - raw.size, raw.size)
        }
        return out
    }
}

/**
 * Sovereign Sphinx Onion File-Vault Tunnel Client (Wire Protocol v3 / 0x03).
 *
 * Wraps /api/v1/files operations (init, chunk PUT, finalize, chunk GET, consume, pow)
 * inside 1-hop or 2-hop X25519 + AES-256-GCM onion packets sent over an unlinkable
 * zero-identity OkHttpClient to :8082 /api/v1/onion/file-tunnel (with Tor/Obfs4/Bridge
 * transport active underneath), preventing ISP/cloud firewall correlation between
 * client IP and file-service (:8083).
 */
object SphinxFileTunnelClient {

    private const val FILE_TUNNEL_VERSION: Byte = 0x03
    private const val HOP_FORWARD: Byte = 0x01
    private const val HOP_FILE_VAULT_EGRESS: Byte = 0x03
    private const val HEADER_SIZE = 100
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BYTES = 16
    private const val GCM_TAG_BITS = 128
    private const val MAX_TUNNEL_BYTES = 1_048_576
    private const val CIRCUIT_CACHE_TTL_MS = 60_000L
    private const val CAPABILITIES_CACHE_TTL_MS = 600_000L
    private const val CAPABILITIES_NEGATIVE_CACHE_TTL_MS = 120_000L

    private val FILE_TUNNEL_KEY_INFO = "Sphinx-File-Tunnel-Key-v1".toByteArray(StandardCharsets.UTF_8)
    private val FILE_TUNNEL_REPLY_AAD = "lithoq-file-tunnel-reply-v1".toByteArray(StandardCharsets.UTF_8)
    private val X509_X25519_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00)
    private val secureRandom = SecureRandom()
    private val jsonCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val retryAfterBodyRegex = Regex("\"retryAfterSeconds\"\\s*:\\s*(\\d+)")

    private data class CachedRelayCircuit(
        val self: SphinxRelayPeerDescriptor,
        val peers: List<SphinxRelayPeerDescriptor>,
        val fetchedAtMs: Long
    )

    private data class TunnelHttpReply(
        val statusCode: Int,
        val contentType: String,
        val body: ByteArray
    )

    private data class CachedCapabilities(
        val capabilities: VaultCapabilitiesResponse,
        val fetchedAtMs: Long,
        val ttlMs: Long
    )

    @Volatile
    private var cachedCircuit: CachedRelayCircuit? = null

    @Volatile
    private var cachedCapabilities: CachedCapabilities? = null

    private val capabilitiesMutex = Mutex()

    fun invalidateCircuitCache() {
        cachedCircuit = null
        cachedCapabilities = null
    }

    suspend fun getCapabilities(
        context: Context,
        forceRefresh: Boolean = false
    ): VaultCapabilitiesResponse {
        val now = System.currentTimeMillis()
        val cached = cachedCapabilities
        if (!forceRefresh && cached != null && (now - cached.fetchedAtMs) < cached.ttlMs) {
            return cached.capabilities
        }
        return capabilitiesMutex.withLock {
            val innerNow = System.currentTimeMillis()
            val innerCached = cachedCapabilities
            if (!forceRefresh && innerCached != null && (innerNow - innerCached.fetchedAtMs) < innerCached.ttlMs) {
                return@withLock innerCached.capabilities
            }
            for (ver in FileVaultCapabilityNegotiator.CLIENT_SUPPORTED_VERSIONS) {
                val path = FileVaultCapabilityNegotiator.buildVersionedPath(ver, "capabilities")
                val headers = mapOf("Accept" to "application/json")
                val tunnelReply = try {
                    tryExecuteViaSphinxTunnel(
                        context = context,
                        method = "GET",
                        path = path,
                        headers = headers,
                        body = ByteArray(0)
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: FileTransferException) {
                    // Strict anonymous routing failed; never leak a direct clearnet /capabilities probe.
                    return@withLock innerCached?.capabilities ?: FileVaultCapabilityNegotiator.DEFAULT_LEGACY_V1
                } catch (_: Exception) {
                    null
                }
                if (tunnelReply != null) {
                    if (tunnelReply.statusCode in 200..299) {
                        val parsed = runCatching {
                            jsonCodec.decodeFromString<VaultCapabilitiesResponse>(
                                String(tunnelReply.body, StandardCharsets.UTF_8)
                            )
                        }.getOrNull()
                        if (parsed != null) {
                            cachedCapabilities = CachedCapabilities(parsed, System.currentTimeMillis(), CAPABILITIES_CACHE_TTL_MS)
                            return@withLock parsed
                        }
                    }
                    if (tunnelReply.statusCode == 404 ||
                        (ver != "v1" && tunnelReply.statusCode in setOf(400, 403, 405, 501))
                    ) {
                        continue
                    }
                    return@withLock FileVaultCapabilityNegotiator.DEFAULT_LEGACY_V1
                }

                val resp = try {
                    NetworkModule.getFileApiService(context).getCapabilities(ver)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    return@withLock innerCached?.capabilities ?: FileVaultCapabilityNegotiator.DEFAULT_LEGACY_V1
                }
                if (resp.isSuccessful) {
                    val body = resp.body()
                    if (body != null) {
                        cachedCapabilities = CachedCapabilities(body, System.currentTimeMillis(), CAPABILITIES_CACHE_TTL_MS)
                        return@withLock body
                    }
                }
                if (resp.code() == 404 ||
                    (ver != "v1" && resp.code() in setOf(400, 403, 405, 501))
                ) {
                    continue
                }
                return@withLock innerCached?.capabilities ?: FileVaultCapabilityNegotiator.DEFAULT_LEGACY_V1
            }

            // Server responded 404 on both v2 and v1 /capabilities -> legacy v1-only node
            cachedCapabilities = CachedCapabilities(
                FileVaultCapabilityNegotiator.DEFAULT_LEGACY_V1,
                System.currentTimeMillis(),
                CAPABILITIES_NEGATIVE_CACHE_TTL_MS
            )
            FileVaultCapabilityNegotiator.DEFAULT_LEGACY_V1
        }
    }

    suspend fun resolveActiveApiVersion(context: Context): String {
        return FileVaultCapabilityNegotiator.selectApiVersion(getCapabilities(context))
    }

    fun parseRetryAfterSeconds(headerValue: String?, bodyBytes: ByteArray?): Int? {
        val fromHeader = headerValue?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        if (fromHeader != null) {
            return fromHeader.coerceIn(1, 3600)
        }
        if (bodyBytes != null && bodyBytes.isNotEmpty()) {
            val snippet = String(bodyBytes, 0, minOf(bodyBytes.size, 1024), StandardCharsets.UTF_8)
            val match = retryAfterBodyRegex.find(snippet)
            val fromBody = match?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
            if (fromBody != null) {
                return fromBody.coerceIn(1, 3600)
            }
        }
        return null
    }

    private fun throwForHttpError(
        code: Int,
        operation: String,
        isDownload: Boolean,
        retryAfterHeader: String? = null,
        bodyBytes: ByteArray? = null,
        rateLimitScope: String = "global_file"
    ): Nothing {
        val retryAfterSec = if (code == 429) {
            parseRetryAfterSeconds(retryAfterHeader, bodyBytes)
        } else {
            null
        }
        if (code == 429) {
            FileTransferRateLimiter.recordServerRateLimit(rateLimitScope, retryAfterSec)
        }
        val reason = when (code) {
            404, 410 -> if (isDownload) {
                FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED
            } else {
                FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
            }
            413 -> FileTransferFailureReason.FILE_TOO_LARGE
            408, 428, 429, in 500..599 -> FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED
            400, 401, 403 -> FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
            else -> FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR
        }
        throw FileTransferException(
            reason = reason,
            message = "$operation failed with HTTP $code",
            httpStatus = code,
            retryAfterSeconds = retryAfterSec
        )
    }

    private fun throwForRetrofitError(
        resp: Response<*>,
        operation: String,
        isDownload: Boolean,
        rateLimitScope: String = "global_file"
    ): Nothing {
        val retryHeader = resp.headers()["Retry-After"]
        val errBytes = try {
            resp.errorBody()?.bytes()
        } catch (_: Exception) {
            null
        }
        throwForHttpError(
            code = resp.code(),
            operation = operation,
            isDownload = isDownload,
            retryAfterHeader = retryHeader,
            bodyBytes = errBytes,
            rateLimitScope = rateLimitScope
        )
    }

    fun isRetryableFailure(error: Throwable): Boolean {
        if (error is CancellationException) return false
        if (error is FileTransferException) {
            return when (error.reason) {
                FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
                FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED -> true
                FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE -> false
                FileTransferFailureReason.FILE_TOO_LARGE,
                FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA,
                FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED,
                FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED,
                FileTransferFailureReason.DEVICE_STORAGE_FULL,
                FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED,
                FileTransferFailureReason.SAFETY_CHECK_FAILED,
                FileTransferFailureReason.NO_VIEWER_APP,
                FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR -> false
            }
        }
        return error is IOException
    }

    suspend fun <T> executeWithRetryCountdown(
        backoffSeconds: List<Int> = listOf(1, 2, 4),
        maxAutoWaitSeconds: Int = 20,
        onRetryCountdown: (suspend (secondsRemaining: Int) -> Unit)? = null,
        onResumedAfterRetry: (suspend () -> Unit)? = null,
        block: suspend () -> T
    ): T {
        var attempt = 0
        while (true) {
            try {
                val result = block()
                if (attempt > 0) {
                    onResumedAfterRetry?.invoke()
                }
                return result
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                if (!isRetryableFailure(ex)) {
                    throw ex
                }
                val serverWait = (ex as? FileTransferException)?.retryAfterSeconds
                if (serverWait != null && serverWait > maxAutoWaitSeconds) {
                    // Long rate-limit cooldowns (e.g. hourly voucher quota) fail fast so ErrorModal explains wait time
                    throw ex
                }
                if (attempt >= backoffSeconds.size) {
                    throw ex
                }
                val waitSec = serverWait?.coerceIn(1, maxAutoWaitSeconds) ?: backoffSeconds[attempt]
                attempt++
                for (remaining in waitSec downTo 1) {
                    onRetryCountdown?.invoke(remaining)
                    delay(1_000L)
                }
                onResumedAfterRetry?.invoke()
            }
        }
    }

    private fun buildOrReusePop(
        token: String,
        blobId: String,
        method: String,
        path: String,
        fallbackPop: String
    ): String {
        return runCatching {
            SovereignChunkCrypto.buildDownloadPopHeader(token, blobId, method, path)
        }.getOrElse { fallbackPop }
    }

    suspend fun initUpload(
        context: Context,
        blindVoucher: String?,
        request: InitFileUploadRequest
    ): InitFileUploadResponse {
        val apiVersion = resolveActiveApiVersion(context)
        val initPath = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "init")
        val headers = linkedMapOf("Content-Type" to "application/json", "Accept" to "application/json")
        if (!blindVoucher.isNullOrBlank()) {
            headers["X-Blind-Voucher"] = blindVoucher
        }
        val reqBody = jsonCodec.encodeToString(request).toByteArray(StandardCharsets.UTF_8)

        val tunnelResult = tryExecuteViaSphinxTunnel(
            context = context,
            method = "POST",
            path = initPath,
            headers = headers,
            body = reqBody,
            solvePowOn428 = true
        )
        if (tunnelResult != null) {
            if (tunnelResult.statusCode !in 200..299) {
                throwForHttpError(
                    code = tunnelResult.statusCode,
                    operation = "Upload init",
                    isDownload = false,
                    bodyBytes = tunnelResult.body,
                    rateLimitScope = "init"
                )
            }
            return jsonCodec.decodeFromString(String(tunnelResult.body, StandardCharsets.UTF_8))
        }

        var resp = NetworkModule.getFileApiService(context).initUploadVersioned(
            apiVersion = apiVersion,
            blindVoucher = blindVoucher,
            request = request
        )
        if (resp.code() == 428) {
            val challengeResp = NetworkModule.getFileApiService(context).getPowChallengeForVersion(apiVersion)
            val challenge = challengeResp.body()
            if (challengeResp.isSuccessful && challenge != null) {
                val solution = HashcashSolver.solve(
                    challengeId = challenge.challengeId,
                    challenge = challenge.challenge,
                    requiredPrefix = challenge.prefix
                )
                resp = NetworkModule.getFileApiService(context).initUploadVersioned(
                    apiVersion = apiVersion,
                    blindVoucher = blindVoucher,
                    request = request,
                    powChallengeId = solution.challengeId,
                    powNonce = solution.nonce
                )
            }
        }
        if (!resp.isSuccessful) {
            throwForRetrofitError(resp, "Upload init", isDownload = false, rateLimitScope = "init")
        }
        return resp.body() ?: throw FileTransferException(
            FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED,
            "Empty init response body"
        )
    }

    suspend fun getBlobStatus(
        context: Context,
        blobId: String,
        downloadToken: String,
        downloadPop: String
    ): BlobStatusResponse? {
        return (getBlobStatusChecked(context, blobId, downloadToken, downloadPop) as? BlobStatusLookupResult.Alive)?.status
    }

    /**
     * Checks chunk upload/download state with explicit 429 vs 404/410 vs transient error distinction
     * so rate-limiting or transient drops never discard resumable local checkpoints.
     */
    suspend fun getBlobStatusChecked(
        context: Context,
        blobId: String,
        downloadToken: String,
        downloadPop: String
    ): BlobStatusLookupResult {
        val scope = "status:$blobId"
        val cooldownSec = FileTransferRateLimiter.remainingCooldownSeconds(scope)
        if (cooldownSec > 0) {
            return BlobStatusLookupResult.RateLimited(cooldownSec)
        }
        if (!FileTransferRateLimiter.tryAcquireActionTap("poll:$blobId", 2_000L)) {
            return BlobStatusLookupResult.TransientUnavailable
        }

        val apiVersion = resolveActiveApiVersion(context)
        val path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/status")
        val effectivePop = buildOrReusePop(downloadToken, blobId, "GET", path, downloadPop)
        val headers = linkedMapOf(
            "X-Download-Token" to downloadToken,
            "X-Download-PoP" to effectivePop,
            "Accept" to "application/json"
        )
        val tunnelResult = try {
            tryExecuteViaSphinxTunnel(
                context = context,
                method = "GET",
                path = path,
                headers = headers,
                body = ByteArray(0)
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: FileTransferException) {
            // Fail closed on strict anonymous routing failure rather than falling through to direct HTTP.
            return BlobStatusLookupResult.TransientUnavailable
        } catch (_: Exception) {
            null
        }
        if (tunnelResult != null) {
            return interpretStatusReply(
                statusCode = tunnelResult.statusCode,
                retryAfterHeader = null,
                bodyBytes = tunnelResult.body,
                blobScope = scope
            )
        }

        val resp = try {
            NetworkModule.getFileApiService(context).getBlobStatusVersioned(
                apiVersion = apiVersion,
                blobId = blobId,
                downloadToken = downloadToken,
                downloadPop = effectivePop
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return BlobStatusLookupResult.TransientUnavailable
        }

        if (resp.isSuccessful) {
            val body = resp.body() ?: return BlobStatusLookupResult.TransientUnavailable
            val dead = body.status.equals("EXPIRED", ignoreCase = true) ||
                body.status.equals("CONSUMED", ignoreCase = true) ||
                body.status.equals("SHREDDED", ignoreCase = true)
            return if (dead) BlobStatusLookupResult.ExpiredOrMissing else BlobStatusLookupResult.Alive(body)
        }
        val errBytes = try { resp.errorBody()?.bytes() } catch (_: Exception) { null }
        return interpretStatusReply(
            statusCode = resp.code(),
            retryAfterHeader = resp.headers()["Retry-After"],
            bodyBytes = errBytes,
            blobScope = scope
        )
    }

    private fun interpretStatusReply(
        statusCode: Int,
        retryAfterHeader: String?,
        bodyBytes: ByteArray?,
        blobScope: String
    ): BlobStatusLookupResult {
        if (statusCode in 200..299 && bodyBytes != null) {
            return try {
                val parsed = jsonCodec.decodeFromString<BlobStatusResponse>(
                    String(bodyBytes, StandardCharsets.UTF_8)
                )
                val dead = parsed.status.equals("EXPIRED", ignoreCase = true) ||
                    parsed.status.equals("CONSUMED", ignoreCase = true) ||
                    parsed.status.equals("SHREDDED", ignoreCase = true)
                if (dead) BlobStatusLookupResult.ExpiredOrMissing else BlobStatusLookupResult.Alive(parsed)
            } catch (_: Exception) {
                BlobStatusLookupResult.TransientUnavailable
            }
        }
        if (statusCode == 404 || statusCode == 410) {
            return BlobStatusLookupResult.ExpiredOrMissing
        }
        if (statusCode == 429) {
            val waitSec = parseRetryAfterSeconds(retryAfterHeader, bodyBytes) ?: 15
            FileTransferRateLimiter.recordServerRateLimit(blobScope, waitSec)
            FileTransferRateLimiter.recordServerRateLimit("global_file", waitSec)
            return BlobStatusLookupResult.RateLimited(waitSec)
        }
        return BlobStatusLookupResult.TransientUnavailable
    }

    suspend fun uploadChunk(
        context: Context,
        blobId: String,
        chunkIndex: Int,
        chunkSha256Hex: String,
        uploadSessionToken: String?,
        cipherBytes: ByteArray
    ) {
        val apiVersion = resolveActiveApiVersion(context)
        val chunkPath = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/chunks/$chunkIndex")
        val headers = linkedMapOf(
            "Content-Type" to "application/octet-stream",
            "X-Chunk-Sha256" to chunkSha256Hex
        )
        if (!uploadSessionToken.isNullOrBlank()) {
            headers["X-Upload-Session"] = uploadSessionToken
        }

        val tunnelResult = tryExecuteViaSphinxTunnel(
            context = context,
            method = "PUT",
            path = chunkPath,
            headers = headers,
            body = cipherBytes
        )
        if (tunnelResult != null) {
            if (tunnelResult.statusCode !in 200..299) {
                throwForHttpError(
                    code = tunnelResult.statusCode,
                    operation = "Upload part $chunkIndex",
                    isDownload = false,
                    bodyBytes = tunnelResult.body
                )
            }
            return
        }

        val octet = "application/octet-stream".toMediaType()
        val resp = NetworkModule.getFileApiService(context).uploadChunkVersioned(
            apiVersion = apiVersion,
            blobId = blobId,
            chunkIndex = chunkIndex,
            chunkSha256Hex = chunkSha256Hex,
            uploadSessionToken = uploadSessionToken,
            chunkBody = cipherBytes.toRequestBody(octet)
        )
        if (!resp.isSuccessful) {
            throwForRetrofitError(resp, "Upload part $chunkIndex", isDownload = false)
        }
    }

    suspend fun finalizeUpload(
        context: Context,
        blobId: String,
        uploadSessionToken: String?,
        request: FinalizeFileUploadRequest
    ) {
        val apiVersion = resolveActiveApiVersion(context)
        val finalizePath = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/finalize")
        val headers = linkedMapOf("Content-Type" to "application/json", "Accept" to "application/json")
        if (!uploadSessionToken.isNullOrBlank()) {
            headers["X-Upload-Session"] = uploadSessionToken
        }
        val reqBody = jsonCodec.encodeToString(request).toByteArray(StandardCharsets.UTF_8)

        val tunnelResult = tryExecuteViaSphinxTunnel(
            context = context,
            method = "POST",
            path = finalizePath,
            headers = headers,
            body = reqBody
        )
        if (tunnelResult != null) {
            if (tunnelResult.statusCode !in 200..299) {
                throwForHttpError(
                    code = tunnelResult.statusCode,
                    operation = "Finalize upload",
                    isDownload = false,
                    bodyBytes = tunnelResult.body
                )
            }
            return
        }

        val resp = NetworkModule.getFileApiService(context).finalizeUploadVersioned(
            apiVersion = apiVersion,
            blobId = blobId,
            uploadSessionToken = uploadSessionToken,
            request = request
        )
        if (!resp.isSuccessful) {
            throwForRetrofitError(resp, "Finalize upload", isDownload = false)
        }
    }

    suspend fun downloadChunk(
        context: Context,
        blobId: String,
        chunkIndex: Int,
        downloadToken: String,
        downloadPop: String
    ): ByteArray? {
        return try {
            downloadChunkChecked(context, blobId, chunkIndex, downloadToken, downloadPop)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadChunkChecked(
        context: Context,
        blobId: String,
        chunkIndex: Int,
        downloadToken: String,
        downloadPop: String
    ): ByteArray {
        val apiVersion = resolveActiveApiVersion(context)
        val path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/chunks/$chunkIndex")
        val effectivePop = buildOrReusePop(downloadToken, blobId, "GET", path, downloadPop)
        val headers = linkedMapOf(
            "X-Download-Token" to downloadToken,
            "X-Download-PoP" to effectivePop,
            "Accept" to "application/octet-stream"
        )

        val tunnelResult = tryExecuteViaSphinxTunnel(
            context = context,
            method = "GET",
            path = path,
            headers = headers,
            body = ByteArray(0)
        )
        if (tunnelResult != null) {
            if (tunnelResult.statusCode !in 200..299) {
                throwForHttpError(
                    code = tunnelResult.statusCode,
                    operation = "Download part $chunkIndex",
                    isDownload = true,
                    bodyBytes = tunnelResult.body
                )
            }
            if (tunnelResult.body.isEmpty()) {
                throw FileTransferException(
                    FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
                    "Empty chunk response"
                )
            }
            return tunnelResult.body
        }

        val resp = NetworkModule.getFileApiService(context).downloadChunkVersioned(
            apiVersion = apiVersion,
            blobId = blobId,
            chunkIndex = chunkIndex,
            downloadToken = downloadToken,
            downloadPop = effectivePop
        )
        if (!resp.isSuccessful) {
            throwForRetrofitError(resp, "Download part $chunkIndex", isDownload = true)
        }
        return resp.body()?.use { it.bytes() } ?: throw FileTransferException(
            FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
            "Empty chunk response body"
        )
    }

    suspend fun consumeAndShred(
        context: Context,
        blobId: String,
        downloadToken: String,
        downloadPop: String
    ) {
        val apiVersion = resolveActiveApiVersion(context)
        val path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/consume")
        val effectivePop = buildOrReusePop(downloadToken, blobId, "POST", path, downloadPop)
        val headers = linkedMapOf(
            "X-Download-Token" to downloadToken,
            "X-Download-PoP" to effectivePop
        )

        val tunnelResult = tryExecuteViaSphinxTunnel(
            context = context,
            method = "POST",
            path = path,
            headers = headers,
            body = ByteArray(0)
        )
        if (tunnelResult != null) {
            return
        }

        NetworkModule.getFileApiService(context).consumeAndShredVersioned(
            apiVersion = apiVersion,
            blobId = blobId,
            downloadToken = downloadToken,
            downloadPop = effectivePop
        )
    }

    private const val DEDICATED_VOUCHER_KEY_ID = "upload-voucher-rsa-v1"
    private const val LEGACY_IDENTITY_KEY_ID = "identity-key-v1"

    /**
     * Obtains an unlinkable Chaumian RSA Blind Signature voucher from :8081 without revealing blobId.
     * Prefers the dedicated RSA-4096 blind-voucher JWK ([DEDICATED_VOUCHER_KEY_ID]) when published
     * in JWKS, falling back seamlessly to [LEGACY_IDENTITY_KEY_ID] during phased rollout.
     */
    suspend fun fetchUnlinkedBlindVoucher(context: Context): String {
        val identityApi = NetworkModule.getIdentityApiService(context)
        val rsaKeys = fetchVoucherRsaCandidates(identityApi)
        val initialKey = selectVoucherRsaKey(rsaKeys, DEDICATED_VOUCHER_KEY_ID)
            ?: throw FileTransferException(
                FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                "Signing key temporarily unavailable for upload authorization."
            )

        val (unblindedVoucher, serverKeyId) = signAndUnblindVoucher(identityApi, initialKey)
        if (!serverKeyId.isNullOrBlank() && !serverKeyId.equals(initialKey.kid, ignoreCase = true)) {
            val matchedKey = rsaKeys.firstOrNull { it.kid.equals(serverKeyId, ignoreCase = true) }
                ?: fetchVoucherRsaCandidates(identityApi).firstOrNull {
                    it.kid.equals(serverKeyId, ignoreCase = true)
                }
                ?: throw FileTransferException(
                    FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                    "Signing key rotated mid-request ($serverKeyId); please retry."
                )
            return signAndUnblindVoucher(identityApi, matchedKey).first
        }
        return unblindedVoucher
    }

    private suspend fun fetchVoucherRsaCandidates(identityApi: IdentityApiService): List<JwkKeyEntry> {
        val jwksResp = identityApi.getJwks()
        if (!jwksResp.isSuccessful) {
            val code = jwksResp.code()
            val retryAfter = if (code == 429) {
                val parsed = parseRetryAfterSeconds(
                    jwksResp.headers()["Retry-After"],
                    try { jwksResp.errorBody()?.bytes() } catch (_: Exception) { null }
                )
                FileTransferRateLimiter.recordServerRateLimit("voucher", parsed)
                parsed
            } else {
                null
            }
            val reason = if (code in listOf(408, 428, 429) || code >= 500) {
                FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED
            } else {
                FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
            }
            throw FileTransferException(reason, "Voucher key fetch failed: HTTP $code", code, retryAfter)
        }
        return jwksResp.body()?.keys.orEmpty().filter {
            it.kty.equals("RSA", ignoreCase = true) && !it.n.isNullOrBlank() && !it.e.isNullOrBlank()
        }
    }

    private fun selectVoucherRsaKey(rsaKeys: List<JwkKeyEntry>, preferredKeyId: String): JwkKeyEntry? {
        return rsaKeys.firstOrNull { it.kid.equals(preferredKeyId, ignoreCase = true) }
            ?: rsaKeys.firstOrNull { it.kid.equals(LEGACY_IDENTITY_KEY_ID, ignoreCase = true) }
            ?: rsaKeys.firstOrNull()
    }

    private suspend fun signAndUnblindVoucher(
        identityApi: IdentityApiService,
        rsaKey: JwkKeyEntry
    ): Pair<String, String?> {
        val blindState = SovereignChunkCrypto.createBlindedVoucherChallenge(rsaKey.n!!, rsaKey.e!!)
        val signResp = identityApi.requestBlindedUploadVoucher(
            BlindedVoucherRequest(blindedMessage = blindState.blindedMessageB64Url)
        )
        if (!signResp.isSuccessful) {
            val code = signResp.code()
            val retryAfter = if (code == 429) {
                val parsed = parseRetryAfterSeconds(
                    signResp.headers()["Retry-After"],
                    try { signResp.errorBody()?.bytes() } catch (_: Exception) { null }
                )
                FileTransferRateLimiter.recordServerRateLimit("voucher", parsed)
                parsed
            } else {
                null
            }
            val reason = when {
                code in listOf(401, 403) -> FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
                code in listOf(408, 428, 429) || code >= 500 -> FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED
                else -> FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
            }
            throw FileTransferException(reason, "Upload voucher signing failed: HTTP $code", code, retryAfter)
        }
        val body = signResp.body()
        val sig = body?.blindedSignature?.takeIf { it.isNotBlank() }
            ?: throw FileTransferException(
                FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED,
                "Upload voucher response empty."
            )
        return SovereignChunkCrypto.unblindVoucherSignature(blindState, sig) to body.keyId.takeIf { it.isNotBlank() }
    }

    /**
     * Strict Fail-Closed Sphinx Onion Tunnel execution for Phase-2 Avatar operations.
     * NEVER falls back to clearnet even if Tor/bridge settings are disabled.
     */
    private suspend fun executeStrictOnionTunnelOrThrow(
        context: Context,
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray,
        solvePowOn428: Boolean,
        operation: String,
        isDownload: Boolean,
        rateLimitScope: String
    ): TunnelHttpReply {
        val cooldown = FileTransferRateLimiter.remainingCooldownSeconds(rateLimitScope)
        if (cooldown > 0) {
            throw FileTransferException(
                reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                message = "$operation temporarily rate-limited. Retry in ${cooldown}s.",
                httpStatus = 429,
                retryAfterSeconds = cooldown
            )
        }

        val cfg = CensorshipResilientTransportManager.getConfig(context)
        if (!cfg.sphinxOnionRoutingEnabled) {
            throw FileTransferException(
                reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                message = "Strict Sphinx onion routing is disabled; refusing clearnet fallback for avatar transfer."
            )
        }

        val hops = try {
            resolveCircuitHops(context)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            throw FileTransferException(
                reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                message = "Sphinx onion circuit unavailable for avatar transfer: ${ex.message}",
                cause = ex
            )
        }
        if (hops.isNullOrEmpty()) {
            throw FileTransferException(
                reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                message = "No active Sphinx onion relay nodes available for avatar transfer."
            )
        }

        var reply = try {
            dispatchTunneledRequest(context, hops, method, path, headers, body)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            cachedCircuit = null
            throw FileTransferException(
                reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                message = "Sphinx onion tunnel relay failed for $operation; refusing clearnet fallback.",
                cause = ex
            )
        }

        if (solvePowOn428 && reply.statusCode == 428 && !headers.containsKey("X-PoW-Challenge-Id")) {
            val powPath = if (path.startsWith("/api/v2/files/")) {
                "/api/v2/files/pow/challenge"
            } else {
                "/api/v1/files/pow/challenge"
            }
            val powReply = try {
                dispatchTunneledRequest(
                    context = context,
                    hops = hops,
                    method = "GET",
                    path = powPath,
                    headers = mapOf("Accept" to "application/json"),
                    body = ByteArray(0)
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                cachedCircuit = null
                throw FileTransferException(
                    reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                    message = "Sphinx onion mPoW challenge fetch failed.",
                    cause = ex
                )
            }
            if (powReply.statusCode in 200..299) {
                val challenge = jsonCodec.decodeFromString<FilePowChallengeResponse>(
                    String(powReply.body, StandardCharsets.UTF_8)
                )
                val solution = HashcashSolver.solve(
                    challengeId = challenge.challengeId,
                    challenge = challenge.challenge,
                    requiredPrefix = challenge.prefix
                )
                val powHeaders = LinkedHashMap(headers)
                powHeaders["X-PoW-Challenge-Id"] = solution.challengeId
                powHeaders["X-PoW-Nonce"] = solution.nonce
                reply = dispatchTunneledRequest(context, hops, method, path, powHeaders, body)
            }
        }

        if (reply.statusCode !in 200..299) {
            throwForHttpError(
                code = reply.statusCode,
                operation = operation,
                isDownload = isDownload,
                bodyBytes = reply.body,
                rateLimitScope = rateLimitScope
            )
        }
        return reply
    }

    /**
     * Phase-2 fail-closed avatar upload:
     * Blind voucher + Sphinx tunnel mPoW -> /init (AVATAR_PERSISTENT) -> PUT /chunks/0 -> /finalize.
     */
    suspend fun uploadAvatarOverOnionTunnel(
        context: Context,
        blobId: String,
        cipherBytes524304: ByteArray,
        downloadAuthVerifierHex: String,
        shredAuthVerifierHex: String,
        blindVoucher: String,
        ttlMinutes: Int = 64_800
    ) {
        val apiVersion = resolveActiveApiVersion(context)
        val chunkShaHex = SovereignChunkCrypto.sha256Hex(cipherBytes524304)
        val initReq = InitFileUploadRequest(
            blobId = blobId,
            paddedChunks = 1,
            chunkSizeBytes = cipherBytes524304.size,
            downloadAuthVerifierHex = downloadAuthVerifierHex,
            merkleRootHex = chunkShaHex,
            maxDownloads = 0,
            ttlMinutes = ttlMinutes,
            blobKind = "AVATAR_PERSISTENT",
            shredAuthVerifierHex = shredAuthVerifierHex
        )
        val initHeaders = linkedMapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
            "X-Blind-Voucher" to blindVoucher
        )
        val initReply = executeStrictOnionTunnelOrThrow(
            context = context,
            method = "POST",
            path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "init"),
            headers = initHeaders,
            body = jsonCodec.encodeToString(initReq).toByteArray(StandardCharsets.UTF_8),
            solvePowOn428 = true,
            operation = "Avatar upload init",
            isDownload = false,
            rateLimitScope = "avatar_upload"
        )
        val initParsed = jsonCodec.decodeFromString<InitFileUploadResponse>(
            String(initReply.body, StandardCharsets.UTF_8)
        )

        val putHeaders = linkedMapOf(
            "Content-Type" to "application/octet-stream",
            "X-Chunk-Sha256" to chunkShaHex
        )
        if (!initParsed.uploadSessionToken.isNullOrBlank()) {
            putHeaders["X-Upload-Session"] = initParsed.uploadSessionToken
        }
        executeStrictOnionTunnelOrThrow(
            context = context,
            method = "PUT",
            path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/chunks/0"),
            headers = putHeaders,
            body = cipherBytes524304,
            solvePowOn428 = false,
            operation = "Avatar upload chunk",
            isDownload = false,
            rateLimitScope = "avatar_upload"
        )

        val finalizeHeaders = linkedMapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json"
        )
        if (!initParsed.uploadSessionToken.isNullOrBlank()) {
            finalizeHeaders["X-Upload-Session"] = initParsed.uploadSessionToken
        }
        executeStrictOnionTunnelOrThrow(
            context = context,
            method = "POST",
            path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/finalize"),
            headers = finalizeHeaders,
            body = jsonCodec.encodeToString(FinalizeFileUploadRequest(merkleRootHex = chunkShaHex))
                .toByteArray(StandardCharsets.UTF_8),
            solvePowOn428 = false,
            operation = "Avatar upload finalize",
            isDownload = false,
            rateLimitScope = "avatar_upload"
        )
    }

    /**
     * Phase-2 fail-closed avatar download strictly via Sphinx /api/v1/onion/file-tunnel
     * with randomized jitter (100-600 ms) to resist social-graph timing correlation.
     */
    suspend fun downloadAvatarOverOnionTunnel(
        context: Context,
        blobId: String,
        vaultReadToken: String,
        applyJitter: Boolean = true
    ): ByteArray {
        if (applyJitter) {
            delay(100L + secureRandom.nextInt(501).toLong())
        }
        val apiVersion = resolveActiveApiVersion(context)
        val path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/chunks/0")
        val downloadPop = SovereignChunkCrypto.buildDownloadPopHeader(vaultReadToken, blobId, "GET", path)
        val headers = linkedMapOf(
            "X-Download-Token" to vaultReadToken,
            "X-Download-PoP" to downloadPop,
            "Accept" to "application/octet-stream"
        )
        val reply = executeStrictOnionTunnelOrThrow(
            context = context,
            method = "GET",
            path = path,
            headers = headers,
            body = ByteArray(0),
            solvePowOn428 = false,
            operation = "Avatar download",
            isDownload = true,
            rateLimitScope = "avatar_fetch"
        )
        if (reply.body.isEmpty()) {
            throw FileTransferException(
                FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
                "Empty encrypted avatar payload received."
            )
        }
        return reply.body
    }

    /**
     * Owner-only crypto-shred of rotated/removed persistent avatar over Sphinx onion tunnel.
     */
    suspend fun shredAvatarOverOnionTunnel(
        context: Context,
        blobId: String,
        ownerShredToken: String
    ) {
        val apiVersion = resolveActiveApiVersion(context)
        val path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "$blobId/consume")
        val shredPop = SovereignChunkCrypto.buildDownloadPopHeader(ownerShredToken, blobId, "POST", path)
        val headers = linkedMapOf(
            "X-Shred-Token" to ownerShredToken,
            "X-Download-PoP" to shredPop,
            "Accept" to "application/json"
        )
        executeStrictOnionTunnelOrThrow(
            context = context,
            method = "POST",
            path = path,
            headers = headers,
            body = ByteArray(0),
            solvePowOn428 = false,
            operation = "Avatar shred",
            isDownload = false,
            rateLimitScope = "avatar_upload"
        )
    }

    /**
     * Best-effort background onion chaff request so observer timing cannot correlate avatar fetches.
     */
    suspend fun dispatchAvatarDecoyChaffOverOnionTunnel(context: Context) {
        try {
            val apiVersion = resolveActiveApiVersion(context)
            tryExecuteViaSphinxTunnel(
                context = context,
                method = "GET",
                path = FileVaultCapabilityNegotiator.buildVersionedPath(apiVersion, "pow/challenge"),
                headers = mapOf("Accept" to "application/json"),
                body = ByteArray(0)
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {}
    }

    private suspend fun tryExecuteViaSphinxTunnel(
        context: Context,
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray,
        solvePowOn428: Boolean = false
    ): TunnelHttpReply? {
        val cfg = CensorshipResilientTransportManager.getConfig(context)
        if (!cfg.sphinxOnionRoutingEnabled) {
            return null
        }

        val hops = try {
            resolveCircuitHops(context)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }

        if (hops.isNullOrEmpty()) {
            enforceStrictAnonymousPolicyIfRequired(cfg)
            return null
        }

        return try {
            var reply = dispatchTunneledRequest(context, hops, method, path, headers, body)
            if (solvePowOn428 && reply.statusCode == 428 && !headers.containsKey("X-PoW-Challenge-Id")) {
                val powPath = if (path.startsWith("/api/v2/files/")) {
                    "/api/v2/files/pow/challenge"
                } else {
                    "/api/v1/files/pow/challenge"
                }
                val powReply = dispatchTunneledRequest(
                    context = context,
                    hops = hops,
                    method = "GET",
                    path = powPath,
                    headers = mapOf("Accept" to "application/json"),
                    body = ByteArray(0)
                )
                if (powReply.statusCode in 200..299) {
                    val challenge = jsonCodec.decodeFromString<FilePowChallengeResponse>(
                        String(powReply.body, StandardCharsets.UTF_8)
                    )
                    val solution = HashcashSolver.solve(
                        challengeId = challenge.challengeId,
                        challenge = challenge.challenge,
                        requiredPrefix = challenge.prefix
                    )
                    val powHeaders = LinkedHashMap(headers)
                    powHeaders["X-PoW-Challenge-Id"] = solution.challengeId
                    powHeaders["X-PoW-Nonce"] = solution.nonce
                    reply = dispatchTunneledRequest(context, hops, method, path, powHeaders, body)
                }
            }
            reply
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            cachedCircuit = null
            enforceStrictAnonymousPolicyIfRequired(cfg, ex)
            null
        }
    }

    private fun enforceStrictAnonymousPolicyIfRequired(
        cfg: app.platform.client.core.network.transport.CensorshipTransportConfig,
        cause: Throwable? = null
    ) {
        val socketMasked = cfg.mode == TransportMode.TOR_ORBOT_SOCKS ||
            cfg.mode == TransportMode.OBFS4_BRIDGE ||
            cfg.mode == TransportMode.DOMAIN_FRONTED_CDN
        if (cfg.requireAnonymousFileTransport && !socketMasked) {
            throw FileTransferException(
                reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                message = "Strict anonymous file transport unavailable: Sphinx onion tunnel failed and Tor/Obfs4/Fronting is inactive.",
                cause = cause
            )
        }
    }

    private suspend fun resolveCircuitHops(context: Context): List<SphinxRelayPeerDescriptor>? {
        val now = System.currentTimeMillis()
        val existing = cachedCircuit
        val circuit = if (existing != null && (now - existing.fetchedAtMs) < CIRCUIT_CACHE_TTL_MS) {
            existing
        } else {
            val api = NetworkModule.getAnonymousMessagingApiService(context)
            val peersResp = try { api.getRelayPeers() } catch (_: Exception) { null }
            val resolved = if (peersResp != null && peersResp.isSuccessful && peersResp.body()?.self != null) {
                val payload = peersResp.body()!!
                if (!payload.fileTunnelEnabled) null else CachedRelayCircuit(payload.self!!, payload.peers, now)
            } else {
                val keyResp = api.getRelayNodePublicKey()
                val keyBody = keyResp.body()
                if (keyResp.isSuccessful && keyBody != null && keyBody.relayPublicKey.isNotBlank()) {
                    CachedRelayCircuit(
                        SphinxRelayPeerDescriptor(keyBody.relayAddressHex, keyBody.relayPublicKey),
                        emptyList(),
                        now
                    )
                } else {
                    null
                }
            }
            if (resolved != null) {
                cachedCircuit = resolved
            }
            resolved
        } ?: return null

        val distinctPeers = circuit.peers.filter {
            it.relayPublicKey.isNotBlank() &&
                !it.relayAddressHex.equals(circuit.self.relayAddressHex, ignoreCase = true)
        }
        return if (distinctPeers.isNotEmpty()) {
            val exitHop = distinctPeers[secureRandom.nextInt(distinctPeers.size)]
            listOf(circuit.self, exitHop)
        } else {
            listOf(circuit.self)
        }
    }

    private suspend fun dispatchTunneledRequest(
        context: Context,
        hops: List<SphinxRelayPeerDescriptor>,
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray
    ): TunnelHttpReply {
        val replyKey = ByteArray(32).also { secureRandom.nextBytes(it) }
        try {
            val egressPayload = encodeEgressRequest(replyKey, method, path, headers, body)
            val wirePacket = buildMultiHopPacket(hops, egressPayload)
            if (wirePacket.size > MAX_TUNNEL_BYTES) {
                throw IllegalArgumentException("Sphinx file tunnel frame exceeds 1 MB cap: ${wirePacket.size}")
            }

            val anonRelayApi = NetworkModule.getAnonymousMessagingApiService(context)
            val resp = anonRelayApi.relayFileTunnel(
                wirePacket.toRequestBody("application/octet-stream".toMediaType())
            )
            SecureZeroizer.wipe(wirePacket)

            if (!resp.isSuccessful) {
                throw IOException("Sphinx /api/v1/onion/file-tunnel returned HTTP ${resp.code()}")
            }
            val encryptedReply = resp.body()?.use { it.bytes() }
                ?: throw IOException("Empty encrypted response from Sphinx /api/v1/onion/file-tunnel")
            return decryptAndDecodeReply(replyKey, encryptedReply)
        } finally {
            SecureZeroizer.wipe(replyKey)
        }
    }

    private fun buildMultiHopPacket(
        hops: List<SphinxRelayPeerDescriptor>,
        egressPayload: ByteArray
    ): ByteArray {
        val exitHop = hops.last()
        val exitPub = parseX25519PublicKey(exitHop.relayPublicKey)
        val exitDelay = (10 + secureRandom.nextInt(36)).toShort()

        var layer = wrapFileTunnelLayer(
            targetRelayPublicKey = exitPub,
            hopType = HOP_FILE_VAULT_EGRESS,
            nextAddress = ByteArray(32),
            delayMillis = exitDelay,
            innerPayload = egressPayload
        )

        for (i in hops.size - 2 downTo 0) {
            val hop = hops[i]
            val nextHop = hops[i + 1]
            val nextPub = parseX25519PublicKey(nextHop.relayPublicKey)
            val nextAddr = if (nextHop.relayAddressHex.length == 64) {
                hexToBytes32(nextHop.relayAddressHex)
            } else {
                MessageDigest.getInstance("SHA-256").digest(nextPub.encoded)
            }
            val hopPub = parseX25519PublicKey(hop.relayPublicKey)
            val hopDelay = (15 + secureRandom.nextInt(70)).toShort()
            layer = wrapFileTunnelLayer(
                targetRelayPublicKey = hopPub,
                hopType = HOP_FORWARD,
                nextAddress = nextAddr,
                delayMillis = hopDelay,
                innerPayload = layer
            )
        }
        return layer
    }

    private fun wrapFileTunnelLayer(
        targetRelayPublicKey: PublicKey,
        hopType: Byte,
        nextAddress: ByteArray,
        delayMillis: Short,
        innerPayload: ByteArray
    ): ByteArray {
        val addrNorm = ByteArray(32)
        System.arraycopy(nextAddress, 0, addrNorm, 0, minOf(nextAddress.size, 32))

        val kpg = KeyPairGenerator.getInstance("X25519")
        val ephemeral = kpg.generateKeyPair()
        val ka = KeyAgreement.getInstance("X25519")
        ka.init(ephemeral.private)
        ka.doPhase(targetRelayPublicKey, true)
        val dhSecret = ka.generateSecret()

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(dhSecret, "HmacSHA256"))
        val tunnelKey = mac.doFinal(FILE_TUNNEL_KEY_INFO)

        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val encryptedPayloadLen = GCM_IV_BYTES + innerPayload.size + GCM_TAG_BYTES
        val aad = ByteBuffer.allocate(39)
            .put(hopType)
            .put(addrNorm)
            .putShort(delayMillis)
            .putInt(encryptedPayloadLen)
            .array()

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(tunnelKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            val gcmOut = cipher.doFinal(innerPayload)
            val gcmTag = gcmOut.copyOfRange(gcmOut.size - GCM_TAG_BYTES, gcmOut.size)

            val ephEncoded = normalizeX25519Encoded(ephemeral.public.encoded)
            val out = ByteArray(HEADER_SIZE + encryptedPayloadLen)
            val bb = ByteBuffer.wrap(out)
            bb.put(FILE_TUNNEL_VERSION)
            bb.put(ephEncoded)
            bb.put(gcmTag)
            bb.put(hopType)
            bb.put(addrNorm)
            bb.putShort(delayMillis)
            bb.putInt(encryptedPayloadLen)
            bb.put(iv)
            bb.put(gcmOut)
            out
        } finally {
            SecureZeroizer.wipe(dhSecret)
            SecureZeroizer.wipe(tunnelKey)
            SecureZeroizer.wipe(iv)
            SecureZeroizer.wipe(aad)
        }
    }

    private fun encodeEgressRequest(
        replyKey32: ByteArray,
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray
    ): ByteArray {
        val mBytes = method.trim().uppercase().toByteArray(StandardCharsets.UTF_8)
        val pBytes = path.trim().toByteArray(StandardCharsets.UTF_8)
        val baos = ByteArrayOutputStream(256 + body.size)
        baos.write(replyKey32)
        baos.write(mBytes.size and 0xFF)
        baos.write(mBytes)
        baos.write((pBytes.size ushr 8) and 0xFF)
        baos.write(pBytes.size and 0xFF)
        baos.write(pBytes)
        baos.write(headers.size and 0xFF)
        for ((k, v) in headers) {
            val kb = k.toByteArray(StandardCharsets.UTF_8)
            val vb = v.toByteArray(StandardCharsets.UTF_8)
            baos.write((kb.size ushr 8) and 0xFF)
            baos.write(kb.size and 0xFF)
            baos.write(kb)
            baos.write((vb.size ushr 8) and 0xFF)
            baos.write(vb.size and 0xFF)
            baos.write(vb)
        }
        baos.write(ByteBuffer.allocate(4).putInt(body.size).array())
        baos.write(body)
        return baos.toByteArray()
    }

    private fun decryptAndDecodeReply(replyKey32: ByteArray, encryptedReply: ByteArray): TunnelHttpReply {
        if (encryptedReply.size < GCM_IV_BYTES + GCM_TAG_BYTES) {
            throw SecurityException("Encrypted Sphinx file tunnel reply too short.")
        }
        val iv = encryptedReply.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = encryptedReply.copyOfRange(GCM_IV_BYTES, encryptedReply.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(replyKey32, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(FILE_TUNNEL_REPLY_AAD)
        val plain = cipher.doFinal(ciphertext)
        return try {
            val bb = ByteBuffer.wrap(plain)
            val statusCode = bb.getInt()
            val ctLen = bb.getShort().toInt() and 0xFFFF
            val ctBytes = ByteArray(ctLen)
            if (ctLen > 0) bb.get(ctBytes)
            val bodyBytes = ByteArray(bb.remaining())
            bb.get(bodyBytes)
            val ct = if (ctLen > 0) String(ctBytes, StandardCharsets.UTF_8) else "application/octet-stream"
            TunnelHttpReply(statusCode, ct, bodyBytes)
        } finally {
            SecureZeroizer.wipe(plain)
        }
    }

    private fun parseX25519PublicKey(pubKeyB64: String): PublicKey {
        val raw = Base64.getDecoder().decode(pubKeyB64.trim())
        val kf = KeyFactory.getInstance("X25519")
        val encoded = if (raw.size == 32) {
            ByteArray(X509_X25519_PREFIX.size + 32).also { full ->
                System.arraycopy(X509_X25519_PREFIX, 0, full, 0, X509_X25519_PREFIX.size)
                System.arraycopy(raw, 0, full, X509_X25519_PREFIX.size, 32)
            }
        } else {
            raw
        }
        return kf.generatePublic(X509EncodedKeySpec(encoded))
    }

    private fun normalizeX25519Encoded(encoded: ByteArray): ByteArray {
        if (encoded.size == 44) return encoded
        if (encoded.size == 32) {
            return ByteArray(44).also { full ->
                System.arraycopy(X509_X25519_PREFIX, 0, full, 0, X509_X25519_PREFIX.size)
                System.arraycopy(encoded, 0, full, X509_X25519_PREFIX.size, 32)
            }
        }
        throw IllegalStateException("Unexpected ephemeral X25519 key size: ${encoded.size}")
    }

    private fun hexToBytes32(hex: String): ByteArray {
        val clean = hex.trim()
        val out = ByteArray(32)
        for (i in 0 until 32) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
