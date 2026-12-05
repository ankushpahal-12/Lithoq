package app.platform.client.repository

import android.content.Context
import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.crypto.transparency.ContinuityAndGossipCodec
import app.platform.client.core.crypto.transparency.KeyTransparencyVerifier
import app.platform.client.core.database.dao.GossipObservationResult
import app.platform.client.core.database.dao.IdentityKeyDao
import app.platform.client.core.database.dao.TransparencyAuditDao
import app.platform.client.core.database.dao.TransparencyAuditRecord
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.DatabaseAuthRequiredException
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.ContinuityProofRequest
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.MerkleInclusionProofResponse
import app.platform.client.core.network.api.SelfAuditResponse
import app.platform.client.core.network.api.SignedTreeHeadResponse
import app.platform.client.core.network.api.WitnessSignatureRequest
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.model.safeApiCall
import app.platform.client.core.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody
import retrofit2.Response
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Result of verifying an individual recipient key inclusion proof.
 */
data class KeyInclusionAuditResult(
    val accountId: String,
    val deviceId: String,
    val isVerified: Boolean,
    val leafIndex: Long,
    val epochId: Long,
    val treeSize: Long,
    val rootHashBase64: String,
    val auditPathLength: Int,
    val message: String
)

/**
 * Result of verifying RFC 6962 append-only log consistency.
 */
data class ConsistencyAuditResult(
    val isVerified: Boolean,
    val firstTreeSize: Long,
    val secondTreeSize: Long,
    val firstRootBase64: String,
    val secondRootBase64: String,
    val proofPathSteps: Int,
    val auditTimestamp: Long,
    val message: String,
    val epochId: Long = 0L,
    val latestWitnessSignaturesJson: String? = null
)

/**
 * Aggregated status for Key Transparency UI representation.
 */
data class KeyTransparencyDashboardState(
    val cachedTreeSize: Long = 0,
    val lastAuditTimestamp: Long = 0,
    val isConsistencyVerified: Boolean = false,
    val currentEpochId: Long = 0,
    val latestRootHash: String = "",
    val latestEquivocationAlert: String? = null
)

data class SelfAuditResult(
    val accountId: String,
    val deviceId: String,
    val isVerified: Boolean,
    val epochId: Long,
    val leafIndex: Long,
    val treeSize: Long,
    val auditPathLength: Int,
    val message: String
)

/**
 * Repository orchestrating Key Transparency proofs (Inclusion & Consistency)
 * against RFC 6962 Merkle Tree and local encrypted database.
 */
class KeyTransparencyRepository(
    private val apiService: IdentityApiService? = null
) {

    companion object {
        private const val PASSIVE_AUDIT_COOLDOWN_NANOS = 2L * 60L * 1000L * 1_000_000L
        private const val WITNESS_PREFS_NAME = "lithoq_kt_witness_prefs"
        private const val KEY_LAST_WITNESSED_EPOCH_PREFIX = "last_epoch_"
        private val isBackgroundAuditInFlight = AtomicBoolean(false)
        private val lastBackgroundAuditNanos = AtomicLong(Long.MIN_VALUE)
        private val lenientJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun resetBackgroundCooldown() {
            lastBackgroundAuditNanos.set(Long.MIN_VALUE)
        }
    }

    private fun tryGetCachedTreeHead(context: Context): TransparencyAuditRecord? {
        return try {
            val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
            TransparencyAuditDao(db).getLatestTreeHead()
        } catch (e: DatabaseAuthRequiredException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeDigest32(rawBase64: String?): ByteArray? {
        val trimmed = rawBase64?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return try {
            val bytes = Base64.getDecoder().decode(trimmed)
            if (bytes.size == 32) bytes else null
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeConsistencySteps(rawSteps: List<String>): List<ByteArray>? {
        if (rawSteps.size > KeyTransparencyVerifier.MAX_CONSISTENCY_PROOF_STEPS) return null
        val decoded = ArrayList<ByteArray>(rawSteps.size)
        for (step in rawSteps) {
            val digest = decodeDigest32(step) ?: return null
            decoded.add(digest)
        }
        return decoded
    }

    private fun getService(context: Context): IdentityApiService {
        return apiService ?: NetworkModule.getIdentityApiService(context)
    }

    private suspend fun <T> executeApi(
        context: Context,
        call: suspend (IdentityApiService) -> Response<T>
    ): NetworkResult<T> {
        val injected = apiService
        return if (injected != null) {
            safeApiCall(NetworkModule.getNetworkMonitor(context)) { call(injected) }
        } else {
            NetworkModule.execute(context, call)
        }
    }

    internal suspend fun fetchRecipientInclusionProof(
        api: IdentityApiService,
        recipientIdentifier: String,
        deviceId: String? = null
    ): Response<MerkleInclusionProofResponse> {
        val cleanedRecipient = recipientIdentifier.trim()
        val cleanedDeviceId = deviceId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanedDeviceId != null) {
            return api.getInclusionProof(
                accountId = cleanedRecipient,
                deviceId = cleanedDeviceId
            )
        }
        val pathIdentifier = cleanedRecipient.removePrefix("@").ifBlank { cleanedRecipient }
        val byPathResponse = try {
            api.getInclusionProofByRecipient(recipientIdentifier = pathIdentifier)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }
        if (byPathResponse != null && byPathResponse.isSuccessful && byPathResponse.body() != null) {
            return byPathResponse
        }
        return api.getInclusionProof(
            accountId = cleanedRecipient,
            deviceId = null
        )
    }

    /**
     * 1. GET /api/v1/keys/transparency/proof/{recipientIdentifier} (or /inclusion-proof when deviceId is scoped)
     * Fetches and verifies the Merkle Inclusion Proof for a recipient's prekey bundle.
     */
    suspend fun verifyRecipientKeyInclusion(
        context: Context,
        recipientAccountId: String,
        deviceId: String? = null
    ): NetworkResult<KeyInclusionAuditResult> = withContext(Dispatchers.IO) {
        if (recipientAccountId.isBlank()) {
            return@withContext NetworkResult.Success(
                KeyInclusionAuditResult(
                    accountId = "",
                    deviceId = deviceId?.takeIf { it.isNotBlank() } ?: "UNKNOWN",
                    isVerified = false,
                    leafIndex = 0,
                    epochId = 0,
                    treeSize = 0,
                    rootHashBase64 = "",
                    auditPathLength = 0,
                    message = "Recipient identifier is blank."
                )
            )
        }

        val networkResult = executeApi(context) { api ->
            fetchRecipientInclusionProof(
                api = api,
                recipientIdentifier = recipientAccountId,
                deviceId = deviceId
            )
        }

        when (networkResult) {
            is NetworkResult.Success -> {
                val proofResponse = networkResult.data
                val sth = proofResponse.signedTreeHead
                if (sth == null || sth.rootHashBase64.isBlank()) {
                    return@withContext NetworkResult.Success(
                        KeyInclusionAuditResult(
                            accountId = proofResponse.accountId,
                            deviceId = proofResponse.deviceId ?: "UNKNOWN",
                            isVerified = false,
                            leafIndex = proofResponse.leafIndex,
                            epochId = 0,
                            treeSize = 0,
                            rootHashBase64 = "",
                            auditPathLength = proofResponse.auditPath.size,
                            message = "Missing Signed Tree Head (STH) in proof response."
                        )
                    )
                }

                val expectedRoot = decodeDigest32(sth.rootHashBase64) ?: ByteArray(0)
                val leafHash = decodeDigest32(proofResponse.leafHashBase64) ?: ByteArray(0)

                val cachedHead = tryGetCachedTreeHead(context)
                val rollbackDetected = cachedHead != null && cachedHead.treeSize > 0L && sth.treeSize < cachedHead.treeSize
                val splitViewAtSameHeight = cachedHead != null &&
                    cachedHead.treeSize > 0L &&
                    cachedHead.rootHash.size == 32 &&
                    sth.treeSize == cachedHead.treeSize &&
                    !expectedRoot.contentEquals(cachedHead.rootHash)

                val isStructurallyValid = sth.treeSize > 0L &&
                    expectedRoot.size == 32 &&
                    leafHash.size == 32 &&
                    proofResponse.auditPath.size <= KeyTransparencyVerifier.MAX_TREE_DEPTH &&
                    proofResponse.leafIndex in 0 until sth.treeSize &&
                    !rollbackDetected &&
                    !splitViewAtSameHeight

                val isCryptographicallyValid = isStructurallyValid && KeyTransparencyVerifier.verifyInclusion(
                    expectedRoot = expectedRoot,
                    leafHash = leafHash,
                    leafIndex = proofResponse.leafIndex,
                    auditPath = proofResponse.auditPath,
                    treeSize = sth.treeSize
                )

                val statusMsg = when {
                    rollbackDetected ->
                        "ALERT: Merkle tree rollback detected (${cachedHead?.treeSize} -> ${sth.treeSize})."
                    splitViewAtSameHeight ->
                        "EQUIVOCATION DETECTED: Server STH root at size ${sth.treeSize} disagrees with locally pinned STH."
                    isCryptographicallyValid ->
                        "Verified by RFC 6962 Merkle Tree (Epoch ${sth.epochId}, Size ${sth.treeSize})."
                    else ->
                        "TAMPERING DETECTED: Merkle proof failed direction, bounds, or root check."
                }

                NetworkResult.Success(
                    KeyInclusionAuditResult(
                        accountId = proofResponse.accountId,
                        deviceId = proofResponse.deviceId ?: "PRIMARY",
                        isVerified = isCryptographicallyValid,
                        leafIndex = proofResponse.leafIndex,
                        epochId = sth.epochId,
                        treeSize = sth.treeSize,
                        rootHashBase64 = sth.rootHashBase64,
                        auditPathLength = proofResponse.auditPath.size,
                        message = statusMsg
                    )
                )
            }
            is NetworkResult.Failure -> networkResult
        }
    }

    /**
     * 2. GET /api/v1/keys/transparency/consistency-proof
     * Audits the Merkle Tree consistency between historical cached STH and latest server STH.
     */
    suspend fun performConsistencyAudit(context: Context): NetworkResult<ConsistencyAuditResult> = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val dao = TransparencyAuditDao(db)
        val cachedRecord = dao.getLatestTreeHead()

        // 1. Fetch latest published STH from server
        val sthResult = executeApi(context) { api ->
            api.getLatestSignedTreeHead()
        }

        if (sthResult !is NetworkResult.Success) {
            return@withContext (sthResult as NetworkResult.Failure)
        }

        val latestSth = sthResult.data
        val serverTreeSize = latestSth.treeSize
        val latestRoot = decodeDigest32(latestSth.rootHashBase64) ?: ByteArray(0)

        // Validate baseline STH integrity before pinning locally.
        if (serverTreeSize <= 0L || latestRoot.size != 32) {
            return@withContext NetworkResult.Success(
                ConsistencyAuditResult(
                    isVerified = false,
                    firstTreeSize = cachedRecord?.treeSize ?: 0L,
                    secondTreeSize = serverTreeSize,
                    firstRootBase64 = cachedRecord?.let { Base64.getEncoder().encodeToString(it.rootHash) } ?: "",
                    secondRootBase64 = latestSth.rootHashBase64,
                    proofPathSteps = 0,
                    auditTimestamp = System.currentTimeMillis(),
                    message = "INVALID STH: Server returned invalid treeSize ($serverTreeSize) or root digest."
                )
            )
        }

        // If no valid local record exists yet, baseline initialize with the validated STH
        if (cachedRecord == null || cachedRecord.treeSize <= 0L || cachedRecord.rootHash.size != 32) {
            val initialRecord = TransparencyAuditRecord(
                treeSize = serverTreeSize,
                rootHash = latestRoot,
                lastAuditTimestamp = System.currentTimeMillis(),
                consistencyVerified = true
            )
            dao.saveTreeHead(initialRecord)
            return@withContext NetworkResult.Success(
                ConsistencyAuditResult(
                    isVerified = true,
                    firstTreeSize = serverTreeSize,
                    secondTreeSize = serverTreeSize,
                    firstRootBase64 = latestSth.rootHashBase64,
                    secondRootBase64 = latestSth.rootHashBase64,
                    proofPathSteps = 0,
                    auditTimestamp = initialRecord.lastAuditTimestamp,
                    message = "Baseline tree head registered at Tree Size $serverTreeSize (Epoch ${latestSth.epochId}).",
                    epochId = latestSth.epochId,
                    latestWitnessSignaturesJson = latestSth.witnessSignaturesJson
                )
            )
        }

        val cachedSize = cachedRecord.treeSize
        // Detect history rollback before calling consistency-proof endpoint
        if (serverTreeSize < cachedSize) {
            return@withContext NetworkResult.Success(
                ConsistencyAuditResult(
                    isVerified = false,
                    firstTreeSize = cachedSize,
                    secondTreeSize = serverTreeSize,
                    firstRootBase64 = Base64.getEncoder().encodeToString(cachedRecord.rootHash),
                    secondRootBase64 = latestSth.rootHashBase64,
                    proofPathSteps = 0,
                    auditTimestamp = System.currentTimeMillis(),
                    message = "ALERT: Merkle tree rollback detected! Local pinned size $cachedSize exceeds server size $serverTreeSize."
                )
            )
        }

        // Fetch and verify RFC 6962 Consistency Proof (covers both m == n and m < n)
        val consistencyResult = executeApi(context) { api ->
            api.getConsistencyProof(firstTreeSize = cachedSize, secondTreeSize = serverTreeSize)
        }

        when (consistencyResult) {
            is NetworkResult.Success -> {
                val body = consistencyResult.data
                val decodedSteps = decodeConsistencySteps(body.consistencyPath)
                val serverFirstRoot = decodeDigest32(body.firstRootHashBase64) ?: ByteArray(0)
                val serverSecondRoot = decodeDigest32(body.secondRootHashBase64) ?: ByteArray(0)

                val responseBoundsMatch = body.firstTreeSize == cachedSize && body.secondTreeSize == serverTreeSize
                // Always verify against the client's locally pinned historical root and the latest STH root
                val matchesPinnedRoots = serverFirstRoot.contentEquals(cachedRecord.rootHash) &&
                    serverSecondRoot.contentEquals(latestRoot)

                val isConsistent = decodedSteps != null &&
                    responseBoundsMatch &&
                    matchesPinnedRoots &&
                    KeyTransparencyVerifier.verifyConsistency(
                        firstRoot = cachedRecord.rootHash,
                        secondRoot = latestRoot,
                        m = cachedSize,
                        n = serverTreeSize,
                        proofList = decodedSteps
                    )

                val now = System.currentTimeMillis()
                if (isConsistent) {
                    // Update verified tree head in SQLCipher
                    val updated = TransparencyAuditRecord(
                        treeSize = serverTreeSize,
                        rootHash = latestRoot,
                        lastAuditTimestamp = now,
                        consistencyVerified = true
                    )
                    dao.saveTreeHead(updated)
                }

                val statusText = when {
                    serverTreeSize == cachedSize && isConsistent ->
                        "RFC 6962 verified: Tree head unchanged at size $serverTreeSize (Epoch ${latestSth.epochId})."
                    isConsistent ->
                        "RFC 6962 verified: Tree grew from $cachedSize to $serverTreeSize append-only."
                    !responseBoundsMatch ->
                        "ALERT: Server consistency response bounds (${body.firstTreeSize} -> ${body.secondTreeSize}) mismatch requested ($cachedSize -> $serverTreeSize)!"
                    !matchesPinnedRoots ->
                        "EQUIVOCATION DETECTED: Server root hash disagrees with locally pinned STH!"
                    else ->
                        "ALERT: Merkle history inconsistency detected! Possible split-view attack."
                }

                NetworkResult.Success(
                    ConsistencyAuditResult(
                        isVerified = isConsistent,
                        firstTreeSize = cachedSize,
                        secondTreeSize = serverTreeSize,
                        firstRootBase64 = Base64.getEncoder().encodeToString(cachedRecord.rootHash),
                        secondRootBase64 = latestSth.rootHashBase64,
                        proofPathSteps = decodedSteps?.size ?: body.consistencyPath.size,
                        auditTimestamp = now,
                        message = statusText,
                        epochId = if (isConsistent) latestSth.epochId else 0L,
                        latestWitnessSignaturesJson = if (isConsistent) latestSth.witnessSignaturesJson else null
                    )
                )
            }
            is NetworkResult.Failure -> consistencyResult
        }
    }

    internal fun parsePublishedEpochResponse(rawBody: String?): SignedTreeHeadResponse? {
        val trimmed = rawBody?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed == "null") return null
        return lenientJson.decodeFromString<SignedTreeHeadResponse>(trimmed)
    }

    internal suspend fun publishEpochWithService(api: IdentityApiService): NetworkResult<SignedTreeHeadResponse?> {
        return when (val rawRes = safeApiCall { api.publishTransparencyEpoch() }) {
            is NetworkResult.Success -> decodePublishedBodyResult(rawRes.data)
            is NetworkResult.Failure -> rawRes
        }
    }

    private fun decodePublishedBodyResult(body: ResponseBody): NetworkResult<SignedTreeHeadResponse?> {
        return try {
            val raw = body.use { it.string() }
            NetworkResult.Success(parsePublishedEpochResponse(raw))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            NetworkResult.Failure.NetworkError(e)
        }
    }

    /**
     * 4. POST /api/v1/keys/transparency/publish
     * Triggers pending Merkle epoch publication after key mutations or continuity uploads.
     */
    suspend fun publishPendingEpoch(context: Context): NetworkResult<SignedTreeHeadResponse?> = withContext(Dispatchers.IO) {
        when (val rawRes = executeApi(context) { api -> api.publishTransparencyEpoch() }) {
            is NetworkResult.Success -> decodePublishedBodyResult(rawRes.data)
            is NetworkResult.Failure -> rawRes
        }
    }

    internal fun buildSanitizedWitnessId(accountId: String, deviceId: String): String {
        val safeAcc = accountId.replace(Regex("[^A-Za-z0-9_-]"), "").take(24)
        val safeDev = deviceId.replace(Regex("[^A-Za-z0-9_-]"), "").take(24)
        return "android-peer-${safeAcc.ifEmpty { "anon" }}-${safeDev.ifEmpty { "dev" }}".take(64)
    }

    internal fun buildWitnessCoSignMessage(
        epochId: Long,
        treeSize: Long,
        rootHashBase64: String,
        witnessId: String
    ): ByteArray {
        return "LITHOQ_KT_WITNESS_V1:$epochId:$treeSize:${rootHashBase64.trim()}:$witnessId"
            .toByteArray(Charsets.UTF_8)
    }

    internal fun isWitnessAlreadyRecorded(
        witnessSignaturesJson: String?,
        witnessId: String
    ): Boolean {
        if (witnessSignaturesJson.isNullOrBlank()) return false
        return witnessSignaturesJson.contains("\"witnessId\":\"$witnessId\"")
    }

    internal suspend fun submitWitnessIfEligible(
        api: IdentityApiService,
        consistencyAudit: ConsistencyAuditResult,
        accountId: String,
        deviceId: String,
        mlDsaPrivateKey: ByteArray?,
        mlDsaPublicKey: ByteArray?,
        lastWitnessedEpoch: Long
    ): NetworkResult<SignedTreeHeadResponse?> {
        if (!consistencyAudit.isVerified) {
            return NetworkResult.Success(null)
        }
        if (consistencyAudit.epochId <= 0L || consistencyAudit.secondTreeSize <= 0L) {
            return NetworkResult.Success(null)
        }
        val rootBytes = decodeDigest32(consistencyAudit.secondRootBase64)
            ?: return NetworkResult.Success(null)
        if (rootBytes.size != 32 || mlDsaPrivateKey == null || mlDsaPrivateKey.isEmpty()) {
            return NetworkResult.Success(null)
        }

        val witnessId = buildSanitizedWitnessId(accountId, deviceId)
        if (lastWitnessedEpoch >= consistencyAudit.epochId ||
            isWitnessAlreadyRecorded(consistencyAudit.latestWitnessSignaturesJson, witnessId)
        ) {
            return NetworkResult.Success(null)
        }

        val payload = buildWitnessCoSignMessage(
            epochId = consistencyAudit.epochId,
            treeSize = consistencyAudit.secondTreeSize,
            rootHashBase64 = consistencyAudit.secondRootBase64,
            witnessId = witnessId
        )
        val sigBytes = try {
            MlDsaEngine.sign(
                message = payload,
                privateKeyBytes = mlDsaPrivateKey,
                publicKeyBytes = mlDsaPublicKey?.takeIf { it.isNotEmpty() }
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return NetworkResult.Success(null)
        }

        val request = WitnessSignatureRequest(
            epochId = consistencyAudit.epochId,
            witnessId = witnessId,
            signatureBase64 = Base64.getEncoder().encodeToString(sigBytes)
        )
        return when (val res = safeApiCall { api.registerTransparencyWitness(request) }) {
            is NetworkResult.Success -> NetworkResult.Success(res.data)
            is NetworkResult.Failure -> res
        }
    }

    /**
     * 5. POST /api/v1/keys/transparency/witness
     * Co-signs an append-only verified STH epoch with this device's ML-DSA-44 key.
     */
    suspend fun submitVerifiedWitnessCoSignature(
        context: Context,
        consistencyAudit: ConsistencyAuditResult
    ): NetworkResult<SignedTreeHeadResponse?> = withContext(Dispatchers.IO) {
        if (!consistencyAudit.isVerified || consistencyAudit.epochId <= 0L) {
            return@withContext NetworkResult.Success(null)
        }
        val appContext = context.applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        val accountId = sessionManager.getAccountId()?.trim().orEmpty()
        val deviceId = sessionManager.getDeviceId()?.trim().orEmpty()
        if (accountId.isEmpty() || deviceId.isEmpty()) {
            return@withContext NetworkResult.Success(null)
        }
        if (apiService == null && !NetworkModule.isOnline(appContext)) {
            return@withContext NetworkResult.Failure.NoConnection
        }

        val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
        val ikRecord = IdentityKeyDao(db).getIdentityKeys() ?: return@withContext NetworkResult.Success(null)
        val witnessId = buildSanitizedWitnessId(accountId, deviceId)
        val prefs = appContext.getSharedPreferences(WITNESS_PREFS_NAME, Context.MODE_PRIVATE)
        val prefKey = KEY_LAST_WITNESSED_EPOCH_PREFIX + witnessId
        val lastWitnessedEpoch = prefs.getLong(prefKey, -1L)

        if (isWitnessAlreadyRecorded(consistencyAudit.latestWitnessSignaturesJson, witnessId) &&
            lastWitnessedEpoch < consistencyAudit.epochId
        ) {
            prefs.edit().putLong(prefKey, consistencyAudit.epochId).apply()
            return@withContext NetworkResult.Success(null)
        }

        val res = submitWitnessIfEligible(
            api = getService(appContext),
            consistencyAudit = consistencyAudit,
            accountId = accountId,
            deviceId = deviceId,
            mlDsaPrivateKey = ikRecord.mldsaPrivateKey,
            mlDsaPublicKey = ikRecord.mldsaPublicKey,
            lastWitnessedEpoch = lastWitnessedEpoch
        )
        if (res is NetworkResult.Success && res.data != null) {
            prefs.edit().putLong(prefKey, consistencyAudit.epochId).apply()
        }
        res
    }

    /**
     * 3. GET /api/v1/keys/transparency/self-audit
     * Verifies that the client's own hardware device Identity Key and Signed Prekey
     * are correctly committed to the latest Key Transparency log.
     */
    suspend fun performSelfAudit(context: Context): NetworkResult<SelfAuditResponse> = withContext(Dispatchers.IO) {
        val deviceId = SessionManager.getInstance(context).getDeviceId()
        executeApi(context) { api ->
            api.selfAudit(deviceId = deviceId)
        }
    }

    /**
     * 3B. Executes GET /api/v1/keys/transparency/self-audit and cryptographically
     * verifies the device's Merkle inclusion proof and monotonic tree size locally.
     */
    suspend fun performVerifiedSelfAudit(context: Context): NetworkResult<SelfAuditResult> = withContext(Dispatchers.IO) {
        val deviceId = SessionManager.getInstance(context).getDeviceId()
        val res = executeApi(context) { api ->
            api.selfAudit(deviceId = deviceId)
        }

        when (res) {
            is NetworkResult.Success -> {
                val body = res.data
                val proof = body.inclusionProof
                val sth = proof?.signedTreeHead

                val expectedRoot = decodeDigest32(sth?.rootHashBase64) ?: ByteArray(0)
                val proofLeafHash = decodeDigest32(proof?.leafHashBase64)
                val bodyLeafHash = decodeDigest32(body.leafHashBase64)
                val leafHash = proofLeafHash ?: bodyLeafHash ?: ByteArray(0)
                val leafHashesConsistent = proofLeafHash == null || bodyLeafHash == null ||
                    proofLeafHash.contentEquals(bodyLeafHash)

                val treeSize = sth?.treeSize ?: body.resolvedTreeSize
                val leafIdx = proof?.leafIndex ?: body.leafIndex
                val leafIndexConsistent = proof == null || proof.leafIndex == body.leafIndex
                val path = proof?.auditPath ?: emptyList()

                val structurallyValid = body.verified &&
                    sth != null &&
                    expectedRoot.size == 32 &&
                    leafHash.size == 32 &&
                    leafHashesConsistent &&
                    leafIndexConsistent &&
                    treeSize > 0L &&
                    leafIdx in 0 until treeSize &&
                    path.size <= KeyTransparencyVerifier.MAX_TREE_DEPTH

                val cryptoValid = structurallyValid && KeyTransparencyVerifier.verifyInclusion(
                    expectedRoot = expectedRoot,
                    leafHash = leafHash,
                    leafIndex = leafIdx,
                    auditPath = path,
                    treeSize = treeSize
                )

                val cachedHead = tryGetCachedTreeHead(context)
                val noRollback = cachedHead == null || cachedHead.treeSize <= 0L || treeSize >= cachedHead.treeSize
                val noSplitView = cachedHead == null ||
                    cachedHead.treeSize <= 0L ||
                    cachedHead.rootHash.size != 32 ||
                    treeSize != cachedHead.treeSize ||
                    expectedRoot.contentEquals(cachedHead.rootHash)
                val finalVerified = cryptoValid && noRollback && noSplitView

                val message = when {
                    !body.verified -> "Server reported device key commitment is non-compliant."
                    !noRollback -> "ALERT: Self-audit detected tree size rollback (${cachedHead?.treeSize} -> $treeSize)."
                    !noSplitView -> "EQUIVOCATION DETECTED: Self-audit STH root disagrees with locally pinned STH at size $treeSize."
                    !cryptoValid -> "ALERT: Canary self-audit Merkle inclusion proof failed verification!"
                    else -> "Device $deviceId verified in KT Epoch ${body.epochId} (Leaf #$leafIdx, Tree Size $treeSize)."
                }

                NetworkResult.Success(
                    SelfAuditResult(
                        accountId = body.accountId,
                        deviceId = body.deviceId,
                        isVerified = finalVerified,
                        epochId = sth?.epochId ?: body.epochId,
                        leafIndex = leafIdx,
                        treeSize = treeSize,
                        auditPathLength = path.size,
                        message = message
                    )
                )
            }
            is NetworkResult.Failure -> res
        }
    }

    /**
     * Returns the locally pinned Signed Tree Head formatted for P2P gossip-over-ratchet frames.
     */
    suspend fun getLatestGossipableTreeHead(context: Context): ContinuityAndGossipCodec.GossipPayload? = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val record = TransparencyAuditDao(db).getLatestTreeHead()
        if (record != null && record.treeSize > 0L && record.rootHash.size == 32 && record.consistencyVerified) {
            return@withContext ContinuityAndGossipCodec.GossipPayload(
                epochId = 0L,
                treeSize = record.treeSize,
                rootHashBase64 = Base64.getEncoder().encodeToString(record.rootHash)
            )
        }
        // Best-effort seed when no STH has been cached yet and network is available
        if (NetworkModule.isOnline(context)) {
            val sthRes = NetworkModule.execute(context) { api -> api.getLatestSignedTreeHead() }
            if (sthRes is NetworkResult.Success && sthRes.data.treeSize > 0L) {
                val rootBytes = try {
                    Base64.getDecoder().decode(sthRes.data.rootHashBase64.trim())
                } catch (_: Exception) {
                    ByteArray(0)
                }
                if (rootBytes.size == 32) {
                    TransparencyAuditDao(db).saveTreeHead(
                        TransparencyAuditRecord(
                            treeSize = sthRes.data.treeSize,
                            rootHash = rootBytes,
                            lastAuditTimestamp = System.currentTimeMillis(),
                            consistencyVerified = true
                        )
                    )
                    return@withContext ContinuityAndGossipCodec.GossipPayload(
                        epochId = sthRes.data.epochId,
                        treeSize = sthRes.data.treeSize,
                        rootHashBase64 = sthRes.data.rootHashBase64.trim()
                    )
                }
            }
        }
        null
    }

    /**
     * Verifies a peer's gossiped Signed Tree Head received inside a P2P encrypted message.
     * - Detects split-view equivocation if the same treeSize previously mapped to a different rootHash.
     * - Verifies append-only consistency against the server if the peer observed a newer treeSize.
     */
    suspend fun verifyGossipedTreeHead(
        context: Context,
        gossip: ContinuityAndGossipCodec.GossipPayload,
        peerAccountId: String
    ): GossipObservationResult? = withContext(Dispatchers.IO) {
        val rootBytes = try {
            Base64.getDecoder().decode(gossip.rootHashBase64.trim())
        } catch (_: Exception) {
            return@withContext null
        }
        if (gossip.treeSize <= 0L || rootBytes.size != 32) return@withContext null

        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val dao = TransparencyAuditDao(db)
        val initialObservation = dao.recordAndCheckObservedTreeHead(
            epochId = gossip.epochId,
            treeSize = gossip.treeSize,
            rootHash = rootBytes,
            source = "PEER:$peerAccountId"
        )
        if (initialObservation.equivocationDetected) {
            recordCriticalSecurityFault(
                title = "Key Transparency Split-View Alert",
                message = initialObservation.alertMessage ?: "Merkle equivocation detected in peer gossip.",
                endpointOrComponent = "P2P STH Gossip ($peerAccountId)"
            )
            return@withContext initialObservation
        }

        if (initialObservation.isNewerTreeSize && NetworkModule.isOnline(context)) {
            val latestSthRes = NetworkModule.execute(context) { api -> api.getLatestSignedTreeHead() }
            if (latestSthRes is NetworkResult.Success) {
                val serverSth = latestSthRes.data
                val serverRoot = try {
                    Base64.getDecoder().decode(serverSth.rootHashBase64.trim())
                } catch (_: Exception) {
                    ByteArray(0)
                }

                if (serverSth.treeSize < gossip.treeSize) {
                    val rollbackAlert = "EQUIVOCATION DETECTED: Peer $peerAccountId observed treeSize=${gossip.treeSize}, but server reports rolled-back treeSize=${serverSth.treeSize}!"
                    dao.recordConflictFlag(gossip.epochId, gossip.treeSize, rootBytes, "PEER:$peerAccountId", rollbackAlert)
                    recordCriticalSecurityFault(
                        title = "Key Transparency Rollback Alert",
                        message = rollbackAlert,
                        endpointOrComponent = "GET /api/v1/keys/transparency/sth"
                    )
                    return@withContext initialObservation.copy(
                        equivocationDetected = true,
                        alertMessage = rollbackAlert
                    )
                }

                if (serverSth.treeSize == gossip.treeSize) {
                    if (!serverRoot.contentEquals(rootBytes)) {
                        val splitAlert = "SPLIT-VIEW ATTACK: Server STH at treeSize=${serverSth.treeSize} disagrees with peer $peerAccountId gossip!"
                        dao.recordConflictFlag(gossip.epochId, gossip.treeSize, rootBytes, "PEER:$peerAccountId", splitAlert)
                        recordCriticalSecurityFault(
                            title = "Key Transparency Split-View Alert",
                            message = splitAlert,
                            endpointOrComponent = "GET /api/v1/keys/transparency/sth"
                        )
                        return@withContext initialObservation.copy(
                            equivocationDetected = true,
                            alertMessage = splitAlert
                        )
                    }
                    // Gossip matches server; advance cached STH via full consistency verification
                    val audit = performConsistencyAudit(context)
                    if (audit is NetworkResult.Success && !audit.data.isVerified) {
                        dao.recordConflictFlag(gossip.epochId, gossip.treeSize, rootBytes, "PEER:$peerAccountId", audit.data.message)
                        recordCriticalSecurityFault(
                            title = "Key Transparency Consistency Violation",
                            message = audit.data.message,
                            endpointOrComponent = "GET /api/v1/keys/transparency/consistency-proof"
                        )
                        return@withContext initialObservation.copy(
                            equivocationDetected = true,
                            alertMessage = audit.data.message
                        )
                    }
                } else if (serverRoot.size == 32) {
                    // serverSth.treeSize > gossip.treeSize: prove peer's gossiped tree extends append-only to serverSth
                    val proofRes = NetworkModule.execute(context) { api ->
                        api.getConsistencyProof(firstTreeSize = gossip.treeSize, secondTreeSize = serverSth.treeSize)
                    }
                    if (proofRes is NetworkResult.Success) {
                        val body = proofRes.data
                        val steps = decodeConsistencySteps(body.consistencyPath)
                        val firstRootMatches = (decodeDigest32(body.firstRootHashBase64)?.contentEquals(rootBytes)) == true
                        val secondRootMatches = (decodeDigest32(body.secondRootHashBase64)?.contentEquals(serverRoot)) == true
                        val boundsMatch = body.firstTreeSize == gossip.treeSize && body.secondTreeSize == serverSth.treeSize

                        val valid = steps != null &&
                            boundsMatch &&
                            firstRootMatches &&
                            secondRootMatches &&
                            KeyTransparencyVerifier.verifyConsistency(
                                firstRoot = rootBytes,
                                secondRoot = serverRoot,
                                m = gossip.treeSize,
                                n = serverSth.treeSize,
                                proofList = steps
                            )
                        if (!valid) {
                            val splitAlert = "SPLIT-VIEW ATTACK: Server consistency proof failed between peer $peerAccountId STH (${gossip.treeSize}) and server (${serverSth.treeSize})!"
                            dao.recordConflictFlag(gossip.epochId, gossip.treeSize, rootBytes, "PEER:$peerAccountId", splitAlert)
                            recordCriticalSecurityFault(
                                title = "Key Transparency Split-View Alert",
                                message = splitAlert,
                                endpointOrComponent = "GET /api/v1/keys/transparency/consistency-proof"
                            )
                            return@withContext initialObservation.copy(
                                equivocationDetected = true,
                                alertMessage = splitAlert
                            )
                        } else {
                            performConsistencyAudit(context)
                        }
                    }
                }
            }
        }
        initialObservation
    }

    /**
     * Runs all Key Transparency & Continuity checks silently in the background with zero user-facing buttons:
     * 1. Retries any locally persisted signed ML-DSA-44 Device Continuity Proof whose upload was deferred offline.
     * 2. Runs RFC 6962 Consistency Audit (append-only Merkle log check).
     * 3. Runs Device Canary Self-Audit (verifies local device leaf inclusion + no rollback).
     * 4. Verifies own account/device Merkle Inclusion Proof.
     *
     * Surfaces bottom-to-up alerts via [GlobalFaultHandler] strictly on cryptographic/security violations
     * or non-offline server failures.
     */
    suspend fun runSilentBackgroundAudits(
        context: Context,
        force: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        val accessToken = sessionManager.getAccessToken()
        val accountId = sessionManager.getAccountId()
        if (!sessionManager.isLoggedIn() || accessToken.isNullOrBlank() || accessToken.startsWith("test_") || accountId.isNullOrBlank()) {
            return@withContext
        }
        if (!NetworkModule.isOnline(appContext)) {
            return@withContext
        }
        if (!force) {
            val prevNanos = lastBackgroundAuditNanos.get()
            if (prevNanos != Long.MIN_VALUE && (System.nanoTime() - prevNanos) < PASSIVE_AUDIT_COOLDOWN_NANOS) {
                return@withContext
            }
        }
        if (!isBackgroundAuditInFlight.compareAndSet(false, true)) {
            return@withContext
        }

        try {
            val db = LithoqDatabase.getInstance(appContext).openWritableDatabase(appContext)
            if (IdentityKeyDao(db).getIdentityKeys() == null) {
                return@withContext
            }

            if (TransparencyAuditDao(db).getLatestTreeHead() == null) {
                publishPendingEpoch(appContext)
            }

            retryPendingContinuityProofUpload(appContext)

            when (val consistency = performConsistencyAudit(appContext)) {
                is NetworkResult.Success -> {
                    if (!consistency.data.isVerified) {
                        recordCriticalSecurityFault(
                            title = "Key Transparency Consistency Violation",
                            message = consistency.data.message,
                            endpointOrComponent = "GET /api/v1/keys/transparency/consistency-proof"
                        )
                    } else {
                        when (val witnessRes = submitVerifiedWitnessCoSignature(appContext, consistency.data)) {
                            is NetworkResult.Failure -> reportBackgroundAuditFailure(
                                operation = "POST /api/v1/keys/transparency/witness",
                                title = "Witness Co-Signature Submission Failed",
                                failure = witnessRes
                            )
                            is NetworkResult.Success -> Unit
                        }
                    }
                }
                is NetworkResult.Failure -> reportBackgroundAuditFailure(
                    operation = "GET /api/v1/keys/transparency/consistency-proof",
                    title = "Consistency Audit Request Failed",
                    failure = consistency
                )
            }

            when (val selfAudit = performVerifiedSelfAudit(appContext)) {
                is NetworkResult.Success -> {
                    if (!selfAudit.data.isVerified) {
                        recordCriticalSecurityFault(
                            title = "Device Identity Self-Audit Failed",
                            message = selfAudit.data.message,
                            endpointOrComponent = "GET /api/v1/keys/transparency/self-audit"
                        )
                    }
                }
                is NetworkResult.Failure -> reportBackgroundAuditFailure(
                    operation = "GET /api/v1/keys/transparency/self-audit",
                    title = "Device Self-Audit Request Failed",
                    failure = selfAudit
                )
            }

            val deviceId = sessionManager.getDeviceId()
            when (val ownInclusion = verifyRecipientKeyInclusion(appContext, accountId, deviceId)) {
                is NetworkResult.Success -> {
                    if (!ownInclusion.data.isVerified) {
                        recordCriticalSecurityFault(
                            title = "Device Key Inclusion Audit Failed",
                            message = ownInclusion.data.message,
                            endpointOrComponent = "GET /api/v1/keys/transparency/inclusion-proof"
                        )
                    }
                }
                is NetworkResult.Failure -> reportBackgroundAuditFailure(
                    operation = "GET /api/v1/keys/transparency/inclusion-proof",
                    title = "Inclusion Proof Request Failed",
                    failure = ownInclusion
                )
            }

            lastBackgroundAuditNanos.set(System.nanoTime())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (e is DatabaseAuthRequiredException) return@withContext
            GlobalFaultHandler.recordFault(
                source = FaultSource.SECURITY_POLICY,
                title = "Background Transparency Audit Error",
                message = e.message ?: e.javaClass.simpleName,
                severity = FaultSeverity.WARNING,
                endpointOrComponent = "KeyTransparencyRepository.runSilentBackgroundAudits",
                throwable = e,
                surfaceAlert = false
            )
        } finally {
            isBackgroundAuditInFlight.set(false)
        }
    }

    private suspend fun retryPendingContinuityProofUpload(context: Context) {
        val sessionManager = SessionManager.getInstance(context)
        if (!sessionManager.isPendingContinuityUpload()) return

        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val ikRecord = IdentityKeyDao(db).getIdentityKeys() ?: return
        val sigBytes = ikRecord.continuitySignature ?: return
        val deviceId = sessionManager.getDeviceId()
        val b64 = Base64.getEncoder()

        val uploadRes = executeApi(context) { api ->
            api.attachContinuityProof(
                deviceId = deviceId,
                request = ContinuityProofRequest(
                    deviceId = deviceId,
                    identityKeyPublicBase64 = b64.encodeToString(ikRecord.ed25519PublicKey),
                    kyberIdentityKeyPublicBase64 = b64.encodeToString(ikRecord.kyberPublicKey),
                    continuitySignatureBase64 = b64.encodeToString(sigBytes)
                )
            )
        }
        when (uploadRes) {
            is NetworkResult.Success -> {
                sessionManager.setPendingContinuityUpload(false)
                publishPendingEpoch(context)
            }
            is NetworkResult.Failure -> reportBackgroundAuditFailure(
                operation = "POST /api/v1/keys/continuity-proof",
                title = "Deferred Continuity Proof Upload Failed",
                failure = uploadRes
            )
        }
    }

    private fun recordCriticalSecurityFault(
        title: String,
        message: String,
        endpointOrComponent: String
    ) {
        GlobalFaultHandler.recordFault(
            source = FaultSource.SECURITY_POLICY,
            title = title,
            message = message,
            severity = FaultSeverity.CRITICAL,
            endpointOrComponent = endpointOrComponent,
            surfaceAlert = true
        )
    }

    private fun reportBackgroundAuditFailure(
        operation: String,
        title: String,
        failure: NetworkResult.Failure
    ) {
        if (failure is NetworkResult.Failure.NoConnection ||
            failure is NetworkResult.Failure.NetworkError ||
            failure is NetworkResult.Failure.SessionExpired
        ) {
            return
        }
        val httpCode = (failure as? NetworkResult.Failure.HttpError)?.code
        GlobalFaultHandler.recordFault(
            source = FaultSource.SECURITY_POLICY,
            title = title,
            message = failure.message,
            correlationId = failure.correlationId,
            severity = if (failure is NetworkResult.Failure.SecurityViolation || (httpCode != null && httpCode >= 500)) {
                FaultSeverity.ERROR
            } else {
                FaultSeverity.WARNING
            },
            endpointOrComponent = operation,
            httpStatus = httpCode,
            surfaceAlert = failure is NetworkResult.Failure.SecurityViolation
        )
    }

    /**
     * Retrieves current local audit status from encrypted database.
     */
    suspend fun getDashboardStatus(context: Context): KeyTransparencyDashboardState = withContext(Dispatchers.IO) {
        val db = LithoqDatabase.getInstance(context).openWritableDatabase(context)
        val dao = TransparencyAuditDao(db)
        val record = dao.getLatestTreeHead()
        val equivocationAlert = dao.getLatestEquivocationAlert()

        if (record == null) {
            KeyTransparencyDashboardState(latestEquivocationAlert = equivocationAlert)
        } else {
            KeyTransparencyDashboardState(
                cachedTreeSize = record.treeSize,
                lastAuditTimestamp = record.lastAuditTimestamp,
                isConsistencyVerified = record.consistencyVerified,
                currentEpochId = 0,
                latestRootHash = Base64.getEncoder().encodeToString(record.rootHash),
                latestEquivocationAlert = equivocationAlert
            )
        }
    }
}
